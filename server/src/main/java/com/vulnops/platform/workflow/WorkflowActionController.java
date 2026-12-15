package com.vulnops.platform.workflow;

import com.vulnops.common.ApiResult;
import com.vulnops.common.MessageResolver;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.workflow.WorkflowController.DraftBody;
import com.vulnops.platform.workflow.WorkflowController.DraftView;
import com.vulnops.platform.workflow.WorkflowController.ProblemView;
import com.vulnops.platform.workflow.WorkflowController.Problems;
import com.vulnops.platform.workflow.WorkflowController.ValidateInput;
import com.vulnops.platform.workflow.WorkflowController.Versions;
import com.vulnops.platform.workflow.WorkflowService.Draft;
import com.vulnops.platform.workflow.WorkflowService.VersionInfo;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 사용자 정의 액션 API (P-13 §7.2·§14.10). 액션 레코드는 Table API로 만들고 지우며, 초안·게시·시험은 이 API만 한다. 버전·초안 테이블은
 * Table API로 쓸 수 없다.
 */
@RestController
class WorkflowActionController {

  record ActionList(List<WorkflowActionService.Summary> actions) {}

  record PublishInput(String notes) {}

  record UsageList(List<WorkflowActionService.Usage> workflows) {}

  private final WorkflowActionService service;
  private final WorkflowSimulator simulator;
  private final MessageResolver messages;

  WorkflowActionController(
      WorkflowActionService service, WorkflowSimulator simulator, MessageResolver messages) {
    this.service = service;
    this.simulator = simulator;
    this.messages = messages;
  }

  @GetMapping("/api/v1/workflow/action")
  ApiResult<ActionList> list() {
    return ApiResult.of(new ActionList(service.list(RecordContext.currentUser())));
  }

  @GetMapping("/api/v1/workflow/action/{id}/draft")
  ApiResult<DraftView> draft(@PathVariable UUID id) {
    Draft d = service.draft(RecordContext.currentUser(), id);
    return ApiResult.of(new DraftView(d.definition(), d.modCount()));
  }

  @PutMapping("/api/v1/workflow/action/{id}/draft")
  ApiResult<DraftView> saveDraft(@PathVariable UUID id, @RequestBody DraftBody in) {
    Draft d =
        service.saveDraft(
            RecordContext.currentUser(),
            id,
            in.definition(),
            in.mod_count() == null ? 0 : in.mod_count());
    return ApiResult.of(new DraftView(d.definition(), d.modCount()));
  }

  @PostMapping("/api/v1/workflow/action/{id}/validate")
  ApiResult<Problems> validate(
      @PathVariable UUID id, @RequestBody(required = false) ValidateInput in) {
    RecordContext ctx = RecordContext.currentUser();
    return ApiResult.of(
        new Problems(
            service.validate(ctx, id, in == null ? null : in.definition()).stream()
                .map(p -> new ProblemView(p.path(), p.code(), messages.resolve(p.message())))
                .toList()));
  }

  @PostMapping("/api/v1/workflow/action/{id}/publish")
  @ResponseStatus(HttpStatus.CREATED)
  ApiResult<VersionInfo> publish(@PathVariable UUID id, @RequestBody PublishInput in) {
    return ApiResult.of(service.publish(RecordContext.currentUser(), id, in.notes()));
  }

  @GetMapping("/api/v1/workflow/action/{id}/versions")
  ApiResult<Versions> versions(@PathVariable UUID id) {
    return ApiResult.of(new Versions(service.versions(RecordContext.currentUser(), id)));
  }

  /** 지금 게시한 버전으로 이 액션을 부르는 워크플로우 */
  @GetMapping("/api/v1/workflow/action/{id}/usage")
  ApiResult<UsageList> usage(@PathVariable UUID id) {
    return ApiResult.of(new UsageList(service.usedBy(RecordContext.currentUser(), id)));
  }

  /** 스텝 앞(없으면 끝)에서 쓸 수 있는 값 (값 선택기) */
  @PostMapping("/api/v1/workflow/action/{id}/values")
  ApiResult<WorkflowController.ValueList> values(
      @PathVariable UUID id, @RequestBody WorkflowController.ValuesInput in) {
    return ApiResult.of(
        new WorkflowController.ValueList(
            service.values(RecordContext.currentUser(), id, in.definition(), in.step())));
  }

  /** 액션만 시험: 항상 롤백한다 */
  @PostMapping("/api/v1/workflow/action/{id}/simulate")
  ApiResult<WorkflowSimulator.Result> simulate(
      @PathVariable UUID id, @RequestBody(required = false) WorkflowSimulator.ActionRequest in) {
    return ApiResult.of(simulator.simulateAction(RecordContext.currentUser(), id, in));
  }
}
