package com.vulnops.platform.workflow;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.workflow.WorkflowTestService.TestResult;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 저장한 시험 실행 (P-13 §10·§14.13). 시험 레코드는 Table API({@code sys_workflow_test})로 만들고 고친다 */
@RestController
class WorkflowTestController {

  record RunInput(JsonNode definition) {}

  record RunResults(List<TestResult> results) {}

  private final WorkflowTestService service;

  WorkflowTestController(WorkflowTestService service) {
    this.service = service;
  }

  /** 사용 중인 시험을 모두 실행한다 (정의를 보내지 않으면 저장한 초안) */
  @PostMapping("/api/v1/workflow/{id}/tests/run")
  ApiResult<RunResults> run(@PathVariable UUID id, @RequestBody(required = false) RunInput in) {
    return ApiResult.of(
        new RunResults(
            service.run(RecordContext.currentUser(), id, in == null ? null : in.definition())));
  }
}
