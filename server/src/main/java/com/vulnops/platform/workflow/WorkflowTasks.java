package com.vulnops.platform.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.notification.NotificationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.workflow.Program.Instruction;
import com.vulnops.platform.workflow.Program.Outcome;
import com.vulnops.platform.workflow.Program.UserTask;
import com.vulnops.platform.workflow.WorkflowAssignment.Assigned;
import com.vulnops.tenant.TenantJdbc;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 사람이 하는 작업 (P-13 §6.1·§14.3): 목록, 가져가기, 담당자 변경, 완료, 레코드 조건으로 완료. 완료는 결과 값 저장·작업 상태·다음 스텝 작업 등록을 한
 * 트랜잭션에서 하므로, 저장이 BR 검증에 실패하면 작업도 완료되지 않는다.
 */
@Component
class WorkflowTasks {

  static final String OPEN = "open";
  static final String COMPLETED = "completed";
  static final String CANCELLED = "cancelled";

  /** 레코드 조건으로 완료한 작업의 결과 */
  static final String CONDITION = "condition";

  /** 기한이 지나 다른 단계로 옮긴 작업의 결과 (M8.4d-3b) */
  static final String OVERDUE = "overdue";

  /** 목록 최대 건수 */
  static final int LIMIT = 200;

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record OutcomeView(
      String id,
      String label,
      @JsonProperty("comment_required") boolean commentRequired,
      @JsonProperty("mandatory_fields") List<String> mandatoryFields,
      @JsonProperty("choose_next") boolean chooseNext,
      List<String> groups) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record TaskView(
      @JsonProperty("sys_id") UUID sysId,
      String label,
      String state,
      @JsonProperty("step_id") String stepId,
      UUID workflow,
      @JsonProperty("workflow_name") String workflowName,
      @JsonProperty("table_name") String tableName,
      UUID document,
      String display,
      @JsonProperty("assigned_to") UUID assignedTo,
      @JsonProperty("assigned_to_name") String assignedToName,
      @JsonProperty("assignment_group") UUID assignmentGroup,
      @JsonProperty("assignment_group_name") String assignmentGroupName,
      String outcome,
      List<OutcomeView> outcomes,
      OffsetDateTime created,
      @JsonProperty("completed_on") OffsetDateTime completedOn,
      @JsonProperty("due_on") OffsetDateTime dueOn,
      boolean overdue,
      @JsonProperty("can_complete") boolean canComplete,
      @JsonProperty("can_claim") boolean canClaim,
      @JsonProperty("can_assign") boolean canAssign) {}

  record Counts(long mine, long group) {}

  record TaskList(List<TaskView> tasks, Counts counts) {}

  record Next(UUID user, UUID group) {}

  record CompleteInput(String outcome, String comments, Map<String, Object> fields, Next next) {}

  record AssignInput(UUID user, UUID group) {}

  /** 작업을 완료하면서 사람이 입력한 필드를 저장하는 중 (그 저장으로 같은 작업을 조건 완료하지 않게) */
  private static final ThreadLocal<Boolean> COMPLETING = new ThreadLocal<>();

  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final WorkflowEngine engine;
  private final ScriptConditions conditions;
  private final TranslationService translations;
  private final WorkflowAssignment assignment;
  private final ObjectProvider<NotificationService> notifications;

  WorkflowTasks(
      TenantJdbc tenantJdbc,
      RecordService records,
      WorkflowEngine engine,
      ScriptConditions conditions,
      TranslationService translations,
      WorkflowAssignment assignment,
      ObjectProvider<NotificationService> notifications) {
    this.assignment = assignment;
    this.notifications = notifications;
    this.translations = translations;
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.engine = engine;
    this.conditions = conditions;
  }

  // ---------------------------------------------------------------- 목록

