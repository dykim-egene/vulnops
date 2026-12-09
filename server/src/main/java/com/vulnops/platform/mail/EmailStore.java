package com.vulnops.platform.mail;

import com.vulnops.common.SysIds;
import java.sql.Types;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 메일({@code sys_email})과 발송 로그({@code sys_email_log}) 저장 (P-12 §B.7). 발송 기능만 쓰므로 레코드 엔진을 거치지 않는 고정
 * SQL이다 (작업 큐와 같은 예외). 상태를 바꿀 때마다 같은 트랜잭션에서 로그를 한 줄 쌓는다. 로그를 고치거나 지우는 메서드는 두지 않는다.
 */
@Component
public class EmailStore {

  public static final String TABLE = "sys_email";
  public static final String LOG_TABLE = "sys_email_log";

  static final String GROUP_PREFIX = "email:";
  private static final String WORKER = "system:mail";
  private static final int RECONCILE_LIMIT = 100;

  record Email(UUID sysId, String state, String address, String subject, String html, String text) {

    /** 보낼 수 있는 상태인지. 실패·확인 필요는 관리자가 다시 실행했을 때만 여기까지 온다 */
    boolean sendable() {
      return List.of("ready", "failed", "needs_check").contains(state) && html != null;
    }
  }

  UUID insert(JdbcClient jdbc, String actor, EmailRequest r, String subject, String address) {
    UUID id = SysIds.newId();
    jdbc.sql(
            """
            INSERT INTO "sys_email" ("sys_id", "sys_created_by", "sys_updated_by", "subject",
                   "source", "notification", "table_name", "document", "recipient", "address",
                   "body_html", "body_text")
            VALUES (:id, :actor, :actor, :subject, :source, :notification, :table, :document,
                    :recipient, :address, :html, :text)
            """)
        .param("id", id)
        .param("actor", actor)
        .param("subject", subject)
        .param("source", r.source())
        .param("notification", r.notification(), Types.OTHER)
        .param("table", r.tableName(), Types.VARCHAR)
        .param("document", r.document(), Types.OTHER)
        .param("recipient", r.recipient(), Types.OTHER)
        .param("address", address)
        .param("html", r.html())
        .param("text", r.text())
        .update();
    log(jdbc, id, "queued", actor, null);
    return id;
  }

  /** 만들 때 보내지 않기로 정한 메일 (예: 수신자가 레코드를 읽을 수 없음). 본문을 저장하지 않는다. */
  UUID insertSkipped(
      JdbcClient jdbc,
      String actor,
      EmailRequest r,
      String subject,
      String address,
      String reason) {
    UUID id =
        insert(
            jdbc,
            actor,
            new EmailRequest(
                r.source(),
                r.notification(),
                r.tableName(),
                r.document(),
                r.recipient(),
                r.address(),
                r.subject(),
                null,
                null),
            subject,
            address);
    change(jdbc, id, "skipped", "skipped", reason, null, actor, null);
    return id;
  }

  Optional<Email> lock(JdbcClient jdbc, UUID id) {
    return jdbc.sql(
            """
            SELECT "sys_id", "state", "address", "subject", "body_html", "body_text"
              FROM "sys_email" WHERE "sys_id" = ? FOR UPDATE
            """)
        .param(id)
        .query((rs, i) ->
            new Email(
                rs.getObject("sys_id", UUID.class),
                rs.getString("state"),
                rs.getString("address"),
                rs.getString("subject"),
                rs.getString("body_html"),
                rs.getString("body_text")))
        .optional();
  }

  /** 연결하기 전에 커밋한다. 이 상태로 서버가 꺼지면 이미 갔을 수 있다. */
  void sending(JdbcClient jdbc, UUID id, MailServer server, String deliveredTo, String messageId) {
    jdbc.sql(
            """
            UPDATE "sys_email"
               SET "state" = 'sending', "reason" = NULL, "smtp_code" = NULL,
                   "attempts" = "attempts" + 1, "server" = :server, "delivered_to" = :to,
                   "message_id" = :messageId, "sys_updated_on" = now(), "sys_updated_by" = :worker,
                   "sys_mod_count" = "sys_mod_count" + 1
             WHERE "sys_id" = :id
            """)
        .param("server", server.type())
        .param("to", deliveredTo)
        .param("messageId", messageId)
        .param("worker", WORKER)
        .param("id", id)
        .update();
  }

  void sent(JdbcClient jdbc, UUID id, Duration took) {
    change(jdbc, id, "sent", "sent", null, null, WORKER, took);
  }

  void skipped(JdbcClient jdbc, UUID id, String reason) {
    change(jdbc, id, "skipped", "skipped", reason, null, WORKER, null);
  }

  /** 임시 오류. 작업 큐가 간격을 두고 다시 보낸다. */
  void retryLater(JdbcClient jdbc, UUID id, String reason, Integer code, Duration took) {
    change(jdbc, id, "ready", "retry", reason, code, WORKER, took);
  }

