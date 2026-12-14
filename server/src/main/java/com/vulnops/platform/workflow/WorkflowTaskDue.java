package com.vulnops.platform.workflow;

import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 작업 기한이 지났을 때 (P-13 §6.1, M8.4d-3b). 작업을 만들 때 기한 시각에 등록한다. 그 사이 작업을 끝냈거나 기한이 바뀌었으면 아무것도 하지 않는다.
 * 실행과 같은 group key라 그 실행의 스텝과 겹쳐 돌지 않는다.
 */
@Component
class WorkflowTaskDue implements JobHandler {

  static final String TYPE = "workflow.task_due";

  private final WorkflowTasks tasks;
  private final TenantJdbc tenantJdbc;

  WorkflowTaskDue(WorkflowTasks tasks, TenantJdbc tenantJdbc) {
    this.tasks = tasks;
    this.tenantJdbc = tenantJdbc;
  }

  static JobRequest request(String workflow, UUID run, UUID task, String step, OffsetDateTime due) {
    ObjectNode payload = WorkflowValues.JSON.createObjectNode();
    payload.put("task", task.toString());
    payload.put("due", due.toString());
    return new JobRequest(
        TYPE,
        "Workflow " + workflow + " task " + step + " due",
        WorkflowValues.JSON.writeValueAsString(payload),
        due,
        JobRequest.DEFAULT_PRIORITY,
        WorkflowEngine.group(run));
  }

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
    return Duration.ofSeconds(30);
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    JsonNode p = WorkflowService.parse(job.payload());
    RecordContext system = RecordContext.system(ctx.tenant(), job.actor());
    tenantJdbc.inTenant(
        ctx.tenant(),
        j -> {
          tasks.overdue(
              system,
              j,
              UUID.fromString(p.path("task").asString()),
              OffsetDateTime.parse(p.path("due").asString()));
          return null;
        });
  }
}