  /**
   * @param filter {@code mine}(나에게 할당된 진행 중) / {@code group}(내 그룹의 진행 중) / {@code done}(내가 처리한 것)
   */
  TaskList list(RecordContext ctx, String filter) {
    UUID me = requireUser(ctx);
    RecordContext system = system(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          List<UUID> groups = groupsOf(jdbc, me);
          String groupIn = groups.isEmpty() ? null : "assignment_groupIN" + join(groups);
          String q =
              switch (filter == null ? "mine" : filter) {
                case "group" ->
                    groupIn == null ? null : "state=open^" + groupIn + "^ORDERBYsys_created_on";
                case "done" -> "completed_by=" + me + "^ORDERBYDESCcompleted_on";
                default -> "state=open^assigned_to=" + me + "^ORDERBYsys_created_on";
              };
          List<TaskView> tasks = new ArrayList<>();
          if (q != null) {
            for (RecordData t :
                records
                    .query(
                        system,
                        WorkflowService.TASK,
                        EncodedQuery.parse(q),
                        LIMIT,
                        0,
                        DisplayMode.FALSE)
                    .rows()) {
              tasks.add(view(ctx, system, jdbc, t));
            }
          }
          long mine =
              records.count(
                  system, WorkflowService.TASK, EncodedQuery.parse("state=open^assigned_to=" + me));
          long group =
              groupIn == null
                  ? 0
                  : records.count(
                      system,
                      WorkflowService.TASK,
                      EncodedQuery.parse("state=open^assigned_toISEMPTY^" + groupIn));
          return new TaskList(tasks, new Counts(mine, group));
        });
  }

  /** 레코드의 열린 작업 (폼 버튼) */
  List<TaskView> forRecord(RecordContext ctx, UUID document) {
    RecordContext system = system(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          List<TaskView> out = new ArrayList<>();
          for (RecordData t :
              records
                  .query(
                      system,
                      WorkflowService.TASK,
                      EncodedQuery.parse(
                          "state=open^document=" + document + "^ORDERBYsys_created_on"),
                      LIMIT,
                      0,
                      DisplayMode.FALSE)
                  .rows()) {
            out.add(view(ctx, system, jdbc, t));
          }
          return out;
        });
  }

  private TaskView view(RecordContext ctx, RecordContext system, JdbcClient jdbc, RecordData t) {
    UUID me = ctx.userSysId();
    boolean open = OPEN.equals(t.get("state"));
    UUID assigned = (UUID) t.get("assigned_to");
    UUID group = (UUID) t.get("assignment_group");
    boolean canComplete = open && canComplete(ctx, jdbc, t);
    boolean canClaim =
        open
            && assigned == null
            && group != null
            && me != null
            && WorkflowAssignment.member(jdbc, me, group);
    boolean canAssign = open && canAssign(ctx, jdbc, t);
    List<OutcomeView> outcomes = null;
    if (open) {
      UserTask task = taskStep(system, t);
      if (task != null) {
        outcomes =
            task.outcomes().stream()
                .map(o ->
                    new OutcomeView(
                        o.id(),
                        translations.text(ctx, null, o.label()),
                        o.commentRequired(),
                        o.mandatoryFields(),
                        o.chooseGroups() != null,
                        o.chooseGroups() == null || o.chooseGroups().isEmpty()
                            ? null
                            : o.chooseGroups()))
                .toList();
      }
    }
    String table = (String) t.get("table_name");
    UUID document = (UUID) t.get("document");
    String display = null;
    if (table != null && document != null) {
      display =
          records
              .get(ctx, table, document, DisplayMode.FALSE)
              .map(r -> displayOf(ctx, r))
              .orElse(null);
    }
    UUID workflow = (UUID) t.get("workflow");
    return new TaskView(
        t.sysId(),
        translations.text(ctx, null, (String) t.get("label")),
        (String) t.get("state"),
        (String) t.get("step_id"),
        workflow,
        name(jdbc, "sys_workflow", "name", workflow),
        table,
        document,
        display,
        assigned,
        name(jdbc, "sys_user", "user_name", assigned),
        group,
        name(jdbc, "sys_user_group", "name", group),
        (String) t.get("outcome"),
        outcomes,
        (OffsetDateTime) t.get("sys_created_on"),
        (OffsetDateTime) t.get("completed_on"),
        (OffsetDateTime) t.get("due_on"),
        Boolean.TRUE.equals(t.get("overdue")),
        canComplete,
        canClaim,
        canAssign);
  }

  private String displayOf(RecordContext ctx, RecordData r) {
    TableMeta meta = records.table(ctx, r.table());
    return meta.displayField().map(f -> r.get(f.element())).map(String::valueOf).orElse(null);
  }

  // ---------------------------------------------------------------- 가져가기·담당자 변경

  /** 그룹 구성원이 담당자 없는 작업을 가져간다. 동시에 가져가면 먼저 잠근 한 명만 성공 */
  void claim(RecordContext ctx, UUID id) {
    UUID me = requireUser(ctx);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordData t = lockOpen(ctx, jdbc, id);
          if (t.get("assigned_to") != null) {
            throw new ApiException(
                HttpStatus.CONFLICT, "WORKFLOW_TASK_TAKEN", Msg.of("server.workflow.task.taken"));
          }
          UUID group = (UUID) t.get("assignment_group");
          if (!ctx.hasRole(WorkflowService.ADMIN)
              && (group == null || !WorkflowAssignment.member(jdbc, me, group))) {
            throw notYours();
          }
          records.update(
              system(ctx), WorkflowService.TASK, id, Map.of("assigned_to", me), null, false);
          return null;
        });
  }

  /** 담당자 변경: 현재 담당자, 그룹 관리자, admin */
  void assign(RecordContext ctx, UUID id, AssignInput in) {
    requireUser(ctx);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordData t = lockOpen(ctx, jdbc, id);
          if (!canAssign(ctx, jdbc, t)) {
            throw notYours();
          }
          UUID group = in.group() != null ? in.group() : (UUID) t.get("assignment_group");
          List<FieldError> errors = new ArrayList<>();
          if (in.group() != null && !activeGroup(jdbc, in.group())) {
            errors.add(new FieldError("group", Msg.of("server.workflow.task.badAssignee")));
          }
          if (in.user() != null && !WorkflowAssignment.active(jdbc, in.user())) {
            errors.add(new FieldError("user", Msg.of("server.workflow.task.badAssignee")));
          }
          if (in.user() == null && group == null) {
            errors.add(new FieldError("user", Msg.of("server.workflow.task.assigneeRequired")));
          }
          if (!errors.isEmpty()) {
            throw RecordErrors.validation(errors);
          }
          Map<String, Object> v = new HashMap<>();
          v.put("assigned_to", in.user());
          v.put("assignment_group", group);
          records.update(system(ctx), WorkflowService.TASK, id, v, null, false);
          return null;
        });
  }

  // ---------------------------------------------------------------- 완료

  void complete(RecordContext ctx, UUID id, CompleteInput in) {
    UUID me = requireUser(ctx);
    RecordContext system = system(ctx);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordData t = lockOpen(ctx, jdbc, id);
          if (!canComplete(ctx, jdbc, t)) {
            throw notYours();
          }
          RecordData run = waitingRun(system, t);
          UserTask task = taskStep(system, t);
          if (run == null || task == null) {
            throw closed();
          }
          Outcome o = in.outcome() == null ? null : task.outcome(in.outcome());
          List<FieldError> errors = new ArrayList<>();
          if (o == null) {
            throw RecordErrors.validation(
                List.of(new FieldError("outcome", Msg.of("server.workflow.task.outcome"))));
          }
          String comments = in.comments() == null || in.comments().isBlank() ? null : in.comments();
          if (o.commentRequired() && comments == null) {
            errors.add(new FieldError("comments", Msg.of("server.workflow.task.commentRequired")));
          }
          Assigned next = next(jdbc, o, in.next(), errors);
          if (!errors.isEmpty()) {
            throw RecordErrors.validation(errors);
          }
          String table = (String) t.get("table_name");
          UUID document = (UUID) t.get("document");
          // 사람이 입력한 필드는 그 사람의 권한으로 (ACL·BR 검증)
          if (in.fields() != null && !in.fields().isEmpty()) {
            if (table == null || document == null) {
              throw RecordErrors.badRequest(
                  "WORKFLOW_NO_RECORD", Msg.of("server.workflow.noRecord"));
            }
            COMPLETING.set(Boolean.TRUE);
            try {
              records.update(ctx, table, document, in.fields(), null, false);
            } finally {
              COMPLETING.remove();
            }
          }
          if (!o.mandatoryFields().isEmpty() && table != null && document != null) {
            RecordData record =
                records.get(system, table, document, DisplayMode.FALSE).orElseThrow();
            for (String f : o.mandatoryFields()) {
              Object v = record.get(f);
              if (v == null || (v instanceof String str && str.isBlank())) {
                errors.add(new FieldError(f, Msg.of("server.workflow.task.mandatory")));
              }
            }
            if (!errors.isEmpty()) {
              throw RecordErrors.validation(errors);
            }
          }
          ObjectNode out = outputs(o.id(), me, comments, t);
          Map<String, Object> extra = new HashMap<>();
          if (o.assignToMe()) {
            extra.put("assigned_to", me);
          }
          finish(system, t, o.id(), comments, me);
          engine.resume(
              system, run, task.id(), "user_task", out, o.values(), extra, o.target(), next);
          return null;
        });
  }

  /**
   * 대상 레코드를 저장했을 때 {@code complete_when}에 맞는 열린 작업을 결과 {@code condition}으로 완료한다 (호출자의 트랜잭션). 워크플로우가
   * 하는 저장과 작업 완료 중의 저장에서는 하지 않는다.
   */
  void completeByCondition(
      RecordContext system, JdbcClient jdbc, TableMeta table, RecordData record) {
    if (Boolean.TRUE.equals(COMPLETING.get()) || WorkflowEngine.workflowWriting()) {
      return;
    }
    List<UUID> open =
        jdbc.sql(
                """
                SELECT "sys_id" FROM "sys_workflow_task"
                 WHERE "document" = ? AND "state" = 'open' ORDER BY "sys_created_on"
                """)
            .param(record.sysId())
            .query(UUID.class)
            .list();
    if (open.isEmpty()) {
      return;
    }
    // 저장한 뒤의 전체 값으로 조건을 본다
    RecordData saved =
        records.get(system, table.name(), record.sysId(), DisplayMode.FALSE).orElse(null);
    if (saved == null) {
      return;
    }
    for (UUID id : open) {
      jdbc.sql("SELECT 1 FROM \"sys_workflow_task\" WHERE \"sys_id\" = ? FOR UPDATE")
          .param(id)
          .query()
          .listOfRows();
      RecordData t = records.get(system, WorkflowService.TASK, id, DisplayMode.FALSE).orElse(null);
      if (t == null || !OPEN.equals(t.get("state"))) {
        continue;
      }
      UserTask task = taskStep(system, t);
      RecordData run = waitingRun(system, t);
      if (task == null || run == null || task.completeWhen() == null) {
        continue;
      }
      if (!conditions.matches(
          system, table, task.completeWhen(), saved, "Workflow task " + task.id())) {
        continue;
      }
      finish(system, t, CONDITION, null, null);
      engine.resume(
          system,
          run,
          task.id(),
          "user_task",
          outputs(CONDITION, null, null, t),
          null,
          Map.of(),
          Program.NEXT,
          null);
    }
  }

  // ---------------------------------------------------------------- 기한 (M8.4d-3b)

  /**
   * 기한이 지난 작업 (호출자의 트랜잭션, system 권한). 아직 열려 있고 그 기한 그대로일 때만 지남 표시를 하고 정의의 처리를 한다: 알림, 담당자 다시 지정, 결과
   * {@code overdue}로 끝내고 단계 이동
   *
   * @param due 작업을 등록할 때의 기한 (그 사이 바뀌었으면 하지 않는다)
   */
  void overdue(RecordContext system, JdbcClient jdbc, UUID id, OffsetDateTime due) {
    jdbc.sql("SELECT 1 FROM \"sys_workflow_task\" WHERE \"sys_id\" = ? FOR UPDATE")
        .param(id)
        .query()
        .listOfRows();
    RecordData t = records.get(system, WorkflowService.TASK, id, DisplayMode.FALSE).orElse(null);
    if (t == null
        || !OPEN.equals(t.get("state"))
        || Boolean.TRUE.equals(t.get("overdue"))
        || !(t.get("due_on") instanceof OffsetDateTime on)
        || !on.toInstant()
            .truncatedTo(java.time.temporal.ChronoUnit.MICROS)
            .equals(due.toInstant().truncatedTo(java.time.temporal.ChronoUnit.MICROS))) {
      return;
    }
    RecordData run = waitingRun(system, t);
    UserTask task = taskStep(system, t);
    if (run == null || task == null || task.due() == null) {
      return;
    }
    records.update(system, WorkflowService.TASK, id, Map.of("overdue", true), null, false);
    Program.Due d = task.due();
    String table = (String) t.get("table_name");
    UUID document = (UUID) t.get("document");
    switch (d.action()) {
      case "notify" -> {
        UUID user = (UUID) t.get("assigned_to");
        UUID group = (UUID) t.get("assignment_group");
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("task", t.get("label"));
        variables.put("due_on", on.toString());
        notifications
            .getObject()
            .call(
                system,
                d.notification(),
                table,
                document,
                user == null ? List.of() : List.of(user),
                user == null && group != null ? List.of(group) : List.of(),
                variables);
      }
      case "reassign" -> {
        JsonNode spec = WorkflowEngine.waiting(run).path("due_assignee");
        RecordData record =
            table == null || document == null
                ? null
                : records.get(system, table, document, DisplayMode.FALSE).orElse(null);
        Assigned a =
            assignment.task(system, jdbc, spec.isObject() ? spec : d.assignee(), record, null);
        Map<String, Object> v = new HashMap<>();
        v.put("assigned_to", a.user());
        v.put("assignment_group", a.group());
        records.update(system, WorkflowService.TASK, id, v, null, false);
      }
      case "go_to_stage" -> {
        finish(system, t, OVERDUE, null, null);
        engine.resume(
            system,
            run,
            task.id(),
            "user_task",
            outputs(OVERDUE, null, null, t),
            null,
            Map.of(),
            d.target(),
            null);
      }
      default -> {}
    }
  }

  // ---------------------------------------------------------------- 도움

  private Assigned next(JdbcClient jdbc, Outcome o, Next in, List<FieldError> errors) {
    if (o.chooseGroups() == null) {
      return null;
    }
    if (in == null || (in.user() == null && in.group() == null)) {
      errors.add(new FieldError("next", Msg.of("server.workflow.task.nextRequired")));
      return null;
    }
    List<String> allowed = o.chooseGroups();
    if (in.group() != null) {
      String name = name(jdbc, "sys_user_group", "name", in.group());
      if (!activeGroup(jdbc, in.group()) || (!allowed.isEmpty() && !allowed.contains(name))) {
        errors.add(new FieldError("next.group", Msg.of("server.workflow.task.badAssignee")));
        return null;
      }
    }
    if (in.user() != null) {
      boolean ok = WorkflowAssignment.active(jdbc, in.user());
      if (ok && in.group() != null) {
        ok = WorkflowAssignment.member(jdbc, in.user(), in.group());
      } else if (ok && !allowed.isEmpty()) {
        ok =
            allowed.stream()
                .map(n -> WorkflowAssignment.groupByName(jdbc, n))
                .filter(Objects::nonNull)
                .anyMatch(g -> WorkflowAssignment.member(jdbc, in.user(), g));
      }
      if (!ok) {
        errors.add(new FieldError("next.user", Msg.of("server.workflow.task.badAssignee")));
        return null;
      }
    }
    return new Assigned(in.user(), in.group());
  }

  private static ObjectNode outputs(String outcome, UUID by, String comments, RecordData t) {
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    out.put("outcome", outcome);
    out.put("completed_by", by == null ? null : by.toString());
    out.put("comments", comments);
    Object assigned = t.get("assigned_to");
    Object group = t.get("assignment_group");
    out.put("assigned_to", assigned == null ? null : assigned.toString());
    out.put("assignment_group", group == null ? null : group.toString());
    return out;
  }

  private void finish(
      RecordContext system, RecordData t, String outcome, String comments, UUID by) {
    Map<String, Object> v = new HashMap<>();
    v.put("state", COMPLETED);
    v.put("outcome", outcome);
    v.put("comments", comments);
    v.put("completed_by", by);
    v.put("completed_on", OffsetDateTime.now(ZoneOffset.UTC));
    records.update(system, WorkflowService.TASK, t.sysId(), v, null, false);
  }

  /** 작업을 기다리는 실행 (잠금). 이 작업을 기다리지 않으면 null */
  private RecordData waitingRun(RecordContext system, RecordData t) {
    RecordData run = engine.lock(system, (UUID) t.get("run"));
    if (!WorkflowEngine.waitingAt(run, (String) t.get("step_id"))
        || !t.sysId().toString().equals(WorkflowEngine.waiting(run).path("task").asString(null))) {
      return null;
    }
    return run;
  }

  /** 작업의 스텝 정의 (실행의 버전) */
  private UserTask taskStep(RecordContext system, RecordData t) {
    RecordData run =
        records
            .get(system, WorkflowService.RUN, (UUID) t.get("run"), DisplayMode.FALSE)
            .orElse(null);
    if (run == null) {
      return null;
    }
    Program program = engine.program(system, run);
    int at = program.positionOf((String) t.get("step_id"));
    if (at < 0) {
      return null;
    }
    Instruction i = program.code().get(at);
    return i instanceof UserTask u ? u : null;
  }

  private RecordData lockOpen(RecordContext ctx, JdbcClient jdbc, UUID id) {
    jdbc.sql("SELECT 1 FROM \"sys_workflow_task\" WHERE \"sys_id\" = ? FOR UPDATE")
        .param(id)
        .query()
        .listOfRows();
    RecordData t =
        records
            .get(system(ctx), WorkflowService.TASK, id, DisplayMode.FALSE)
            .orElseThrow(RecordErrors::recordNotFound);
    if (!visible(ctx, jdbc, t)) {
      throw RecordErrors.recordNotFound();
    }
    if (!OPEN.equals(t.get("state"))) {
      throw closed();
    }
    return t;
  }

  /** 담당자·그룹 구성원·그룹 관리자·workflow_admin만 작업을 볼 수 있다 */
  private boolean visible(RecordContext ctx, JdbcClient jdbc, RecordData t) {
    if (ctx.hasRole(WorkflowService.WORKFLOW_ADMIN) || ctx.hasRole(WorkflowService.ADMIN)) {
      return true;
    }
    UUID me = ctx.userSysId();
    UUID group = (UUID) t.get("assignment_group");
    return me != null
        && (me.equals(t.get("assigned_to"))
            || me.equals(t.get("completed_by"))
            || (group != null
                && (WorkflowAssignment.member(jdbc, me, group) || manages(jdbc, me, group))));
  }

  private static boolean canComplete(RecordContext ctx, JdbcClient jdbc, RecordData t) {
    if (ctx.hasRole(WorkflowService.ADMIN)) {
      return true;
    }
    UUID me = ctx.userSysId();
    UUID assigned = (UUID) t.get("assigned_to");
    UUID group = (UUID) t.get("assignment_group");
    if (me == null) {
      return false;
    }
    if (assigned != null) {
      return assigned.equals(me);
    }
    return group != null && WorkflowAssignment.member(jdbc, me, group);
  }

  private static boolean canAssign(RecordContext ctx, JdbcClient jdbc, RecordData t) {
    if (ctx.hasRole(WorkflowService.ADMIN)) {
      return true;
    }
    UUID me = ctx.userSysId();
    UUID group = (UUID) t.get("assignment_group");
    return me != null
        && (me.equals(t.get("assigned_to")) || (group != null && manages(jdbc, me, group)));
  }

  private static boolean manages(JdbcClient jdbc, UUID user, UUID group) {
    return jdbc.sql(
                "SELECT count(*) FROM \"sys_user_group\" WHERE \"sys_id\" = ? AND \"manager\" = ?")
            .param(group)
            .param(user)
            .query(Long.class)
            .single()
        > 0;
  }

  private static boolean activeGroup(JdbcClient jdbc, UUID group) {
    return jdbc.sql("SELECT count(*) FROM \"sys_user_group\" WHERE \"sys_id\" = ? AND \"active\"")
            .param(group)
            .query(Long.class)
            .single()
        > 0;
  }

  private static List<UUID> groupsOf(JdbcClient jdbc, UUID user) {
    return jdbc.sql(
            """
            SELECT m."group" FROM "sys_user_grmember" m
              JOIN "sys_user_group" g ON g."sys_id" = m."group" AND g."active"
             WHERE m."user" = ?
            """)
        .param(user)
        .query(UUID.class)
        .list();
  }

  /** 고정 테이블·컬럼의 이름 (화면 표시용) */
  static String name(JdbcClient jdbc, String table, String column, UUID id) {
    if (id == null) {
      return null;
    }
    return jdbc.sql("SELECT \"" + column + "\" FROM \"" + table + "\" WHERE \"sys_id\" = ?")
        .param(id)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  private static String join(List<UUID> ids) {
    return String.join(",", ids.stream().map(UUID::toString).toList());
  }

  private static UUID requireUser(RecordContext ctx) {
    if (ctx.userSysId() == null) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "WORKFLOW_TASK_NOT_YOURS", Msg.of("server.workflow.task.notYours"));
    }
    return ctx.userSysId();
  }

  private static ApiException notYours() {
    return new ApiException(
        HttpStatus.FORBIDDEN, "WORKFLOW_TASK_NOT_YOURS", Msg.of("server.workflow.task.notYours"));
  }

  private static ApiException closed() {
    return new ApiException(
        HttpStatus.CONFLICT, "WORKFLOW_TASK_CLOSED", Msg.of("server.workflow.task.closed"));
  }

  private static RecordContext system(RecordContext ctx) {
    return RecordContext.system(ctx.tenant(), ctx.actor());
  }
}
