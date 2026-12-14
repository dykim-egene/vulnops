package com.vulnops.platform.workflow;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.Schedule;
import com.vulnops.platform.job.ScheduleSource;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 예약 트리거 (P-13 §4.2, M8.4d-3a). 게시한 예약 워크플로우의 일정을 작업 큐에 알리고({@link ScheduleSource}), 회차마다 실행을 시작한다.
 * 테이블이 있으면 조건에 맞는 레코드마다 하나씩 시작한다(상한 {@link Program#MAX_SCHEDULED_RECORDS}, 넘으면 시작하지 않고 오류). 실행 사용자는
 * 필수다 (system으로 대신 실행하지 않는다).
 */
@Component
class WorkflowSchedule implements ScheduleSource, JobHandler {

  static final String TYPE = "workflow.scheduled";

  private static final Logger log = LoggerFactory.getLogger(WorkflowSchedule.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final WorkflowCache cache;
  private final ObjectProvider<RecordService> records;
  private final ObjectProvider<WorkflowRuns> runs;

  WorkflowSchedule(
      WorkflowCache cache,
      ObjectProvider<RecordService> records,
      ObjectProvider<WorkflowRuns> runs) {
    this.cache = cache;
    this.records = records;
    this.runs = runs;
  }

  // ---------------------------------------------------------------- 일정

  @Override
  public List<Entry> schedules(TenantKey tenant, ZoneId defaultZone) {
    List<Entry> out = new ArrayList<>();
    for (Published wf : cache.active(tenant)) {
      Program.Trigger t = wf.program().trigger();
      if (!Program.SCHEDULED.equals(t.type()) || t.schedule() == null) {
        continue;
      }
      List<FieldError> errors = new ArrayList<>();
      Schedule schedule = Schedule.parse(t.schedule()::get, defaultZone, errors);
      if (schedule == null) {
        log.warn("Workflow {} of {} has an invalid schedule", wf.sysId(), tenant);
        continue;
      }
      out.add(
          new Entry(
              "workflow:" + wf.sysId(),
              TYPE,
              "Workflow " + wf.name(),
              wf.sysId(),
              schedule,
              publishedOn(tenant, wf.version())));
    }
    return out;
  }

  /** 게시한 시각 ("한 번" 일정의 늦은 실행 한도) */
  private Instant publishedOn(TenantKey tenant, UUID version) {
    return records
        .getObject()
        .get(RecordContext.system(tenant), WorkflowService.VERSION, version, DisplayMode.FALSE)
        .map(v -> v.get("published_on"))
        .filter(OffsetDateTime.class::isInstance)
        .map(v -> ((OffsetDateTime) v).toInstant())
        .orElse(Instant.EPOCH);
  }

  // ---------------------------------------------------------------- 회차

  @Override
  public String type() {
    return TYPE;
  }

  /** 레코드마다 시작을 따로 커밋한다 (한 건의 실패가 다른 건을 되돌리지 않게) */
  @Override
  public Mode mode() {
    return Mode.EXTERNAL;
  }

  @Override
  public Duration timeout() {
    return Duration.ofMinutes(5);
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    UUID id = UUID.fromString(JSON.readTree(job.payload()).path("definition").asString());
    TenantKey tenant = ctx.tenant();
    Published wf =
        cache.active(tenant).stream().filter(p -> p.sysId().equals(id)).findFirst().orElse(null);
    if (wf == null || !Program.SCHEDULED.equals(wf.program().trigger().type())) {
      return; // 중지했거나 트리거를 바꿨다. 큐는 다음 맞추기에서 정리된다
    }
    WorkflowRuns r = runs.getObject();
    if (wf.runAs() == null) {
      r.error(
          tenant,
          ctx.actor(),
          wf,
          "Scheduled workflow was not started: set Run as to start it on a schedule");
      return;
    }
    Program.Trigger t = wf.program().trigger();
    if (t.table() == null) {
      r.start(tenant, start(wf, null, null, ctx.actor()));
      return;
    }
    RecordService rs = records.getObject();
    RecordContext system = RecordContext.system(tenant, ctx.actor());
    String condition = t.condition() == null ? "" : t.condition() + "^";
    long matched =
        rs.count(system, t.table(), EncodedQuery.parse(t.condition() == null ? "" : t.condition()));
    if (matched > Program.MAX_SCHEDULED_RECORDS) {
      r.error(
          tenant,
          ctx.actor(),
          wf,
          "Scheduled workflow was not started: "
              + matched
              + " records match the condition. The limit is "
              + Program.MAX_SCHEDULED_RECORDS);
      return;
    }
    EncodedQuery query = EncodedQuery.parse(condition + "ORDERBYsys_id");
    List<RecordData> matches = new ArrayList<>();
    while (true) {
      List<RecordData> page =
          rs.query(
                  system,
                  t.table(),
                  query,
                  RecordService.MAX_LIMIT,
                  matches.size(),
                  DisplayMode.FALSE)
              .rows();
      matches.addAll(page);
      if (page.size() < RecordService.MAX_LIMIT || matches.size() > Program.MAX_SCHEDULED_RECORDS) {
        break;
      }
    }
    int failed = 0;
    for (RecordData record : matches) {
      try {
        TableMeta table = rs.table(system, record.table());
        if (!WorkflowService.appliesTo(t, table)) {
          continue;
        }
        r.start(tenant, start(wf, table, record, ctx.actor()));
      } catch (RuntimeException e) {
        failed++;
        log.warn(
            "Scheduled workflow {} of {} could not start for a record: {}",
            wf.sysId(),
            tenant,
            e.getClass().getSimpleName());
      }
    }
    if (failed > 0) {
      r.error(
          tenant,
          ctx.actor(),
          wf,
          "Scheduled workflow could not start for "
              + failed
              + " of "
              + matches.size()
              + " records");
    }
  }

  private static WorkflowRuns.Start start(
      Published wf, TableMeta table, RecordData record, String actor) {
    return new WorkflowRuns.Start(wf, Program.SCHEDULED, table, record, null, null, null, actor);
  }
}
