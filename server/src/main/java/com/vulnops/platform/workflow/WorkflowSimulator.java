package com.vulnops.platform.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.DryRun;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.AccessEvaluator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.workflow.Program.Action;
import com.vulnops.platform.workflow.Program.Trigger;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.platform.workflow.WorkflowSimulationChanges.Captured;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 모의 실행 (P-13 §10·§14.2). 초안 정의를 실제 엔진으로 끝까지 진행하고 결과를 모은 뒤 항상 롤백한다. 외부 호출·메일·작업은 {@link DryRun}이
 * 막고, 다른 워크플로우는 시작하지 않는다. 모든 스텝은 시험하는 사람의 권한으로 실행하고 결과의 레코드 변경도 그 사람이 읽을 수 있는 것만 보여 준다.
 */
@Component
class WorkflowSimulator {

  /** 모의 실행 시간 상한 (P-13 §10) */
  static final Duration LIMIT = Duration.ofSeconds(30);

  /** 메일 발송 작업은 메일로 이미 보여 준다 */
  private static final String EMAIL_JOB = "email_send";

  record Request(
      JsonNode definition,
      @JsonProperty("sys_id") UUID sysId,
      Map<String, Object> values,
      Map<String, Object> inputs,
      Map<String, String> outcomes,
      Map<String, String> approvals,
      Map<String, String> waits,
      Map<String, String> event) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Change(
      String table,
      @JsonProperty("sys_id") UUID sysId,
      String operation,
      Map<String, Object> fields) {}

  /**
   * @param started 트리거 조건에 맞아 시작했는지
   * @param runAs 실제 실행에서 쓸 실행 사용자 (워크플로우의 run_as, 없으면 시작한 사람이면 null)
   * @param systemSteps 실제로는 system 권한으로 실행할 스텝 id
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Result(
      boolean started,
      String status,
      String error,
      @JsonProperty("timed_out") boolean timedOut,
      @JsonProperty("run_as") String runAs,
      @JsonProperty("system_steps") List<String> systemSteps,
      List<JsonNode> steps,
      List<Change> changes,
      List<DryRun.Effect> effects,
      JsonNode outputs) {

    Result(
        boolean started,
        String status,
        String error,
        boolean timedOut,
        String runAs,
        List<String> systemSteps,
        List<JsonNode> steps,
        List<Change> changes,
        List<DryRun.Effect> effects) {
      this(started, status, error, timedOut, runAs, systemSteps, steps, changes, effects, null);
    }
  }

  /** 사용자 정의 액션 시험 (M8.4d-4a): 정의가 없으면 초안, 입력은 이름 → 값 */
  record ActionRequest(JsonNode definition, Map<String, Object> inputs) {}

  private final WorkflowService service;
  private final WorkflowRuns runs;
  private final WorkflowEngine engine;
  private final RecordService records;
  private final ScriptConditions conditions;
  private final TenantJdbc tenantJdbc;
  private final AccessEvaluator access;
  private final org.springframework.beans.factory.ObjectProvider<WorkflowActionService> actions;

  WorkflowSimulator(
      WorkflowService service,
      WorkflowRuns runs,
      WorkflowEngine engine,
      RecordService records,
      ScriptConditions conditions,
      TenantJdbc tenantJdbc,
      AccessEvaluator access,
      org.springframework.beans.factory.ObjectProvider<WorkflowActionService> actions) {
    this.actions = actions;
    this.access = access;
    this.service = service;
    this.runs = runs;
    this.engine = engine;
    this.records = records;
    this.conditions = conditions;
    this.tenantJdbc = tenantJdbc;
  }

  Result simulate(RecordContext ctx, UUID workflow, Request req) {
    RecordData wf = service.workflowFor(ctx, workflow);
    if (ctx.system() || ctx.userSysId() == null) {
      throw RecordErrors.forbidden();
    }
    JsonNode definition =
        req.definition() != null ? req.definition() : service.draft(ctx, workflow).definition();
    WorkflowCompiler.Result compiled = service.compile(ctx, definition);
    if (!compiled.ok()) {
      throw WorkflowService.invalid(compiled.problems());
    }
    Program program = compiled.program();
    List<String> systemSteps =
        program.code().stream()
            .filter(i -> i instanceof Action a && a.runAsSystem())
            .map(i -> ((Action) i).id())
            .toList();
    String runAs = runAsName(ctx, (UUID) wf.get("run_as"));
    return dryRun(ctx, runAs, systemSteps, () -> execute(ctx, wf, definition, program, req));
  }