  void failed(JdbcClient jdbc, UUID id, String reason, Integer code, Duration took) {
    change(jdbc, id, "failed", "failed", reason, code, WORKER, took);
  }

  void needsCheck(JdbcClient jdbc, UUID id, String reason, Duration took) {
    change(jdbc, id, "needs_check", "needs_check", reason, null, WORKER, took);
  }

  void resend(JdbcClient jdbc, UUID id, String actor) {
    change(jdbc, id, "ready", "resend", null, null, actor, null);
  }

  /** 본문은 보냈거나 건너뛴 메일에서 바로 지운다 (P-12 §B.7). */
  private static void change(
      JdbcClient jdbc,
      UUID id,
      String state,
      String event,
      String reason,
      Integer code,
      String actor,
      Duration took) {
    jdbc.sql(
            """
            UPDATE "sys_email"
               SET "state" = :state, "reason" = :reason, "smtp_code" = :code,
                   "sent_at" = CASE WHEN :state = 'sent' THEN now() END,
                   "body_html" = CASE WHEN :state IN ('sent', 'skipped') THEN NULL
                                      ELSE "body_html" END,
                   "body_text" = CASE WHEN :state IN ('sent', 'skipped') THEN NULL
                                      ELSE "body_text" END,
                   "sys_updated_on" = now(), "sys_updated_by" = :actor,
                   "sys_mod_count" = "sys_mod_count" + 1
             WHERE "sys_id" = :id
            """)
        .param("state", state)
        .param("reason", reason, Types.VARCHAR)
        .param("code", code, Types.INTEGER)
        .param("actor", actor)
        .param("id", id)
        .update();
    log(jdbc, id, event, actor, took);
  }

  private static void log(JdbcClient jdbc, UUID email, String event, String actor, Duration took) {
    jdbc.sql(
            """
            INSERT INTO "sys_email_log" ("sys_id", "sys_created_on", "sys_updated_on",
                   "sys_created_by", "sys_updated_by", "email", "event", "reason", "attempt",
                   "source", "notification", "table_name", "document", "recipient", "address", "delivered_to",
                   "subject", "server", "smtp_code", "duration_ms")
            SELECT :id, clock_timestamp(), clock_timestamp(), :actor, :actor, "sys_id", :event,
                   "reason", "attempts", "source", "notification", "table_name", "document", "recipient", "address",
                   "delivered_to", "subject", "server", "smtp_code", :took
              FROM "sys_email" WHERE "sys_id" = :email
            """)
        .param("id", SysIds.newId())
        .param("actor", actor)
        .param("event", event)
        .param("took", took == null ? null : (int) took.toMillis(), Types.INTEGER)
        .param("email", email)
        .update();
  }

  /** 공통 서버의 시간당 한도를 넘었으면 다시 확인할 때까지 기다릴 시간 */
  Optional<Duration> overLimit(JdbcClient jdbc, int hourlyLimit) {
    return jdbc.sql(
            """
            SELECT extract(epoch FROM min("sys_created_on") + interval '1 hour' - now())::bigint
              FROM "sys_email_log"
             WHERE "server" = 'platform' AND "event" IN ('sent', 'needs_check')
               AND "sys_created_on" > now() - interval '1 hour'
            HAVING count(*) >= ?
            """)
        .param(hourlyLimit)
        .query(Long.class)
        .optional()
        .map(s -> Duration.ofSeconds(Math.clamp(s, 60L, 3600L)));
  }

  /** 실행할 작업이 없는데 끝나지 않은 메일을 정리한다: 발송 중에 서버가 꺼졌거나, 결과를 저장하지 못했거나, 관리자가 작업을 취소했다. */
  void reconcile(JdbcClient jdbc) {
    record Stuck(UUID id, String state, String job) {}
    List<Stuck> stuck =
        jdbc.sql(
                """
                SELECT e."sys_id", e."state",
                       (SELECT j."state" FROM "sys_job" j
                         WHERE j."group_key" = :prefix || e."sys_id"::text
                         ORDER BY j."sequence" DESC LIMIT 1) AS "job"
                  FROM "sys_email" e
                 WHERE e."state" IN ('ready', 'sending')
                   AND NOT EXISTS (SELECT 1 FROM "sys_job" o
                                    WHERE o."group_key" = :prefix || e."sys_id"::text
                                      AND o."state" IN ('ready', 'running'))
                 LIMIT :limit
                   FOR UPDATE OF e SKIP LOCKED
                """)
            .param("prefix", GROUP_PREFIX)
            .param("limit", RECONCILE_LIMIT)
            .query((rs, i) ->
                new Stuck(
                    rs.getObject("sys_id", UUID.class), rs.getString("state"), rs.getString("job")))
            .list();
    for (Stuck s : stuck) {
      if ("sending".equals(s.state())) {
        needsCheck(jdbc, s.id(), "interrupted", null);
      } else if ("cancelled".equals(s.job())) {
        skipped(jdbc, s.id(), "cancelled");
      } else {
        failed(jdbc, s.id(), "interrupted", null, null);
      }
    }
  }
}
