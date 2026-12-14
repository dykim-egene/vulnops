package com.vulnops.platform.workflow;

import com.vulnops.common.ApiResult;
import com.vulnops.common.MessageResolver;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import com.vulnops.platform.workflow.WorkflowService.Draft;
import com.vulnops.platform.workflow.WorkflowService.RecordStatus;
import com.vulnops.platform.workflow.WorkflowService.VersionInfo;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** 워크플로우 API (P-13 §14.1). 버전·초안·실행 테이블은 Table API로 쓸 수 없고 이 API만 엔진을 부른다. */
@RestController
class WorkflowController {

  record DraftBody(JsonNode definition, Integer mod_count) {}

  record DraftView(JsonNode definition, int mod_count) {}

  record ValidateInput(JsonNode definition) {}

  record ProblemView(String path, String code, String message) {}

  record Problems(List<ProblemView> errors) {}

  record PublishInput(String notes, Integer from_version) {}

  record Versions(List<VersionInfo> versions) {}

  record StartInput(String table, UUID sys_id, Map<String, Object> inputs) {}

  record Started(UUID run) {}

  record WorkflowList(List<WorkflowService.Summary> workflows) {}

  record CopyInput(String name) {}

  record Copied(UUID sys_id) {}

  record ValuesInput(JsonNode definition, String step) {}

  record ValueList(List<WorkflowCompiler.Value> values) {}

  record StagesInput(String table, List<UUID> ids) {}

  record StageLabels(Map<UUID, String> stages) {}

  record History(List<WorkflowProgress.RunHistory> runs) {}

  private final WorkflowService service;
  private final WorkflowSimulator simulator;
  private final MessageResolver messages;
  private final WorkflowTasks tasks;
  private final WorkflowProgress progress;

  WorkflowController(
      WorkflowService service,
      WorkflowSimulator simulator,
      MessageResolver messages,
      WorkflowTasks tasks,
      WorkflowProgress progress) {
    this.tasks = tasks;
    this.progress = progress;
    this.service = service;
    this.simulator = simulator;
    this.messages = messages;
  }

  @GetMapping("/api/v1/workflow")
  ApiResult<WorkflowList> list() {
    return ApiResult.of(new WorkflowList(service.list(RecordContext.currentUser())));
  }

  @PostMapping("/api/v1/workflow/{id}/copy")
  @ResponseStatus(HttpStatus.CREATED)
  ApiResult<Copied> copy(@PathVariable UUID id, @RequestBody CopyInput in) {
    return ApiResult.of(new Copied(service.copy(RecordContext.currentUser(), id, in.name())));
  }

  /** 스텝 앞에서 쓸 수 있는 값 (값 선택기) */
  @PostMapping("/api/v1/workflow/{id}/values")
  ApiResult<ValueList> values(@PathVariable UUID id, @RequestBody ValuesInput in) {
    return ApiResult.of(
        new ValueList(service.values(RecordContext.currentUser(), id, in.definition(), in.step())));
  }

  /** 모의 실행: 항상 롤백한다 */
  @PostMapping("/api/v1/workflow/{id}/simulate")
  ApiResult<WorkflowSimulator.Result> simulate(
      @PathVariable UUID id, @RequestBody(required = false) WorkflowSimulator.Request in) {
    return ApiResult.of(
        simulator.simulate(
            RecordContext.currentUser(),
            id,
            in == null
                ? new WorkflowSimulator.Request(null, null, null, null, null, null, null, null)
                : in));
  }

  @GetMapping("/api/v1/workflow/{id}/draft")
  ApiResult<DraftView> draft(@PathVariable UUID id) {
    Draft d = service.draft(RecordContext.currentUser(), id);
    return ApiResult.of(new DraftView(d.definition(), d.modCount()));
  }

  @PutMapping("/api/v1/workflow/{id}/draft")
  ApiResult<DraftView> saveDraft(@PathVariable UUID id, @RequestBody DraftBody in) {
    Draft d =
        service.saveDraft(
            RecordContext.currentUser(),
            id,
            in.definition(),
            in.mod_count() == null ? 0 : in.mod_count());
    return ApiResult.of(new DraftView(d.definition(), d.modCount()));
  }

  @PostMapping("/api/v1/workflow/{id}/validate")
  ApiResult<Problems> validate(
      @PathVariable UUID id, @RequestBody(required = false) ValidateInput in) {
    RecordContext ctx = RecordContext.currentUser();
    return ApiResult.of(
        new Problems(
            service.validate(ctx, id, in == null ? null : in.definition()).stream()
                .map(p -> new ProblemView(p.path(), p.code(), messages.resolve(p.message())))
                .toList()));
  }

