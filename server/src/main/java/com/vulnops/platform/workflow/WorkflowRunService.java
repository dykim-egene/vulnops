package com.vulnops.platform.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.job.JobFailedException;
import com.vulnops.platform.job.JobUserResolver;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantJdbc;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 실행 관리 (P-13 §11, M8.4e-1): 실행 상세(스텝 기록·자식 실행·버전 정의)와 조작(재시도·건너뛰기·취소). 조작은 admin만, 이유를 받아 실행 기록에
 * {@code operation} 스텝으로 남긴다 (실행 테이블은 감사하지 않으므로 이것이 조작 기록이다).
 */
@Service
class WorkflowRunService {

  /** 상세에 보여 줄 스텝 기록 수 (반복이 많은 실행) */
  static final int MAX_STEPS = 1000;

  static final int MAX_REASON = 1000;

  enum Operation {
    RETRY,
    SKIP,
    CANCEL;

    String id() {
      return name().toLowerCase(java.util.Locale.ROOT);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record StepView(
      @JsonProperty("sys_id") UUID sysId,
      @JsonProperty("step_id") String stepId,
      @JsonProperty("step_type") String stepType,
      String action,
      String status,
      @JsonProperty("run_user") String runUser,
      JsonNode inputs,
      JsonNode outputs,
      String error,
      @JsonProperty("started_on") OffsetDateTime startedOn,
      @JsonProperty("ended_on") OffsetDateTime endedOn) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record ChildView(
      @JsonProperty("sys_id") UUID sysId,
      String status,
      String error,
      @JsonProperty("started_on") OffsetDateTime startedOn,
      @JsonProperty("ended_on") OffsetDateTime endedOn) {}

  /** 지금 이 사용자가 할 수 있는 조작 */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Operations(
      boolean retry, boolean skip, @JsonProperty("skip_step") String skipStep, boolean cancel) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Detail(
      @JsonProperty("sys_id") UUID sysId,
      UUID workflow,
      @JsonProperty("workflow_name") String workflowName,
      Integer version,
      /** 사용자 정의 액션의 자식 실행이면 액션 이름 */
      String action,
      @JsonProperty("table_name") String tableName,
      UUID document,
      String status,
      String stage,
      String error,
      @JsonProperty("trigger_type") String triggerType,
      @JsonProperty("started_by") String startedBy,
      @JsonProperty("run_as") String runAs,
      /** 실제 실행 시험이면 시험한 사람 (M8.4e-2b). 버전은 없고 정의는 시험한 초안 */
      @JsonProperty("live_test_by") String liveTestBy,
      @JsonProperty("parent_run") UUID parentRun,
      @JsonProperty("started_on") OffsetDateTime startedOn,
      @JsonProperty("ended_on") OffsetDateTime endedOn,
      /** 실행한 버전의 정의 (흐름 그림) */
      JsonNode definition,
      List<StepView> steps,
      /** 스텝 기록이 {@link #MAX_STEPS}보다 많아 앞부분만 */
      boolean truncated,
      List<ChildView> children,
      Operations operations) {}

  private static final Set<String> FAILED = Set.of(WorkflowRuns.ERROR, WorkflowRuns.NEEDS_CHECK);
  private static final Set<String> CANCELLABLE =
      Set.of(
          WorkflowRuns.RUNNING, WorkflowRuns.WAITING, WorkflowRuns.ERROR, WorkflowRuns.NEEDS_CHECK);

  private final RecordService records;
  private final TenantJdbc tenantJdbc;
  private final WorkflowEngine engine;
  private final WorkflowRuns runs;
  private final JobUserResolver users;

  WorkflowRunService(
      RecordService records,
      TenantJdbc tenantJdbc,
      WorkflowEngine engine,
      WorkflowRuns runs,
      JobUserResolver users) {
    this.records = records;
    this.tenantJdbc = tenantJdbc;
    this.engine = engine;
    this.runs = runs;
    this.users = users;
  }

  // ---------------------------------------------------------------- 상세

  Detail detail(RecordContext ctx, UUID id) {
    WorkflowService.requireRole(ctx, WorkflowService.WORKFLOW_ADMIN);
    RecordData run =
        records
            .get(ctx, WorkflowService.RUN, id, DisplayMode.FALSE)
            .orElseThrow(RecordErrors::recordNotFound);
    RecordContext system = WorkflowService.system(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          UUID workflow = (UUID) run.get("workflow");
          String workflowName =
              records
                  .get(system, WorkflowService.WORKFLOW, workflow, DisplayMode.FALSE)
                  .map(r -> (String) r.get("name"))
                  .orElse(null);
          Integer version = null;
          String action = null;
          JsonNode definition = null;
          if (run.get("action_version") instanceof UUID av) {
            RecordData v =
                records
                    .get(system, WorkflowService.ACTION_VERSION, av, DisplayMode.FALSE)
                    .orElse(null);
            if (v != null) {
              version = ((Number) v.get("version")).intValue();
              definition = WorkflowService.parse((String) v.get("definition"));
              action =
                  records
                      .get(
                          system, WorkflowService.ACTION, (UUID) v.get("action"), DisplayMode.FALSE)
                      .map(r -> (String) r.get("name"))
                      .orElse(null);
            }
          } else if (run.get("definition") instanceof String tested) {
            definition = WorkflowService.parse(tested);
          } else if (run.get("version") instanceof UUID ver) {
            RecordData v =
                records.get(system, WorkflowService.VERSION, ver, DisplayMode.FALSE).orElse(null);
            if (v != null) {
              version = ((Number) v.get("version")).intValue();
              definition = WorkflowService.parse((String) v.get("definition"));
            }
          }
          List<RecordData> stepRows =
              records
                  .query(
                      ctx,
                      WorkflowService.STEP_RUN,
                      EncodedQuery.parse("run=" + id + "^ORDERBYstarted_on^ORDERBYsys_id"),
                      MAX_STEPS + 1,
                      0,
                      DisplayMode.FALSE)
                  .rows();
          List<StepView> steps =
              stepRows.stream()
                  .limit(MAX_STEPS)
                  .map(s ->
                      new StepView(
                          s.sysId(),
                          (String) s.get("step_id"),
                          (String) s.get("step_type"),
                          (String) s.get("action"),
                          (String) s.get("status"),
                          (String) s.get("run_user"),
                          WorkflowService.parse((String) s.get("inputs")),
                          WorkflowService.parse((String) s.get("outputs")),
                          (String) s.get("error"),
                          (OffsetDateTime) s.get("started_on"),
                          (OffsetDateTime) s.get("ended_on")))
                  .toList();
          List<ChildView> children =
              records
                  .query(
                      ctx,
                      WorkflowService.RUN,
                      EncodedQuery.parse("parent_run=" + id + "^ORDERBYstarted_on"),
                      RecordService.MAX_LIMIT,
                      0,
                      DisplayMode.FALSE)
                  .rows()
                  .stream()
                  .map(c ->
                      new ChildView(
                          c.sysId(),
                          (String) c.get("status"),
                          (String) c.get("error"),
                          (OffsetDateTime) c.get("started_on"),
                          (OffsetDateTime) c.get("ended_on")))
                  .toList();
          return new Detail(
              id,
              workflow,
              workflowName,
              version,
              action,
              (String) run.get("table_name"),
              (UUID) run.get("document"),
              (String) run.get("status"),
              (String) run.get("stage"),
              (String) run.get("error"),
              (String) run.get("trigger_type"),
              WorkflowTasks.name(jdbc, "sys_user", "user_name", (UUID) run.get("started_by")),
              WorkflowTasks.name(jdbc, "sys_user", "user_name", (UUID) run.get("run_as")),
              WorkflowTasks.name(jdbc, "sys_user", "user_name", (UUID) run.get("live_test_by")),
              (UUID) run.get("parent_run"),
              (OffsetDateTime) run.get("started_on"),
              (OffsetDateTime) run.get("ended_on"),
              definition,
              steps,
              stepRows.size() > MAX_STEPS,
              children,
              operations(ctx, system, run));
        });
  }

