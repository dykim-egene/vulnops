package com.vulnops.platform.workflow;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.workflow.WorkflowTestService.TestResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * 저장한 시험 실행 (P-13 §10·§14.13)과 실제 실행 시험(§14.14). 시험 레코드는 Table API({@code sys_workflow_test})로 만들고
 * 고친다
 */
@RestController
class WorkflowTestController {

  record RunInput(JsonNode definition) {}

  record RunResults(List<TestResult> results) {}

  record LiveTestInput(UUID sys_id, Map<String, Object> inputs) {}

  record LiveTestStarted(UUID run) {}

  record LiveTestStatus(boolean enabled) {}

  private final WorkflowTestService service;
  private final WorkflowLiveTest live;

  WorkflowTestController(WorkflowTestService service, WorkflowLiveTest live) {
    this.service = service;
    this.live = live;
  }

  /** 실제 실행 시험을 쓸 수 있는지 (속성 {@code vulnops.workflow.live_test_enabled}이 켜 있고 admin) */
  @GetMapping("/api/v1/workflow/live-test")
  ApiResult<LiveTestStatus> liveTestStatus() {
    RecordContext ctx = RecordContext.currentUser();
    return ApiResult.of(
        new LiveTestStatus(ctx.hasRole(WorkflowService.ADMIN) && live.enabled(ctx.tenant())));
  }

  /** 저장한 초안을 실제로 실행한다 (M8.4e-2b). 메일은 시험하는 사람에게만 간다 */
  @PostMapping("/api/v1/workflow/{id}/live-test")
  ApiResult<LiveTestStarted> liveTest(
      @PathVariable UUID id, @RequestBody(required = false) LiveTestInput in) {
    return ApiResult.of(
        new LiveTestStarted(
            live.start(
                RecordContext.currentUser(),
                id,
                in == null ? null : new WorkflowLiveTest.Request(in.sys_id(), in.inputs()))));
  }

  /** 사용 중인 시험을 모두 실행한다 (정의를 보내지 않으면 저장한 초안) */
  @PostMapping("/api/v1/workflow/{id}/tests/run")
  ApiResult<RunResults> run(@PathVariable UUID id, @RequestBody(required = false) RunInput in) {
    return ApiResult.of(
        new RunResults(
            service.run(RecordContext.currentUser(), id, in == null ? null : in.definition())));
  }
}
