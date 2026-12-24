package com.vulnops.platform.job;

import com.vulnops.common.MailRedirect;
import com.vulnops.common.SysIds;
import com.vulnops.platform.record.RecordContext;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * {@code sys_job} 저장 (P-12 §A.1). 큐 상태는 실행기만 바꾸므로 레코드 엔진을 거치지 않는 고정 SQL이다 (감사·syslog와 같은 예외). 모든
 * 메서드는 호출자의 테넌트 트랜잭션 안에서 실행한다.
 */
@Component
public class JobStore {

  public static final String TABLE = "sys_job";

  static final String WORKER = "system:job";

  /** 서버가 꺼져 다시 실행하는 경우까지 포함한 최소 시도 횟수. 서버를 죽이는 작업이 끝없이 반복되지 않게 한다. */
  static final int CRASH_ATTEMPTS = 3;

  private static final int MAX_ERROR = 1000;
  private static final int MAX_NAME = 200;

  void insert(JdbcClient jdbc, RecordContext ctx, JobRequest r, int maxAttempts, int depth) {
    OffsetDateTime runAt = r.runAt() == null ? OffsetDateTime.now(ZoneOffset.UTC) : r.runAt();
    jdbc.sql(
            """
            INSERT INTO "sys_job" ("sys_id", "sys_created_by", "sys_updated_by", "type", "name",
                   "payload", "run_at", "priority", "group_key", "max_attempts", "run_user",
                   "impersonator", "depth", "mail_to")
            VALUES (:id, :actor, :actor, :type, :name, :payload::jsonb, :runAt, :priority,
                    :groupKey, :maxAttempts, :runUser, :impersonator, :depth, :mailTo)
            """)
        .param("id", SysIds.newId())
        .param("actor", ctx.actor())
        .param("type", r.type())
        .param("name", truncate(r.name(), MAX_NAME))
        .param("payload", r.payload())
        .param("runAt", runAt)
        .param("priority", r.priority())
        .param("groupKey", r.groupKey(), java.sql.Types.VARCHAR)
        .param("maxAttempts", maxAttempts)
        .param("runUser", ctx.userSysId(), java.sql.Types.OTHER)
        .param("impersonator", ctx.impersonatorName(), java.sql.Types.VARCHAR)
        .param("depth", depth)
        .param("mailTo", MailRedirect.current(), java.sql.Types.OTHER)
        .update();
  }

  /**
   * 실행할 작업 하나를 꺼낸다. 같은 {@code group_key}는 앞 작업이 끝나야 꺼낸다. 동시에 꺼내다 {@code group_key}가 겹치면 unique 인덱스가
   * 막아 {@link org.springframework.dao.DuplicateKeyException}이 난다.
   *
   * <p>임대 시간은 종류마다 다르므로 꺼낸 뒤 {@link #extendLease}로 정한다.
   */
  Optional<Job> claim(JdbcClient jdbc, Duration initialLease) {
    return jdbc.sql(
            """
            UPDATE "sys_job"
               SET "state" = 'running', "attempts" = "attempts" + 1, "lease_token" = :token,
                   "lease_until" = now() + make_interval(secs => :lease),
                   "sys_updated_on" = now(), "sys_updated_by" = :worker,
                   "sys_mod_count" = "sys_mod_count" + 1
             WHERE "sys_id" = (
                   SELECT j."sys_id" FROM "sys_job" j
                    WHERE j."state" = 'ready' AND j."run_at" <= now()
                      AND (j."group_key" IS NULL OR NOT EXISTS (
                            SELECT 1 FROM "sys_job" o
                             WHERE o."group_key" = j."group_key"
                               AND (o."state" = 'running'
                                    OR (o."state" = 'ready' AND o."sequence" < j."sequence"))))
                    ORDER BY j."priority", j."run_at", j."sequence"
                    LIMIT 1
                      FOR UPDATE SKIP LOCKED)
            RETURNING "sys_id", "type", "name", "payload"::text AS "payload", "lease_token",
                      "attempts", "max_attempts", "run_user", "sys_created_by", "impersonator",
                      "depth", "group_key", "mail_to"
            """)
        .param("token", UUID.randomUUID())
        .param("lease", (double) initialLease.toSeconds())
        .param("worker", WORKER)
        .query((rs, i) ->
            new Job(
                rs.getObject("sys_id", UUID.class),
                rs.getString("type"),
                rs.getString("name"),
                rs.getString("payload"),
                rs.getObject("lease_token", UUID.class),
                rs.getInt("attempts"),
                rs.getInt("max_attempts"),
                rs.getObject("run_user", UUID.class),
                rs.getString("sys_created_by"),
                rs.getString("impersonator"),
                rs.getInt("depth"),
                rs.getString("group_key"),
                rs.getObject("mail_to", UUID.class)))
        .optional();
  }

  /** 처리 시간에 맞춰 임대를 늘린다. 이미 임대를 잃었으면 false. */
  boolean extendLease(JdbcClient jdbc, Job job, Duration lease) {
    return jdbc.sql(
                """
                UPDATE "sys_job" SET "lease_until" = now() + make_interval(secs => ?)
                 WHERE "sys_id" = ? AND "lease_token" = ? AND "state" = 'running'
                """)
            .params((double) lease.toSeconds(), job.sysId(), job.leaseToken())
            .update()
        == 1;
  }