  /** 사용자 정의 액션만 시험한다: 시험하는 사람의 권한으로 입력을 넣어 끝까지 실행하고 출력을 돌려준 뒤 롤백한다 (M8.4d-4a) */
  Result simulateAction(RecordContext ctx, UUID action, ActionRequest req) {
    WorkflowActionService service = actions.getObject();
    RecordData a = service.actionFor(ctx, action);
    if (ctx.system() || ctx.userSysId() == null) {
      throw RecordErrors.forbidden();
    }
    JsonNode definition =
        req != null && req.definition() != null
            ? req.definition()
            : service.draft(ctx, action).definition();
    WorkflowCompiler.Result compiled = service.compile(ctx, definition);
    if (!compiled.ok()) {
      throw WorkflowService.invalid(compiled.problems());
    }
    Program program = compiled.program();
    List<String> systemSteps =
        program.code().stream()
            .filter(i -> i instanceof Action x && x.runAsSystem())
            .map(i -> ((Action) i).id())
            .toList();
    Map<String, Object> inputs =
        new LinkedHashMap<>(req == null || req.inputs() == null ? Map.of() : req.inputs());
    for (JsonNode i : definition.path("inputs")) {
      JsonNode d = i.path("default");
      String name = i.path("name").asString(null);
      if (name != null && !d.isMissingNode() && !d.isNull()) {
        inputs.putIfAbsent(name, WorkflowActions.plain(d));
      }
    }
    return dryRun(ctx, null, systemSteps, () -> executeAction(ctx, a, definition, program, inputs));
  }

  /** 시험 실행: 롤백하는 트랜잭션에서 외부 효과를 막고 바뀐 레코드를 모은다 */
  private Result dryRun(
      RecordContext ctx,
      String runAs,
      List<String> systemSteps,
      java.util.function.Supplier<Result> execute) {
    List<DryRun.Effect> effects = new ArrayList<>();
    Result partial =
        tenantJdbc.inRolledBackTransaction(
            ctx.tenant(),
            jdbc -> {
              jdbc.sql("SET LOCAL statement_timeout = " + LIMIT.toMillis()).update();
              List<Captured> captured = new ArrayList<>();
              Result r =
                  DryRun.run(
                      effects, () -> WorkflowSimulationChanges.capture(captured, execute::get));
              return new Result(
                  r.started(),
                  r.status(),
                  r.error(),
                  r.timedOut(),
                  null,
                  null,
                  r.steps(),
                  changes(ctx, captured),
                  null,
                  r.outputs());
            });
    List<DryRun.Effect> shown =
        effects.stream()
            .filter(e -> !("job".equals(e.kind()) && EMAIL_JOB.equals(e.target())))
            .toList();
    return new Result(
        partial.started(),
        partial.status(),
        partial.error(),
        partial.timedOut(),
        runAs,
        systemSteps,
        partial.steps(),
        partial.changes(),
        shown,
        partial.outputs());
  }

