package com.vulnops.platform.workflow;

import com.vulnops.platform.approval.ApprovalListener;
import com.vulnops.platform.approval.ApprovalResult;
import com.vulnops.platform.approval.ApprovalService;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.workflow.Program.Approval;
import com.vulnops.platform.workflow.Program.Instruction;
import com.vulnops.platform.workflow.Program.ResultStep;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * 결재 결과를 받아 실행을 잇는다 (P-13 §6.2, ADR-011 결정 2). 결정과 같은 트랜잭션에서 결과 값을 저장하고 다음 스텝 작업을 등록하므로, 결과 값 저장이
 * 실패하면 결정도 저장되지 않는다. 워크플로우 밖에서 결재가 취소되면 실행도 취소한다.
 */
@Component
class WorkflowApprovals implements ApprovalListener {

  static final String SOURCE = ApprovalService.SOURCE_WORKFLOW;

  private final WorkflowEngine engine;
  private final WorkflowRuns runs;

  WorkflowApprovals(WorkflowEngine engine, WorkflowRuns runs) {
    this.engine = engine;
    this.runs = runs;
  }

  @Override
  public String source() {
    return SOURCE;
  }

  @Override
  public UUID mailTo(RecordContext ctx, UUID sourceRef) {
    return runs.liveTester(ctx.tenant(), sourceRef);
  }

  @Override
  public void onResult(RecordContext ctx, ApprovalResult result) {
    if (result.sourceRef() == null) {
      return;
    }
    RecordContext system = RecordContext.system(ctx.tenant(), ctx.actor());
    RecordData run = engine.lock(system, result.sourceRef());
    if (run == null
        || !WorkflowRuns.WAITING.equals(run.get("status"))
        || !result
            .request()
            .toString()
            .equals(WorkflowEngine.waiting(run).path("request").asString(null))) {
      return; // 이미 취소했거나 다른 결재를 기다린다
    }
    if ("cancelled".equals(result.state())) {
      runs.cancel(system, run, false);
      return;
    }
    String step = WorkflowEngine.waiting(run).path("step").asString();
    Program program = engine.program(system, run);
    int at = program.positionOf(step);
    Instruction i = at < 0 ? null : program.code().get(at);
    if (!(i instanceof Approval approval)) {
      return;
    }
    ResultStep r = approval.results().get(result.state());
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    out.put("result", result.state());
    out.put("request", result.request().toString());
    UUID last = result.lastApprover();
    out.put("last_approver", last == null ? null : last.toString());
    out.put("comments", result.comments());
    engine.resume(
        system,
        run,
        step,
        "approval",
        out,
        r == null ? null : r.values(),
        Map.of(),
        r == null ? Program.NEXT : r.target(),
        null);
  }
}