  private Operations operations(RecordContext ctx, RecordContext system, RecordData run) {
    String status = (String) run.get("status");
    if (!ctx.hasRole(WorkflowService.ADMIN) || run.get("parent_run") != null) {
      return new Operations(false, false, null, false);
    }
    boolean failed = FAILED.contains(status);
    String skip = failed ? skippableOrNull(system, run) : null;
    return new Operations(failed, skip != null, skip, CANCELLABLE.contains(status));
  }

  private String skippableOrNull(RecordContext system, RecordData run) {
    try {
      return engine.skippable(system, run);
    } catch (RuntimeException e) {
      return null; // 버전을 읽을 수 없는 실행
    }
  }

  // ---------------------------------------------------------------- 조작

  /** 재시도·건너뛰기·취소. 실행을 잠그고 상태를 다시 확인한 뒤 같은 트랜잭션에서 처리한다 */
  void operate(RecordContext ctx, UUID id, Operation op, String reason) {
    WorkflowService.requireRole(ctx, WorkflowService.ADMIN);
    String why = reason == null ? "" : reason.strip();
    if (why.isEmpty() || why.length() > MAX_REASON) {
      throw RecordErrors.validation(
          List.of(
              new FieldError("reason", Msg.of("server.workflow.run.reasonRequired", MAX_REASON))));
    }
    records
        .get(ctx, WorkflowService.RUN, id, DisplayMode.FALSE)
        .orElseThrow(RecordErrors::recordNotFound);
    RecordContext system = WorkflowService.system(ctx);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordData run = engine.lock(system, id);
          if (run == null) {
            throw RecordErrors.recordNotFound();
          }
          if (run.get("parent_run") != null) {
            // 갈래·subflow·액션의 실행은 부모 실행에서 조작한다
            throw conflict("WORKFLOW_RUN_CHILD", Msg.of("server.workflow.run.child"));
          }
          String status = (String) run.get("status");
          boolean allowed =
              op == Operation.CANCEL ? CANCELLABLE.contains(status) : FAILED.contains(status);
          if (!allowed) {
            throw conflict(
                "WORKFLOW_RUN_STATE", Msg.of("server.workflow.run.state", status, op.id()));
          }
          String stepId = failedStep(system, id);
          if (op == Operation.SKIP) {
            stepId = engine.skippable(system, run);
            if (stepId == null) {
              throw conflict("WORKFLOW_RUN_CANNOT_SKIP", Msg.of("server.workflow.run.cannotSkip"));
            }
          }
          if (op != Operation.CANCEL) {
            // 비활성 사용자로는 다시 진행하지 않는다 (P-13 §17)
            try {
              users.byId(ctx.tenant(), (UUID) run.get("run_as"));
            } catch (JobFailedException | IllegalArgumentException e) {
              throw conflict(
                  "WORKFLOW_RUN_USER_INACTIVE", Msg.of("server.workflow.run.userInactive"));
            }
          }
          record(system, id, stepId, op, ctx.actor(), why);
          switch (op) {
            case RETRY -> engine.reopen(system, run, false);
            case SKIP -> engine.reopen(system, run, true);
            case CANCEL -> runs.cancel(system, run, true);
          }
          return null;
        });
  }

  /** 마지막으로 실패한 스텝 (없으면 "-") */
  private String failedStep(RecordContext system, UUID run) {
    return records
        .query(
            system,
            WorkflowService.STEP_RUN,
            EncodedQuery.parse("run=" + run + "^status=error^ORDERBYDESCstarted_on"),
            1,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .findFirst()
        .map(r -> (String) r.get("step_id"))
        .orElse("-");
  }

  private void record(
      RecordContext system, UUID run, String stepId, Operation op, String actor, String reason) {
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    ObjectNode inputs = WorkflowValues.JSON.createObjectNode();
    inputs.put("reason", reason);
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("run", run);
    v.put("step_id", stepId);
    v.put("step_type", "operation");
    v.put("action", op.id());
    v.put("status", "completed");
    v.put("run_user", actor);
    v.put("inputs", WorkflowValues.JSON.writeValueAsString(inputs));
    v.put("started_on", now);
    v.put("ended_on", now);
    records.insert(system, WorkflowService.STEP_RUN, v);
  }

  private static ApiException conflict(String code, Msg message) {
    return new ApiException(HttpStatus.CONFLICT, code, message);
  }
}
