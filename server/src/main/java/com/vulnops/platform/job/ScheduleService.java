package com.vulnops.platform.job;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.approval.ApprovalDueJob;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.AuditWriter;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 예약 정의와 작업 큐를 맞춘다 (P-12 §A.5). 예약마다 다음 회차 하나만 큐에 두고, 끝나면 그다음 회차를 넣는다. 그래서 실행이 길어져 겹친 회차는 건너뛰고, 서버가
 * 꺼져 지난 회차는 켜진 뒤 한 번만 실행된다.
 *
 * <p>맞추는 일은 여러 번 해도 결과가 같다. 정의가 화면·이관·패키지 어느 길로 바뀌어도 같은 방법으로 반영된다.
 */
@Service
public class ScheduleService {

  public static final String TABLE = "sysauto_script";
  static final String GROUP_PREFIX = "schedule:";
  static final String ACTOR = "system:schedule";

  private static final String PROP_TIME_ZONE = "vulnops.sys.default_time_zone";
  private static final LocalTime CLEANUP_TIME = LocalTime.of(3, 0);

  /** "한 번" 일정을 저장한 직후 서버가 꺼져 큐에 넣지 못했을 때 늦게라도 실행하는 한도 */
  private static final Duration ONCE_GRACE = Duration.ofDays(1);