  @PostMapping("/api/v1/workflow/{id}/publish")
  @ResponseStatus(HttpStatus.CREATED)
  ApiResult<VersionInfo> publish(@PathVariable UUID id, @RequestBody PublishInput in) {
    return ApiResult.of(
        service.publish(RecordContext.currentUser(), id, in.notes(), in.from_version()));
  }

  @GetMapping("/api/v1/workflow/{id}/versions")
  ApiResult<Versions> versions(@PathVariable UUID id) {
    return ApiResult.of(new Versions(service.versions(RecordContext.currentUser(), id)));
  }

  @GetMapping("/api/v1/workflow/{id}/versions/{version}")
  ApiResult<VersionInfo> version(@PathVariable UUID id, @PathVariable int version) {
    return ApiResult.of(service.version(RecordContext.currentUser(), id, version));
  }

  /** 수동·API 시작 */
  @PostMapping("/api/v1/workflow/{id}/start")
  @ResponseStatus(HttpStatus.CREATED)
  ApiResult<Started> start(@PathVariable UUID id, @RequestBody(required = false) StartInput in) {
    RecordContext ctx = RecordContext.currentUser();
    boolean integration =
        AuthenticatedUser.current().map(AuthenticatedUser::integration).orElse(false);
    StartInput body = in == null ? new StartInput(null, null, null) : in;
    WorkflowCache.Published wf = service.startable(ctx, id);
    return ApiResult.of(
        new Started(
            service.start(ctx, wf, body.table(), body.sys_id(), body.inputs(), integration)));
  }

  @GetMapping("/api/v1/workflow/record/{table}/{sysId}")
  ApiResult<RecordStatus> record(@PathVariable String table, @PathVariable UUID sysId) {
    RecordContext ctx = RecordContext.currentUser();
    WorkflowService.RecordStatus status = service.recordStatus(ctx, table, sysId);
    return ApiResult.of(
        new WorkflowService.RecordStatus(
            status.runs(),
            status.manual(),
            tasks.forRecord(ctx, sysId),
            progress.progress(ctx, sysId)));
  }

  /** 진행 기록 탭: 실행마다 들어간 단계와 끝낸 작업 (스텝 입력·출력은 없다) */
  @GetMapping("/api/v1/workflow/record/{table}/{sysId}/history")
  ApiResult<History> history(@PathVariable String table, @PathVariable UUID sysId) {
    RecordContext ctx = RecordContext.currentUser();
    service.readable(ctx, table, sysId);
    return ApiResult.of(new History(progress.history(ctx, sysId)));
  }

  /** 목록의 현재 단계 컬럼: 읽을 수 있는 레코드만 답한다 */
  @PostMapping("/api/v1/workflow/stages")
  ApiResult<StageLabels> stages(@RequestBody StagesInput in) {
    return ApiResult.of(
        new StageLabels(
            progress.stageLabels(
                RecordContext.currentUser(), in.table(), in.ids() == null ? List.of() : in.ids())));
  }

  // ---------------------------------------------------------------- 작업 (M8.4c)

  /** 내 작업: {@code mine} / {@code group} / {@code done} */
  @GetMapping("/api/v1/workflow/task")
  ApiResult<WorkflowTasks.TaskList> tasks(@RequestParam(required = false) String filter) {
    return ApiResult.of(tasks.list(RecordContext.currentUser(), filter));
  }

  @PostMapping("/api/v1/workflow/task/{id}/claim")
  ApiResult<Map<String, Object>> claim(@PathVariable UUID id) {
    tasks.claim(RecordContext.currentUser(), id);
    return ApiResult.of(Map.of());
  }

  @PostMapping("/api/v1/workflow/task/{id}/assign")
  ApiResult<Map<String, Object>> assign(
      @PathVariable UUID id, @RequestBody WorkflowTasks.AssignInput in) {
    tasks.assign(RecordContext.currentUser(), id, in);
    return ApiResult.of(Map.of());
  }

  @PostMapping("/api/v1/workflow/task/{id}/complete")
  ApiResult<Map<String, Object>> complete(
      @PathVariable UUID id, @RequestBody WorkflowTasks.CompleteInput in) {
    tasks.complete(RecordContext.currentUser(), id, in);
    return ApiResult.of(Map.of());
  }
}
