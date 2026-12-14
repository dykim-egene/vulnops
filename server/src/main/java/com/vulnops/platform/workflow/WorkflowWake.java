package com.vulnops.platform.workflow;

import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.tenant.TenantJdbc;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * wait 스텝을 정한 시각에 깨운다 (P-13 §8, M8.4d-2): 시간·날짜 필드는 기다림이 끝난 것, 조건·이벤트는 최대 시간이 지난 것({@code
 * timed_out}). 그 사이 조건·이벤트로 이미 깨웠거나 실행을 취소했으면 아무것도 하지 않는다.
 */
@Component
class WorkflowWake implements JobHandler {

  static final String TYPE = "workflow.wake";

  private final WorkflowEngine engine;
  private final TenantJdbc tenantJdbc;

  WorkflowWake(WorkflowEngine engine, TenantJdbc tenantJdbc) {
    this.engine = engine;
    this.tenantJdbc = tenantJdbc;
  }

  /**
   * @param key 기다리기 시작할 때의 스텝 수
   * @param timeout 최대 시간으로 깨우는지 (조건·이벤트)
   */
  static JobRequest request(
      String workflow, UUID run, String step, int key, boolean timeout, OffsetDateTime at) {
    ObjectNode payload = WorkflowValues.JSON.createObjectNode();
    payload.put("run", run.toString());
    payload.put("step", step);
    payload.put("key", key);
    payload.put("timed_out", timeout);
    return new JobRequest(
        TYPE,
        "Workflow " + workflow + " wait " + step,
        WorkflowValues.JSON.writeValueAsString(payload),
        at,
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
  public java.time.Duration timeout() {
    return java.time.Duration.ofSeconds(30);
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    JsonNode p = WorkflowService.parse(job.payload());
    RecordContext system = RecordContext.system(ctx.tenant(), job.actor());
    tenantJdbc.inTenant(
        ctx.tenant(),
        j -> {
          engine.wake(
              system,
              UUID.fromString(p.path("run").asString()),
              p.path("step").asString(),
              p.path("key").asInt(),
              p.path("timed_out").asBoolean());
          return null;
        });
  }
}
