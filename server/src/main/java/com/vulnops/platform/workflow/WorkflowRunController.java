package com.vulnops.platform.workflow;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.workflow.WorkflowRunService.Detail;
import com.vulnops.platform.workflow.WorkflowRunService.Operation;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 실행 관리 API (P-13 §11·§14.12): 상세, 재시도·건너뛰기·취소. 조작 후 새 상세를 돌려준다 */
@RestController
class WorkflowRunController {

  record OperationInput(String reason) {}

  private final WorkflowRunService service;

  WorkflowRunController(WorkflowRunService service) {
    this.service = service;
  }

  @GetMapping("/api/v1/workflow/run/{id}")
  ApiResult<Detail> detail(@PathVariable UUID id) {
    return ApiResult.of(service.detail(RecordContext.currentUser(), id));
  }

  @PostMapping("/api/v1/workflow/run/{id}/retry")
  ApiResult<Detail> retry(@PathVariable UUID id, @RequestBody(required = false) OperationInput in) {
    return operate(id, Operation.RETRY, in);
  }

  @PostMapping("/api/v1/workflow/run/{id}/skip")
  ApiResult<Detail> skip(@PathVariable UUID id, @RequestBody(required = false) OperationInput in) {
    return operate(id, Operation.SKIP, in);
  }

  @PostMapping("/api/v1/workflow/run/{id}/cancel")
  ApiResult<Detail> cancel(
      @PathVariable UUID id, @RequestBody(required = false) OperationInput in) {
    return operate(id, Operation.CANCEL, in);
  }

  private ApiResult<Detail> operate(UUID id, Operation op, OperationInput in) {
    RecordContext ctx = RecordContext.currentUser();
    service.operate(ctx, id, op, in == null ? null : in.reason());
    return ApiResult.of(service.detail(ctx, id));
  }
}