  /** TRANSACTIONAL 처리 트랜잭션이 끝날 때까지 작업 행을 잠근다. 임대를 잃었으면 false. */
  boolean lock(JdbcClient jdbc, Job job) {
    return jdbc.sql(
            """
            SELECT 1 FROM "sys_job"
             WHERE "sys_id" = ? AND "lease_token" = ? AND "state" = 'running' FOR UPDATE
            """)
        .params(job.sysId(), job.leaseToken())
        .query(Integer.class)
        .optional()
        .isPresent();
  }

  /** 임대를 가진 실행만 완료로 바꾼다. */
  boolean done(JdbcClient jdbc, Job job) {
    return finish(jdbc, job, "done", null);
  }

  boolean failed(JdbcClient jdbc, Job job, String error) {
    return finish(jdbc, job, "failed", error);
  }

  private static boolean finish(JdbcClient jdbc, Job job, String state, String error) {
    return jdbc.sql(
                """
                UPDATE "sys_job"
                   SET "state" = :state, "last_error" = :error, "finished_at" = now(),
                       "lease_until" = NULL, "lease_token" = NULL, "sys_updated_on" = now(),
                       "sys_updated_by" = :worker, "sys_mod_count" = "sys_mod_count" + 1
                 WHERE "sys_id" = :id AND "lease_token" = :token AND "state" = 'running'
                """)
            .param("state", state)
            .param("error", truncate(error, MAX_ERROR), java.sql.Types.VARCHAR)
            .param("worker", WORKER)
            .param("id", job.sysId())
            .param("token", job.leaseToken())
            .update()
        == 1;
  }

  /** 자동 재시도: {@code delay} 뒤에 다시 꺼낼 수 있게 한다. */
  boolean retry(JdbcClient jdbc, Job job, String error, Duration delay) {
    return requeue(jdbc, job, error, delay, 0);
  }

  /** 시도하지 않고 미룬다. 꺼낼 때 늘린 횟수를 되돌린다. */
  boolean postpone(JdbcClient jdbc, Job job, String reason, Duration delay) {
    return requeue(jdbc, job, reason, delay, 1);
  }

  private static boolean requeue(
      JdbcClient jdbc, Job job, String error, Duration delay, int uncounted) {
    return jdbc.sql(
                """
                UPDATE "sys_job"
                   SET "state" = 'ready', "last_error" = :error,
                       "attempts" = "attempts" - :uncounted,
                       "run_at" = now() + make_interval(secs => :delay),
                       "lease_until" = NULL, "lease_token" = NULL, "sys_updated_on" = now(),
                       "sys_updated_by" = :worker, "sys_mod_count" = "sys_mod_count" + 1
                 WHERE "sys_id" = :id AND "lease_token" = :token AND "state" = 'running'
                """)
            .param("error", truncate(error, MAX_ERROR), java.sql.Types.VARCHAR)
            .param("uncounted", uncounted)
            .param("delay", (double) delay.toSeconds())
            .param("worker", WORKER)
            .param("id", job.sysId())
            .param("token", job.leaseToken())
            .update()
        == 1;
  }

  /** 정리한 작업과 정리한 뒤의 상태 */
  record Recovered(UUID sysId, String type, String name, String state) {}

  /**
   * 임대가 지난 작업(서버가 꺼졌거나 결과를 저장하지 못함)을 정리한다. 다시 실행해도 되는 종류는 {@code ready}, 시도 횟수를 넘으면 {@code failed},
   * 나머지는 {@code needs_check}. 처리 중이라 잠긴 행은 건너뛴다.
   *
   * @param repeatable 다시 실행해도 되는 작업 종류
   */
  List<Recovered> recoverExpired(JdbcClient jdbc, List<String> repeatable) {
    return jdbc.sql(
            """
            UPDATE "sys_job" j
               SET "state" = r."next", "last_error" = 'The server stopped before the result was saved',
                   "finished_at" = CASE WHEN r."next" = 'ready' THEN NULL ELSE now() END,
                   "lease_until" = NULL, "lease_token" = NULL, "sys_updated_on" = now(),
                   "sys_updated_by" = :worker, "sys_mod_count" = j."sys_mod_count" + 1
              FROM (SELECT "sys_id",
                           CASE WHEN NOT "type" = ANY(string_to_array(:repeatable, ','))
                                  THEN 'needs_check'
                                WHEN "attempts" < greatest("max_attempts", :crashAttempts)
                                  THEN 'ready'
                                ELSE 'failed' END AS "next"
                      FROM "sys_job"
                     WHERE "state" = 'running' AND "lease_until" < now()
                       FOR UPDATE SKIP LOCKED) r
             WHERE j."sys_id" = r."sys_id"
            RETURNING j."sys_id", j."type", j."name", j."state"
            """)
        .param("worker", WORKER)
        .param("repeatable", String.join(",", repeatable))
        .param("crashAttempts", CRASH_ATTEMPTS)
        .query((rs, i) ->
            new Recovered(
                rs.getObject("sys_id", UUID.class),
                rs.getString("type"),
                rs.getString("name"),
                rs.getString("state")))
        .list();
  }

  static String truncate(String s, int max) {
    return s == null || s.length() <= max ? s : s.substring(0, max);
  }
}