  private Result executeAction(
      RecordContext ctx,
      RecordData action,
      JsonNode definition,
      Program program,
      Map<String, Object> inputs) {
    RecordContext system = WorkflowService.system(ctx);
    ObjectNode variables = WorkflowService.variables(program.variables(), inputs);
    // 실행 기록은 워크플로우·버전을 참조한다: 롤백할 임시 워크플로우와 버전을 만든다
    Map<String, Object> wf = new HashMap<>();
    wf.put("name", "action_test_" + UUID.randomUUID().toString().replace("-", ""));
    wf.put("active", false);
    wf.put("sys_scope", action.get("sys_scope"));
    UUID workflow = records.insert(system, WorkflowService.WORKFLOW, wf).sysId();
    Map<String, Object> version = new HashMap<>();
    version.put("workflow", workflow);
    version.put("version", 1);
    version.put("definition", WorkflowValues.JSON.writeValueAsString(definition));
    version.put("notes", "Test run");
    version.put("published_by", ctx.actor());
    version.put("published_on", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC));
    version.put("sys_scope", action.get("sys_scope"));
    UUID versionId = records.insert(system, WorkflowService.VERSION, version).sysId();
    Published published =
        new Published(workflow, (String) action.get("name"), 0, null, versionId, program);
    UUID run =
        runs.insertSimulated(
            system,
            new WorkflowRuns.Start(
                published,
                Program.ACTION,
                null,
                null,
                null,
                variables,
                ctx.userSysId(),
                ctx.actor()),
            ctx.userSysId());
    WorkflowEngine.Simulation sim = new WorkflowEngine.Simulation(program, LIMIT, null, null, null);
    sim.version = versionId;
    engine.simulate(system, run, sim);
    RecordData done =
        records.get(system, WorkflowService.RUN, run, DisplayMode.FALSE).orElseThrow();
    JsonNode context = WorkflowService.parse((String) done.get("context"));
    return new Result(
        true,
        (String) done.get("status"),
        (String) done.get("error"),
        sim.timedOut,
        null,
        null,
        List.copyOf(sim.steps),
        null,
        null,
        context.path("outputs").isObject() ? context.path("outputs") : null);
  }

  private Result execute(
      RecordContext ctx, RecordData wf, JsonNode definition, Program program, Request req) {
    Trigger trigger = program.trigger();
    RecordContext system = WorkflowService.system(ctx);
    TableMeta table = null;
    RecordData record = null;
    RecordData previous = null;
    Map<String, Object> values = req.values() == null ? Map.of() : req.values();
    if (trigger.table() != null) {
      table = records.table(ctx, trigger.table());
      if (req.sysId() != null) {
        // 시험하는 사람이 읽을 수 있는 레코드여야 한다
        RecordData before =
            records
                .get(ctx, table.name(), req.sysId(), DisplayMode.FALSE)
                .orElseThrow(RecordErrors::recordNotFound);
        table = records.table(ctx, before.table());
        if (!values.isEmpty()) {
          previous = before;
          records.update(ctx, table.name(), req.sysId(), values, null, false);
        }
        // 시험하는 사람이 읽을 수 있는 필드만 실행 기록(trigger.record)에 담는다
        record = records.get(ctx, table.name(), req.sysId(), DisplayMode.FALSE).orElseThrow();
      } else {
        if (!trigger.onRecord() || !trigger.type().contains("created")) {
          throw RecordErrors.badRequest(
              "WORKFLOW_RECORD_REQUIRED", Msg.of("server.workflow.recordRequired"));
        }
        RecordData created = records.insert(ctx, table.name(), values);
        record = records.get(ctx, table.name(), created.sysId(), DisplayMode.FALSE).orElseThrow();
      }
      if (!WorkflowService.appliesTo(trigger, table)
          || !conditions.matches(
              ctx, table, trigger.condition(), record, "Workflow test " + wf.get("name"))) {
        return new Result(false, null, null, false, null, null, List.of(), null, null);
      }
    } else if (req.sysId() != null) {
      throw RecordErrors.badRequest(
          "WORKFLOW_NO_RECORD", Msg.of("server.workflow.noRecordExpected"));
    }
    ObjectNode variables =
        WorkflowService.variables(
            program.variables(), req.inputs() == null ? Map.of() : req.inputs());
    // 실행 기록의 버전은 참조라서 롤백할 임시 버전(0)을 만든다
    Map<String, Object> version = new HashMap<>();
    version.put("workflow", wf.sysId());
    // 동시에 도는 다른 모의 실행과 (workflow, version) 고유 제약으로 서로 기다리지 않게 겹치지 않는 음수
    version.put(
        "version",
        -1 - java.util.concurrent.ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE - 1));
    version.put("definition", WorkflowValues.JSON.writeValueAsString(definition));
    version.put("notes", "Test run");
    version.put("published_by", ctx.actor());
    version.put("published_on", java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC));
    version.put("sys_scope", wf.get("sys_scope"));
    UUID versionId = records.insert(system, WorkflowService.VERSION, version).sysId();
    Published published =
        new Published(wf.sysId(), (String) wf.get("name"), 0, null, versionId, program);
    UUID run =
        runs.insertSimulated(
            system,
            new WorkflowRuns.Start(
                published,
                trigger.type(),
                table,
                record,
                previous,
                variables,
                ctx.userSysId(),
                ctx.actor(),
                eventValues(trigger, req.event())),
            ctx.userSysId());
    WorkflowEngine.Simulation sim =
        new WorkflowEngine.Simulation(program, LIMIT, req.outcomes(), req.approvals(), req.waits());
    engine.simulate(system, run, sim);
    RecordData done =
        records.get(system, WorkflowService.RUN, run, DisplayMode.FALSE).orElseThrow();
    return new Result(
        true,
        (String) done.get("status"),
        (String) done.get("error"),
        sim.timedOut,
        null,
        null,
        List.copyOf(sim.steps),
        null,
        null);
  }

  /** 시험하는 사람이 읽을 수 있는 레코드의 바뀐 필드만 (값은 모의 실행이 끝난 시점) */
  private List<Change> changes(RecordContext ctx, List<Captured> captured) {
    Map<String, Change> out = new LinkedHashMap<>();
    Map<String, Set<String>> changed = new LinkedHashMap<>();
    Map<String, String> operations = new LinkedHashMap<>();
    Map<String, TableMeta> tables = new LinkedHashMap<>();
    Map<String, RecordData> deleted = new LinkedHashMap<>();
    for (Captured c : captured) {
      RecordData r = c.current() != null ? c.current() : c.previous();
      if (r == null || r.sysId() == null) {
        continue;
      }
      String key = c.table().name() + ":" + r.sysId();
      tables.putIfAbsent(key, c.table());
      String op =
          switch (c.operation()) {
            case CREATE -> "insert";
            case DELETE -> "delete";
            default -> "update";
          };
      // 만들고 바꾼 레코드는 insert, 지웠으면 delete, 만들고 지웠으면 보여 주지 않는다
      operations.merge(
          key,
          op,
          (a, b) ->
              "delete".equals(b)
                  ? ("insert".equals(a) ? "transient" : b)
                  : "insert".equals(a) ? a : b);
      if (c.operation() == Operation.DELETE) {
        deleted.put(key, c.previous());
      }
      Set<String> fields = changed.computeIfAbsent(key, k -> new HashSet<>());
      if (c.current() != null) {
        for (FieldMeta f : c.table().allFields()) {
          String e = f.element();
          if (e.startsWith("sys_") || !f.type().hasColumn() || f.type().isSecret()) {
            continue;
          }
          Object before = c.previous() == null ? null : c.previous().get(e);
          Object after = c.current().get(e);
          if (!Objects.equals(before, after)) {
            fields.add(e);
          }
        }
      }
    }
    for (Map.Entry<String, TableMeta> e : tables.entrySet()) {
      String key = e.getKey();
      TableMeta t = e.getValue();
      UUID id = UUID.fromString(key.substring(key.indexOf(':') + 1));
      String op = operations.get(key);
      if ("transient".equals(op)) {
        continue;
      }
      if ("delete".equals(op)) {
        // 지운 레코드는 지우기 전 값으로 읽기 권한을 본다
        RecordData before = deleted.get(key);
        if (before != null && access.checkRecord(ctx, t, Operation.READ, before)) {
          out.put(key, new Change(t.name(), id, op, null));
        }
        continue;
      }
      RecordData visible;
      try {
        visible = records.get(ctx, t.name(), id, DisplayMode.FALSE).orElse(null);
      } catch (ApiException denied) {
        visible = null;
      }
      if (visible == null) {
        continue; // 시험하는 사람이 읽을 수 없는 레코드는 보여 주지 않는다
      }
      Map<String, Object> fields = new LinkedHashMap<>();
      for (String f : changed.get(key).stream().sorted().toList()) {
        if (visible.has(f)) {
          fields.put(f, visible.get(f));
        }
      }
      out.put(key, new Change(t.name(), id, op, fields));
    }
    return List.copyOf(out.values());
  }

  private String runAsName(RecordContext ctx, UUID runAs) {
    if (runAs == null) {
      return null;
    }
    return records
        .get(WorkflowService.system(ctx), "sys_user", runAs, DisplayMode.FALSE)
        .map(u -> (String) u.get("user_name"))
        .orElse(runAs.toString());
  }

  /** 이벤트·SLA 트리거의 시험 값 ({@code trigger.event}, {@code trigger.sla}) */
  private static tools.jackson.databind.node.ObjectNode eventValues(
      Program.Trigger trigger, Map<String, String> event) {
    if (!Program.EVENT.equals(trigger.type())) {
      return WorkflowSla.sample(trigger);
    }
    Map<String, String> in = event == null ? Map.of() : event;
    tools.jackson.databind.node.ObjectNode out = WorkflowValues.JSON.createObjectNode();
    out.put("name", trigger.event());
    out.put("parm1", in.get("parm1"));
    out.put("parm2", in.get("parm2"));
    return out;
  }
}