  private static final Logger log = LoggerFactory.getLogger(ScheduleService.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final TenantJdbc tenantJdbc;
  private final JobStore store;
  private final JobQueue queue;
  private final RecordService records;
  private final SystemPropertyService properties;
  private final AuditWriter audit;
  private final List<ScheduleSource> sources;

  public ScheduleService(
      TenantJdbc tenantJdbc,
      JobStore store,
      JobQueue queue,
      RecordService records,
      SystemPropertyService properties,
      AuditWriter audit,
      List<ScheduleSource> sources) {
    this.sources = List.copyOf(sources);
    this.tenantJdbc = tenantJdbc;
    this.store = store;
    this.queue = queue;
    this.records = records;
    this.properties = properties;
    this.audit = audit;
  }

  /**
   * @param definition 내장 작업이면 null
   * @param updatedOn 정의를 저장한 시각
   */
  private record Planned(
      String type, String name, UUID definition, Schedule schedule, Instant updatedOn) {}

  private record Existing(
      UUID sysId, String groupKey, String state, JsonNode payload, Instant finishedAt) {

    boolean manual() {
      return payload.path("manual").asBoolean(false);
    }

    /** 앞당긴 실행을 취소한 것이면 원래 회차는 남긴다. */
    boolean skipped() {
      return payload.path("cancelled_by_admin").asBoolean(false) && !manual();
    }

    boolean matches(Planned p) {
      return p != null && p.schedule().fingerprint().equals(payload.path("schedule").asString(""));
    }
  }

  // ---------------------------------------------------------------- 큐 맞추기

  void reconcile(TenantKey tenant) {
    reconcile(tenant, Instant.now());
  }

  void reconcile(TenantKey tenant, Instant now) {
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          lock(jdbc);
          Map<String, Planned> planned = planned(tenant);
          Map<String, Existing> open = new HashMap<>();
          for (Existing e : open(jdbc)) {
            boolean stale = "ready".equals(e.state()) && !e.manual();
            if (stale && !e.matches(planned.get(e.groupKey()))) {
              cancel(jdbc, e.sysId());
            } else {
              open.put(e.groupKey(), e);
            }
          }
          planned.forEach((key, p) -> {
            if (!open.containsKey(key)) {
              next(p, last(jdbc, key).orElse(null), now)
                  .ifPresent(at -> insert(jdbc, tenant, key, p, at));
            }
          });
          closeInterruptedRuns(jdbc);
          return null;
        });
  }

  private static Optional<Instant> next(Planned p, Existing last, Instant now) {
    if (last != null
        && last.finishedAt() != null
        && last.matches(p)
        && !"cancelled".equals(last.state())) {
      return p.schedule().next(last.finishedAt(), plannedAt(last.payload()));
    }
    if (last != null && last.skipped() && last.matches(p)) {
      // 관리자가 이번 회차를 취소했다
      Instant planned = plannedAt(last.payload());
      return p.schedule().next(planned.isAfter(now) ? planned : now, planned);
    }
    if (p.schedule() instanceof Schedule.Once) {
      Instant oldest = now.minus(ONCE_GRACE);
      return p.schedule().next(p.updatedOn().isAfter(oldest) ? p.updatedOn() : oldest, null);
    }
    return p.schedule().next(now, null);
  }

  private Map<String, Planned> planned(TenantKey tenant) {
    ZoneId zone = defaultZone(tenant);
    Map<String, Planned> out = new LinkedHashMap<>();
    out.put(
        GROUP_PREFIX + RetentionJob.TYPE,
        new Planned(
            RetentionJob.TYPE,
            "Retention cleanup",
            null,
            new Schedule.Daily(CLEANUP_TIME, zone),
            Instant.EPOCH));
    out.put(
        GROUP_PREFIX + ApprovalDueJob.TYPE,
        new Planned(
            ApprovalDueJob.TYPE,
            "Approval due check",
            null,
            new Schedule.Interval(ApprovalDueJob.EVERY),
            Instant.EPOCH));
    for (RecordData r : activeDefinitions(tenant)) {
      List<FieldError> errors = new ArrayList<>();
      Schedule schedule = Schedule.parse(r, zone, errors);
      if (schedule == null) {
        log.warn("Scheduled job {} of {} has an invalid schedule", r.sysId(), tenant);
        continue;
      }
      out.put(
          GROUP_PREFIX + r.sysId(),
          new Planned(
              ScheduledScriptJob.TYPE,
              (String) r.get("name"),
              r.sysId(),
              schedule,
              ((OffsetDateTime) r.get("sys_updated_on")).toInstant()));
    }
    for (ScheduleSource source : sources) {
      for (ScheduleSource.Entry e : source.schedules(tenant, zone)) {
        out.put(
            GROUP_PREFIX + e.key(),
            new Planned(e.type(), e.name(), e.definition(), e.schedule(), e.updatedOn()));
      }
    }
    return out;
  }

  private List<RecordData> activeDefinitions(TenantKey tenant) {
    RecordContext system = RecordContext.system(tenant);
    EncodedQuery query = EncodedQuery.parse("active=true^ORDERBYsys_id");
    List<RecordData> out = new ArrayList<>();
    while (true) {
      List<RecordData> page =
          records
              .query(system, TABLE, query, RecordService.MAX_LIMIT, out.size(), DisplayMode.FALSE)
              .rows();
      out.addAll(page);
      if (page.size() < RecordService.MAX_LIMIT) {
        return out;
      }
    }
  }

  /** 테넌트 시간대. 속성이 비었거나 잘못됐으면 UTC. */
  private ZoneId defaultZone(TenantKey tenant) {
    String name =
        properties
            .get(tenant, PROP_TIME_ZONE)
            .map(SystemPropertyService.Property::value)
            .orElse("");
    try {
      return name == null || name.isBlank() ? ZoneOffset.UTC : ZoneId.of(name.trim());
    } catch (DateTimeException e) {
      return ZoneOffset.UTC;
    }
  }

  private void insert(JdbcClient jdbc, TenantKey tenant, String key, Planned p, Instant at) {
    store.insert(
        jdbc,
        RecordContext.system(tenant, ACTOR),
        new JobRequest(
            p.type(),
            p.name(),
            payload(p.definition(), p.schedule().fingerprint(), at, null),
            at.atOffset(ZoneOffset.UTC),
            JobRequest.DEFAULT_PRIORITY,
            key),
        1,
        0);
  }

  private static String payload(
      UUID definition, String fingerprint, Instant plannedAt, String requestedBy) {
    Map<String, Object> m = new LinkedHashMap<>();
    if (definition != null) {
      m.put("definition", definition.toString());
    }
    m.put("schedule", fingerprint);
    m.put("planned_at", plannedAt.toString());
    if (requestedBy != null) {
      m.put("manual", true);
      m.put("requested_by", requestedBy);
    }
    return JSON.writeValueAsString(m);
  }

  static Instant plannedAt(JsonNode payload) {
    return Instant.parse(payload.path("planned_at").asString());
  }

  // ---------------------------------------------------------------- 지금 실행

  /**
   * 지금 실행. 기다리는 회차가 있으면 그 작업을 앞당긴다. 끝난 뒤 다음 회차를 다시 계산하므로 원래 예정 시각의 실행은 그대로 남는다.
   *
   * @param ctx admin인지는 호출자가 확인한다
   */
  public void runNow(RecordContext ctx, UUID definition) {
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          lock(jdbc);
          RecordData r =
              records
                  .get(ctx, TABLE, definition, DisplayMode.FALSE)
                  .orElseThrow(RecordErrors::recordNotFound);
          String key = GROUP_PREFIX + definition;
          Existing open =
              open(jdbc).stream().filter(e -> e.groupKey().equals(key)).findFirst().orElse(null);
          if (open != null && ("running".equals(open.state()) || open.manual())) {
            throw alreadyRunning();
          }
          Schedule schedule = Schedule.parse(r, defaultZone(ctx.tenant()), new ArrayList<>());
          String fingerprint = schedule == null ? "" : schedule.fingerprint();
          if (open == null) {
            queue.enqueue(
                RecordContext.system(ctx.tenant(), ACTOR),
                new JobRequest(
                    ScheduledScriptJob.TYPE,
                    (String) r.get("name"),
                    payload(definition, fingerprint, Instant.now(), ctx.actor()),
                    null,
                    JobRequest.DEFAULT_PRIORITY,
                    key));
          } else {
            // 간격 일정의 기준이 되는 원래 예정 시각을 유지한다
            String payload =
                payload(definition, fingerprint, plannedAt(open.payload()), ctx.actor());
            int updated =
                jdbc.sql(
                        """
                        UPDATE "sys_job" SET "run_at" = now(), "payload" = ?::jsonb,
                               "sys_updated_on" = now(), "sys_updated_by" = ?,
                               "sys_mod_count" = "sys_mod_count" + 1
                         WHERE "sys_id" = ? AND "state" = 'ready'
                        """)
                    .params(payload, ACTOR, open.sysId())
                    .update();
            if (updated == 0) {
              throw alreadyRunning(); // 그 사이 예정 시각이 되어 실행기가 꺼냈다
            }
            queue.wakeAfterCommit(ctx.tenant());
          }
          audit.event(
              TABLE,
              definition,
              "run_now",
              null,
              (String) r.get("name"),
              ctx.userName(),
              ctx.impersonatorName() == null ? null : "impersonated by " + ctx.impersonatorName());
          return null;
        });
  }

  private static ApiException alreadyRunning() {
    return new ApiException(
        HttpStatus.CONFLICT, "JOB_ALREADY_RUNNING", Msg.of("server.schedule.alreadyRunning"));
  }

  // ---------------------------------------------------------------- SQL

  /** 테넌트 하나의 예약은 한 번에 한 곳에서만 바꾼다 (서버가 여러 대여도 같은 회차를 두 번 넣지 않는다). */
  private static void lock(JdbcClient jdbc) {
    jdbc.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtext(current_schema() || ':sysauto'))")
        .query(Integer.class)
        .single();
  }

  private static List<Existing> open(JdbcClient jdbc) {
    return jdbc.sql(
            """
            SELECT "sys_id", "group_key", "state", "payload"::text AS "payload", "finished_at"
              FROM "sys_job"
             WHERE "group_key" LIKE 'schedule:%' AND "state" IN ('ready', 'running')
            """)
        .query((rs, i) -> existing(rs))
        .list();
  }

  private static Optional<Existing> last(JdbcClient jdbc, String key) {
    return jdbc.sql(
            """
            SELECT "sys_id", "group_key", "state", "payload"::text AS "payload", "finished_at"
              FROM "sys_job" WHERE "group_key" = ? ORDER BY "sequence" DESC LIMIT 1
            """)
        .param(key)
        .query((rs, i) -> existing(rs))
        .optional();
  }

  private static Existing existing(java.sql.ResultSet rs) throws java.sql.SQLException {
    OffsetDateTime finished = rs.getObject("finished_at", OffsetDateTime.class);
    return new Existing(
        rs.getObject("sys_id", UUID.class),
        rs.getString("group_key"),
        rs.getString("state"),
        JSON.readTree(rs.getString("payload")),
        finished == null ? null : finished.toInstant());
  }

  private static void cancel(JdbcClient jdbc, UUID job) {
    jdbc.sql(
            """
            UPDATE "sys_job"
               SET "state" = 'cancelled', "last_error" = 'The schedule was changed or turned off',
                   "finished_at" = now(), "sys_updated_on" = now(), "sys_updated_by" = ?,
                   "sys_mod_count" = "sys_mod_count" + 1
             WHERE "sys_id" = ? AND "state" = 'ready'
            """)
        .params(ACTOR, job)
        .update();
  }

  /** 서버가 꺼져 끝을 기록하지 못한 실행 */
  private static void closeInterruptedRuns(JdbcClient jdbc) {
    jdbc.sql(
            """
            UPDATE "sysauto_run" r
               SET "state" = 'interrupted', "finished_at" = now(), "sys_updated_on" = now(),
                   "error" = 'The server stopped before the result was saved'
             WHERE r."state" = 'running'
               AND NOT EXISTS (SELECT 1 FROM "sys_job" j
                                WHERE j."sys_id" = r."job" AND j."state" = 'running')
            """)
        .update();
  }
}
