package com.vulnops.platform.sla;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;

/** 측정의 시작·정지·재개·완료·취소와 기준점 기록 (P-16 §5·§6). 시각은 작업이 실행된 때가 아니라 레코드를 저장한 때다. */
@Component
class SlaEngine {

  static final String RECORD = "sys_sla_record";
  static final String RUNNING = "running";
  static final String PAUSED = "paused";
  static final String COMPLETED = "completed";
  static final String CANCELLED = "cancelled";
  static final String OPEN_QUERY = "stateINrunning,paused";

  /** 아직 반영하지 않은 저장이 있으면 기준점 확인을 이만큼 미룬다 */
  private static final int WAIT_SECONDS = 10;

  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final SlaCalendars calendars;
  private final ObjectProvider<JobQueue> queue;
  private final SyslogWriter syslog;
  private final SlaReached reached;

  SlaEngine(
      TenantJdbc tenantJdbc,
      RecordService records,
      SlaCalendars calendars,
      ObjectProvider<JobQueue> queue,
      SyslogWriter syslog,
      SlaReached reached) {
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.calendars = calendars;
    this.queue = queue;
    this.syslog = syslog;
    this.reached = reached;
  }

  // ---------------------------------------------------------------- 저장 반영

  void evaluate(TenantKey tenant, JsonNode payload) {
    UUID document = UUID.fromString(payload.path("document").asString());
    Instant at = OffsetDateTime.parse(payload.path("at").asString()).toInstant();
    RecordContext system = RecordContext.system(tenant);
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          if (payload.path("deleted").asBoolean(false)) {
            for (UUID id : lock(jdbc, "\"document\" = ?", document)) {
              end(system, record(system, id), CANCELLED, at);
            }
            return null;
          }
          for (JsonNode n : payload.path("sla")) {
            UUID sla = UUID.fromString(n.path("id").asString());
            Optional<RecordData> found =
                records.get(system, SlaDefinition.TABLE, sla, DisplayMode.FALSE);
            if (found.isEmpty()) {
              continue;
            }
            SlaDefinition d = SlaDefinition.of(found.get());
            try {
              // 한 정의의 오류가 다른 정의의 측정을 막지 않는다
              tenantJdbc.inSavepoint(
                  tenant,
                  j -> {
                    apply(system, j, d, payload.path("table").asString(), document, at, n);
                    return null;
                  });
            } catch (RuntimeException e) {
              SlaTrigger.error(syslog, tenant, sla, d.name(), "SLA could not be measured", e);
            }
          }
          return null;
        });
  }

  private void apply(
      RecordContext system,
      JdbcClient jdbc,
      SlaDefinition d,
      String table,
      UUID document,
      Instant at,
      JsonNode n) {
    boolean start = n.path("start").asBoolean();
    boolean pause = n.path("pause").asBoolean();
    boolean stop = n.path("stop").asBoolean();
    Instant target = instant(n, "target");
    List<UUID> open = lock(jdbc, "\"document\" = ? AND \"sla\" = ?", document, d.sysId());
    if (open.isEmpty()) {
      if (d.active() && start && !stop && (!d.byField() || target != null)) {
        start(system, d, table, document, at, instant(n, "from"), target, pause);
      }
      return;
    }
    RecordData r = record(system, open.getFirst());
    if (stop) {
      end(system, r, COMPLETED, at);
      return;
    }
    boolean byField = SlaTerms.fromJson((String) r.get("definition")).byField();
    if ((!start && d.cancelWhenUnmatched()) || (byField && d.byField() && target == null)) {
      end(system, r, CANCELLED, at);
      return;
    }
    if (byField && d.byField() && !target.equals(instant(r, "target_at"))) {
      r = retarget(system, r, target, at);
    }
    boolean paused = PAUSED.equals(r.get("state"));
    if (pause && !paused) {
      pause(system, r, at);
    } else if (!pause && paused) {
      resume(system, r, at);
    }
  }

  private void start(
      RecordContext system,
      SlaDefinition d,
      String table,
      UUID document,
      Instant at,
      Instant from,
      Instant target,
      boolean paused) {
    SlaTerms terms = d.terms(calendars.load(system.tenant(), d.calendar()));
    Instant started = from == null ? at : from;
    if (started.isBefore(at.minusSeconds(WorkCalendar.MAX_YEARS * 366L * 86400))) {
      throw new WorkCalendar.UnreachableException();
    }
    SlaClock clock = new SlaClock(terms, started, target, 0, paused ? at : null);
    Map<String, Object> v = new HashMap<>();
    v.put("sla", d.sysId());
    v.put("table_name", table);
    v.put("document", document);
    v.put("state", paused ? PAUSED : RUNNING);
    v.put("started_at", utc(started));
    v.put("target_at", utc(clock.due()));
    v.put("paused_at", paused ? utc(at) : null);
    v.put("definition", terms.toJson());
    v.putAll(reach(clock, 0, at));
    RecordData r = record(system, records.insert(system, RECORD, v).sysId());
    fire(system, 0, r);
    schedule(system, r);
  }

  private void pause(RecordContext system, RecordData r, Instant at) {
    SlaClock clock = clock(r);
    Map<String, Object> v = reach(clock, reached(r), at);
    v.put("state", PAUSED);
    v.put("paused_at", utc(at));
    fire(system, reached(r), update(system, r, v));
  }

  private void resume(RecordContext system, RecordData r, Instant at) {
    ArrayNode pauses = pauses(r);
    Instant from = instant(r, "paused_at");
    pauses.addArray().add(utc(from).toString()).add(utc(at).toString());
    SlaClock old = clock(r);
    long paused = old.pausedSeconds() + old.terms().calendar().between(from, at);
    SlaClock clock = new SlaClock(old.terms(), old.started(), old.target(), paused, null);
    Map<String, Object> v = reach(clock, reached(r), at);
    v.put("state", RUNNING);
    v.put("paused_at", null);
    v.put("pauses", SlaTerms.JSON.writeValueAsString(pauses));
    v.put("paused_seconds", paused);
    v.put("target_at", utc(clock.due()));
    RecordData saved = update(system, r, v);
    fire(system, reached(r), saved);
    schedule(system, saved);
  }

  /** 기한 필드가 바뀌었다 */
  private RecordData retarget(RecordContext system, RecordData r, Instant target, Instant at) {
    SlaClock old = clock(r);
    SlaClock clock =
        new SlaClock(old.terms(), old.started(), target, old.pausedSeconds(), old.pausedAt());
    int reached = highest(clock, at);
    Map<String, Object> v = new HashMap<>();
    v.put("target_at", utc(target));
    v.put("breached", reached >= SlaTerms.BREACH);
    // 기한이 늦춰지면 아직 닿지 않은 기준점으로 되돌린다
    v.put("reached", reached);
    RecordData saved = update(system, r, v);
    fire(system, reached(r), saved);
    schedule(system, saved);
    return saved;
  }

  private void end(RecordContext system, RecordData r, String state, Instant at) {
    SlaClock clock = clock(r);
    Map<String, Object> v = new HashMap<>();
    v.put("state", state);
    v.put("ended_at", utc(at));
    v.put("elapsed_seconds", clock.elapsed(at));
    // 기준점 작업이 늦거나 일러도 저장한 시각으로 다시 판단한다
    v.put("breached", clock.late(at));
    update(system, r, v);
  }

  // ---------------------------------------------------------------- 기준점

  void timer(TenantKey tenant, UUID id, int revision, Instant now) {
    RecordContext system = RecordContext.system(tenant);
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          if (lock(jdbc, "\"sys_id\" = ?", id).isEmpty()) {
            return null;
          }
          RecordData r = record(system, id);
          if (!RUNNING.equals(r.get("state")) || revision(r) != revision) {
            return null;
          }
          if (pendingSave(jdbc, (UUID) r.get("document"))) {
            enqueueTimer(system, r, now.plusSeconds(WAIT_SECONDS));
            return null;
          }
          Map<String, Object> v = reach(clock(r), reached(r), now);
          if (!v.isEmpty()) {
            // 멈춤·완료와 겹치지 않게 revision은 그대로 둔다 (기준점 작업은 하나뿐이다)
            records.update(system, RECORD, id, v, null, false);
          }
          RecordData saved = record(system, id);
          fire(system, reached(r), saved);
          schedule(system, saved);
          return null;
        });
  }

  /** 같은 레코드의 아직 반영하지 않은 저장 */
  private static boolean pendingSave(JdbcClient jdbc, UUID document) {
    return jdbc.sql(
                "SELECT count(*) FROM \"sys_job\" WHERE \"group_key\" = ? AND \"state\" IN"
                    + " ('ready', 'running')")
            .param(SlaJob.group(document))
            .query(Long.class)
            .single()
        > 0;
  }

  /** 새 기준점에 닿았으면 알림과 워크플로우를 등록한다. 완료와 다시 계산에서는 부르지 않는다 (P-16 §7) */
  private void fire(RecordContext system, int before, RecordData saved) {
    if (reached(saved) > before) {
      reached.fire(system, saved);
    }
  }

  /** 새로 지난 기준점 가운데 가장 높은 것 (없으면 빈 값) */
  private static Map<String, Object> reach(SlaClock clock, int reached, Instant now) {
    int highest = highest(clock, now);
    Map<String, Object> v = new HashMap<>();
    if (highest > reached) {
      v.put("reached", highest);
      v.put("reached_at", utc(now));
      if (highest >= SlaTerms.BREACH) {
        v.put("breached", true);
      }
    }
    return v;
  }

  /** {@code now}까지 지난 가장 높은 기준점 (없으면 0) */
  private static int highest(SlaClock clock, Instant now) {
    int out = 0;
    for (int p : clock.terms().checkpoints()) {
      if (clock.passed(p, now)) {
        out = p;
      }
    }
    return out;
  }

  private void schedule(RecordContext system, RecordData r) {
    if (!RUNNING.equals(r.get("state"))) {
      return;
    }
    SlaClock clock = clock(r);
    for (int p : clock.terms().checkpoints()) {
      if (p > reached(r)) {
        enqueueTimer(system, r, clock.at(p));
        return;
      }
    }
  }

  private void enqueueTimer(RecordContext system, RecordData r, Instant at) {
    queue
        .getObject()
        .enqueueDerived(
            system,
            SlaTimerJob.request(
                SlaTerms.fromJson((String) r.get("definition")).name(),
                r.sysId(),
                revision(r),
                at));
  }

  // ---------------------------------------------------------------- 다시 계산

  /** 진행 중인 측정에 지금의 정의·시간표·휴일을 적용한다. 이미 지난 기준점은 지난 것으로만 적는다 (P-16 §10) */
  RecordData recalculate(RecordContext ctx, UUID id, Instant now) {
    RecordContext system = RecordContext.system(ctx.tenant());
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          records
              .get(system, RECORD, id, DisplayMode.FALSE)
              .orElseThrow(RecordErrors::recordNotFound);
          if (lock(jdbc, "\"sys_id\" = ?", id).isEmpty()) {
            throw new ApiException(
                HttpStatus.CONFLICT, "SLA_NOT_OPEN", Msg.of("server.sla.notOpen"));
          }
          RecordData r = record(system, id);
          SlaDefinition d =
              SlaDefinition.of(
                  records
                      .get(system, SlaDefinition.TABLE, (UUID) r.get("sla"), DisplayMode.FALSE)
                      .orElseThrow(RecordErrors::recordNotFound));
          SlaTerms terms = d.terms(calendars.load(ctx.tenant(), d.calendar()));
          Instant target = null;
          if (d.byField()) {
            target =
                records
                    .get(
                        system,
                        (String) r.get("table_name"),
                        (UUID) r.get("document"),
                        DisplayMode.FALSE)
                    .map(doc -> instant(doc, d.targetField()))
                    .orElseThrow(() ->
                        new ApiException(
                            HttpStatus.CONFLICT, "SLA_NO_TARGET", Msg.of("server.sla.noTarget")));
          }
          long paused = 0;
          for (JsonNode p : pauses(r)) {
            paused +=
                terms
                    .calendar()
                    .between(
                        OffsetDateTime.parse(p.get(0).asString()).toInstant(),
                        OffsetDateTime.parse(p.get(1).asString()).toInstant());
          }
          SlaClock clock =
              new SlaClock(
                  terms, instant(r, "started_at"), target, paused, instant(r, "paused_at"));
          int reached = highest(clock, now);
          Map<String, Object> v = new HashMap<>();
          v.put("definition", terms.toJson());
          v.put("target_at", utc(clock.due()));
          v.put("paused_seconds", paused);
          v.put("reached", reached);
          v.put("breached", reached >= SlaTerms.BREACH);
          // 감사에 다시 계산한 사람을 남긴다
          RecordData saved = update(ctx.elevated(), r, v);
          schedule(system, saved);
          return saved;
        });
  }

  // ---------------------------------------------------------------- 도움

  /** 진행 중인 측정을 잠근다. {@code where}는 이 클래스의 상수 식만 */
  private static List<UUID> lock(JdbcClient jdbc, String where, Object... params) {
    return jdbc.sql(
            "SELECT \"sys_id\" FROM \"sys_sla_record\" WHERE "
                + where
                + " AND \"state\" IN ('running', 'paused') ORDER BY \"sys_id\" FOR UPDATE")
        .params(params)
        .query(UUID.class)
        .list();
  }

  private RecordData record(RecordContext system, UUID id) {
    return records.get(system, RECORD, id, DisplayMode.FALSE).orElseThrow();
  }

  private RecordData update(RecordContext ctx, RecordData r, Map<String, Object> values) {
    Map<String, Object> v = new HashMap<>(values);
    v.put("revision", revision(r) + 1);
    records.update(ctx, RECORD, r.sysId(), v, null, false);
    return record(RecordContext.system(ctx.tenant()), r.sysId());
  }

  static SlaClock clock(RecordData r) {
    SlaTerms terms = SlaTerms.fromJson((String) r.get("definition"));
    return new SlaClock(
        terms,
        instant(r, "started_at"),
        terms.byField() ? instant(r, "target_at") : null,
        ((Number) r.get("paused_seconds")).longValue(),
        instant(r, "paused_at"));
  }

  private static ArrayNode pauses(RecordData r) {
    return r.get("pauses") instanceof String s
        ? (ArrayNode) SlaTerms.JSON.readTree(s)
        : SlaTerms.JSON.createArrayNode();
  }

  private static int reached(RecordData r) {
    return ((Number) r.get("reached")).intValue();
  }

  private static int revision(RecordData r) {
    return ((Number) r.get("revision")).intValue();
  }

  static Instant instant(RecordData r, String field) {
    return r.get(field) instanceof OffsetDateTime t ? t.toInstant() : null;
  }

  private static Instant instant(JsonNode n, String field) {
    return n.hasNonNull(field) ? OffsetDateTime.parse(n.path(field).asString()).toInstant() : null;
  }

  static OffsetDateTime utc(Instant at) {
    return at == null ? null : OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
  }
}
