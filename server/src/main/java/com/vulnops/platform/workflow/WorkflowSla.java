package com.vulnops.platform.workflow;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.sla.SlaListener;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * SLA 트리거 (P-16 §7, M8.5c-1): 기준점에 닿으면 그 정의와 비율을 고른 워크플로우를 대상 레코드로 시작한다. 측정과 같은 트랜잭션에서는 작업만 등록한다.
 * 시작한 사람이 없으므로 실행 사용자는 워크플로우에 정해야 한다.
 */
@Component
class WorkflowSla implements SlaListener, JobHandler {

  static final String TYPE = "workflow.sla";

  private final WorkflowCache cache;
  private final ObjectProvider<JobQueue> queue;
  private final ObjectProvider<WorkflowRuns> runs;
  private final ObjectProvider<RecordService> records;
  private final ObjectProvider<ScriptConditions> conditions;
  private final TenantJdbc tenantJdbc;

  WorkflowSla(
      WorkflowCache cache,
      ObjectProvider<JobQueue> queue,
      ObjectProvider<WorkflowRuns> runs,
      ObjectProvider<RecordService> records,
      ObjectProvider<ScriptConditions> conditions,
      TenantJdbc tenantJdbc) {
    this.cache = cache;
    this.queue = queue;
    this.runs = runs;
    this.records = records;
    this.conditions = conditions;
    this.tenantJdbc = tenantJdbc;
  }

  @Override
  public void reached(RecordContext system, Reached r) {
    if (cache.active(system.tenant()).stream()
        .noneMatch(wf -> matches(wf.program().trigger(), r.sla(), r.percent()))) {
      return;
    }
    ObjectNode payload = WorkflowValues.JSON.createObjectNode();
    payload.put("table", r.table());
    payload.put("document", r.document().toString());
    payload.set("sla", values(r.sla(), r.due(), r.percent(), r.breached()));
    queue
        .getObject()
        .enqueueDerived(
            system,
            JobRequest.now(
                TYPE,
                "SLA " + r.sla() + " " + r.percent() + "% workflows",
                WorkflowValues.JSON.writeValueAsString(payload)));
  }

  private static boolean matches(Program.Trigger t, String sla, int percent) {
    return Program.SLA.equals(t.type()) && sla.equals(t.sla()) && percent == t.at();
  }

  /** {@code trigger.sla} */
  private static ObjectNode values(String name, Instant due, int percent, boolean breached) {
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    out.put("name", name);
    out.put("due", due == null ? null : OffsetDateTime.ofInstant(due, ZoneOffset.UTC).toString());
    out.put("percent", percent);
    out.put("breached", breached);
    return out;
  }

  /** 모의 실행·실제 실행 시험의 {@code trigger.sla}: 고른 기준점에 지금 닿은 것으로 한다 (다른 트리거면 null) */
  static ObjectNode sample(Program.Trigger t) {
    return Program.SLA.equals(t.type())
        ? values(t.sla(), Instant.now(), t.at(), t.at() >= 100)
        : null;
  }

  // ---------------------------------------------------------------- 작업

  @Override
  public String type() {
    return TYPE;
  }

  @Override
  public Mode mode() {
    return Mode.TRANSACTIONAL;
  }

  @Override
  public Duration timeout() {
    return Duration.ofMinutes(2);
  }

  @Override
  public int maxAttempts() {
    return 3;
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    JsonNode p = WorkflowValues.JSON.readTree(job.payload());
    ObjectNode sla = (ObjectNode) p.path("sla");
    RecordContext system = RecordContext.system(ctx.tenant(), ctx.actor());
    RecordService rs = records.getObject();
    RecordData record =
        rs.get(
                system,
                p.path("table").asString(),
                UUID.fromString(p.path("document").asString()),
                DisplayMode.FALSE)
            .orElse(null);
    if (record == null) {
      return;
    }
    TableMeta table = rs.table(system, record.table());
    for (Published wf : cache.active(ctx.tenant())) {
      if (matches(
          wf.program().trigger(), sla.path("name").asString(), sla.path("percent").asInt())) {
        start(system, wf, table, record, sla);
      }
    }
  }

  /** 워크플로우 하나. 오류는 다른 워크플로우를 막지 않는다 */
  private void start(
      RecordContext system, Published wf, TableMeta table, RecordData record, ObjectNode sla) {
    Program.Trigger t = wf.program().trigger();
    try {
      tenantJdbc.inSavepoint(
          system.tenant(),
          j -> {
            if (WorkflowService.appliesTo(t, table)
                && conditions
                    .getObject()
                    .matches(system, table, t.condition(), record, "Workflow " + wf.name())) {
              runs.getObject()
                  .start(
                      system.tenant(),
                      new WorkflowRuns.Start(
                          wf,
                          Program.SLA,
                          table,
                          record,
                          null,
                          null,
                          null,
                          system.actor(),
                          sla.deepCopy()));
            }
            return null;
          });
    } catch (RuntimeException ex) {
      runs.getObject()
          .error(
              system.tenant(),
              system.actor(),
              wf,
              "Workflow could not be started by SLA "
                  + t.sla()
                  + ": "
                  + WorkflowEngine.describe(ex));
    }
  }
}
