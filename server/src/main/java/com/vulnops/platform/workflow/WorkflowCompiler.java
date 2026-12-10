package com.vulnops.platform.workflow;

import static com.vulnops.platform.workflow.Program.NEXT;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.workflow.Program.Action;
import com.vulnops.platform.workflow.Program.Approval;
import com.vulnops.platform.workflow.Program.Branch;
import com.vulnops.platform.workflow.Program.Comparison;
import com.vulnops.platform.workflow.Program.End;
import com.vulnops.platform.workflow.Program.GoTo;
import com.vulnops.platform.workflow.Program.If;
import com.vulnops.platform.workflow.Program.Instruction;
import com.vulnops.platform.workflow.Program.Jump;
import com.vulnops.platform.workflow.Program.Outcome;
import com.vulnops.platform.workflow.Program.ResultStep;
import com.vulnops.platform.workflow.Program.Stage;
import com.vulnops.platform.workflow.Program.Trigger;
import com.vulnops.platform.workflow.Program.UserTask;
import com.vulnops.platform.workflow.Program.Variable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * 정의 JSON → {@link Program} (P-13 §14.1). 게시 전 검사도 여기서 한다: 구조, 없는 테이블·필드·Role, 비밀 필드, 앞에서 나오지 않은 값,
 * 닿을 수 없는 스텝, 조건 구문. 실행할 때는 딕셔너리 없이 구조만 다시 읽는다 (게시한 버전은 이미 검사를 통과했다).
 */
final class WorkflowCompiler {

  /** 검사 문제 하나 */
  record Problem(String path, String code, Msg message) {}

  record Result(Program program, List<Problem> problems) {
    boolean ok() {
      return problems.isEmpty();
    }
  }

  /**
   * @param tables null이면 딕셔너리 검사를 하지 않는다
   * @param roles 있는 Role 이름. null이면 검사하지 않는다
   */
  record Lookup(
      Function<String, TableMeta> tables,
      Set<String> roles,
      Set<String> groups,
      Set<String> users,
      Set<String> templates) {
    static final Lookup NONE = new Lookup(null, null, null, null, null);

    Lookup(Function<String, TableMeta> tables, Set<String> roles) {
      this(tables, roles, null, null, null);
    }
  }

  /** 되돌아가기 상한 (P-13 §5) */
  static final int MAX_RETURNS = 10;

  static final Set<String> ASSIGNEE_TYPES =
      Set.of("user", "group", "field", "role", "rule", "manual");
  static final Set<String> PICKS = Set.of("group", "least_busy");
  static final Set<String> APPROVAL_RESULTS = Set.of("approved", "rejected", "withdrawn");

  static final Set<String> TASK_OUTPUTS =
      Set.of("outcome", "completed_by", "comments", "assigned_to", "assignment_group");
  static final Set<String> APPROVAL_OUTPUTS =
      Set.of("result", "request", "last_approver", "comments");

  static final int LOOKUP_MAX = 500;

  static final Set<String> FREQUENCIES = Set.of("on_match", "on_change", "first_only", "every");
  static final Set<String> IF_RUNNING = Set.of("skip", "restart", "parallel");
  static final Set<String> SOURCES = Set.of("all", "ui", "api");
  static final Set<String> VARIABLE_TYPES = Set.of("string", "integer", "boolean", "reference");
  static final Set<String> OPERATORS =
      Set.of("=", "!=", ">", ">=", "<", "<=", "empty", "not_empty", "contains");
  static final Set<String> END_STATES = Set.of("completed", "cancelled");

  /** 기본 액션과 출력 (M8.4a: 레코드 액션) */
  static final Map<String, Set<String>> ACTIONS =
      Map.of(
          "lookup_record", Set.of("found", "sys_id", "values"),
          "lookup_records", Set.of("count", "sys_ids"),
          "create_record", Set.of("sys_id"),
          "update_record", Set.of("sys_id"),
          "delete_record", Set.of("sys_id"));

  static final Set<String> RUN_VALUES =
      Set.of("sys_id", "started_by", "started_on", "table_name", "document");

  private static final Pattern ID = Pattern.compile("^[a-z][a-z0-9_]{0,99}$");
  static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([^{}]*?)\\s*}}");

  private final Lookup lookup;
  private final List<Problem> problems = new ArrayList<>();
  private final List<Instruction> code = new ArrayList<>();
  private final Set<String> ids = new HashSet<>();

  /** 지금까지 지나온 스텝과 출력 (뒤 스텝의 값은 고를 수 없다) */
  private final Map<String, Set<String>> outputs = new HashMap<>();

  private Trigger trigger;
  private TableMeta table;
  private final Set<String> variables = new HashSet<>();
  private final List<Variable> declared = new ArrayList<>();

  /** 스텝 id → 액션 이름 또는 if (값 목록의 타입을 정할 때) */
  private final Map<String, String> kinds = new java.util.LinkedHashMap<>();

  /** lookup_record 스텝 id → 조회한 테이블 (values.필드의 타입) */
  private final Map<String, String> lookupTables = new HashMap<>();

  /** 값 목록을 구할 스텝 (그 스텝 앞에서 쓸 수 있는 값). null이면 정의 끝 */
  private String at;

  private Available available;

  private WorkflowCompiler(Lookup lookup) {
    this.lookup = lookup;
  }

  // ------------------------------------------------------------------ 값 목록 (설계 화면 값 선택기)

  /** 값 선택기 한 줄: {@code {{path}}}로 넣는다 */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Value(String path, String type, String label, String reference) {}

  /** 한 위치에서 쓸 수 있는 값의 재료 */
  record Available(
      Trigger trigger,
      TableMeta table,
      List<Variable> variables,
      Map<String, String> steps,
      Map<String, String> lookupTables) {

    List<Value> values(Lookup lookup) {
      List<Value> out = new ArrayList<>();
      if (trigger != null && trigger.table() != null) {
        fields(out, "record", table);
        if (trigger.onRecord()) {
          fields(out, "trigger.record", table);
          if (trigger.onUpdate()) {
            fields(out, "trigger.previous", table);
          }
        }
      }
      for (Variable v : variables) {
        out.add(new Value("variables." + v.name(), v.type(), v.name(), null));
      }
      out.add(new Value("run.sys_id", "string", null, null));
      out.add(new Value("run.started_by", "reference", null, "sys_user"));
      out.add(new Value("run.started_on", "date_time", null, null));
      out.add(new Value("run.table_name", "string", null, null));
      out.add(new Value("run.document", "string", null, null));
      for (Map.Entry<String, String> e : steps.entrySet()) {
        String p = "steps." + e.getKey() + ".";
        switch (e.getValue()) {
          case "if" -> out.add(new Value(p + "branch", "string", null, null));
          case "lookup_record" -> {
            String t = lookupTables.get(e.getKey());
            out.add(new Value(p + "found", "boolean", null, null));
            out.add(new Value(p + "sys_id", "reference", null, t));
            TableMeta meta = t == null || lookup.tables() == null ? null : lookup.tables().apply(t);
            fields(out, p + "values", meta);
          }
          case "lookup_records" -> {
            out.add(new Value(p + "count", "integer", null, null));
            out.add(new Value(p + "sys_ids", "list", null, null));
          }
          case "user_task" -> {
            out.add(new Value(p + "outcome", "string", null, null));
            out.add(new Value(p + "completed_by", "reference", null, "sys_user"));
            out.add(new Value(p + "comments", "string", null, null));
            out.add(new Value(p + "assigned_to", "reference", null, "sys_user"));
            out.add(new Value(p + "assignment_group", "reference", null, "sys_user_group"));
          }
          case "approval" -> {
            out.add(new Value(p + "result", "string", null, null));
            out.add(new Value(p + "request", "reference", null, "sys_approval_request"));
            out.add(new Value(p + "last_approver", "reference", null, "sys_user"));
            out.add(new Value(p + "comments", "string", null, null));
          }
          default -> out.add(new Value(p + "sys_id", "string", null, null));
        }
      }
      return out;
    }

    /** 일반 필드만. 비밀 필드는 넣지 않는다 */
    private static void fields(List<Value> out, String prefix, TableMeta t) {
      if (t == null) {
        return;
      }
      t.allFields().stream()
          .filter(f -> f.active() && f.type().hasColumn() && !f.type().isSecret())
          .sorted(java.util.Comparator.comparing(FieldMeta::element))
          .forEach(f ->
              out.add(
                  new Value(
                      prefix + "." + f.element(), f.internalType(), f.label(), f.reference())));
    }
  }

  /**
   * 스텝 {@code step} 앞에서 쓸 수 있는 값 (P-13 §3.2). 뒤 스텝의 값은 넣지 않고 비밀 필드는 빼며 정의에 문제가 있어도 아는 데까지 돌려준다.
   * step이 없거나 정의에 없으면 정의 끝에서 쓸 수 있는 값.
   */
  static List<Value> values(JsonNode definition, Lookup lookup, String step) {
    WorkflowCompiler c = new WorkflowCompiler(lookup);
    c.at = step;
    if (definition != null && definition.isObject()) {
      c.trigger(definition.path("trigger"));
      c.variables(definition.path("variables"));
      c.stages(definition.path("stages"));
    }
    c.snapshot();
    return c.available.values(lookup);
  }

  private void snapshot() {
    if (available == null) {
      available =
          new Available(
              trigger,
              table,
              List.copyOf(declared),
              new java.util.LinkedHashMap<>(kinds),
              Map.copyOf(lookupTables));
    }
  }

  static Result compile(JsonNode definition, Lookup lookup) {
    WorkflowCompiler c = new WorkflowCompiler(lookup);
    if (definition == null || !definition.isObject()) {
      c.problem("", "INVALID_DEFINITION", Msg.of("server.workflow.invalid.json"));
      return new Result(null, c.problems);
    }
    c.trigger(definition.path("trigger"));
    List<Variable> vars = c.variables(definition.path("variables"));
    List<String> protectedFields = c.protectedFields(definition.path("protected_fields"));
    c.stages(definition.path("stages"));
    Program program =
        c.trigger == null ? null : new Program(c.trigger, vars, c.code, protectedFields);
    return new Result(c.problems.isEmpty() ? program : null, List.copyOf(c.problems));
  }

  /** 실행용: 이미 게시한 정의 */
  static Program load(JsonNode definition) {
    Result r = compile(definition, Lookup.NONE);
    if (!r.ok()) {
      throw new IllegalStateException(
          "Published workflow definition is not valid: " + r.problems());
    }
    return r.program();
  }

  // ------------------------------------------------------------------ 트리거

  private void trigger(JsonNode t) {
    String path = "trigger";
    if (!t.isObject()) {
      required(path);
      return;
    }
    String type = text(t.path("type"));
    if (type == null) {
      required(path + ".type");
    } else if (!Program.TRIGGER_TYPES.contains(type)) {
      invalid(path + ".type", type);
    }
    String tableName = text(t.path("table"));
    boolean recordTrigger =
        Program.RECORD_CREATED.equals(type)
            || Program.RECORD_UPDATED.equals(type)
            || Program.RECORD_CREATED_OR_UPDATED.equals(type)
            || Program.MANUAL.equals(type);
    if (tableName == null && recordTrigger) {
      required(path + ".table");
    }
    if (tableName != null) {
      table = table(path + ".table", tableName);
    }
    String condition = text(t.path("condition"));
    if (condition != null) {
      condition(path + ".condition", condition, table);
    }
    String frequency = defaulted(t.path("frequency"), "on_match");
    if (!FREQUENCIES.contains(frequency)) {
      invalid(path + ".frequency", frequency);
    }
    List<String> changeFields = strings(path + ".change_fields", t.path("change_fields"));
    if ("on_change".equals(frequency) && changeFields.isEmpty()) {
      required(path + ".change_fields");
    }
    for (int i = 0; i < changeFields.size(); i++) {
      field(path + ".change_fields[" + i + "]", table, changeFields.get(i));
    }
    String ifRunning = defaulted(t.path("if_running"), "skip");
    if (!IF_RUNNING.contains(ifRunning)) {
      invalid(path + ".if_running", ifRunning);
    }
    String source = defaulted(t.path("source"), "all");
    if (!SOURCES.contains(source)) {
      invalid(path + ".source", source);
    }
    List<String> roles = strings(path + ".roles", t.path("roles"));
    if (lookup.roles() != null) {
      for (int i = 0; i < roles.size(); i++) {
        if (!lookup.roles().contains(roles.get(i))) {
          problem(
              path + ".roles[" + i + "]",
              "UNKNOWN_ROLE",
              Msg.of("server.workflow.invalid.role", roles.get(i)));
        }
      }
    }
    JsonNode children = t.path("include_children");
    trigger =
        type == null
            ? null
            : new Trigger(
                type,
                tableName,
                condition,
                children.isMissingNode() || children.isNull() || children.asBoolean(),
                frequency,
                changeFields,
                ifRunning,
                source,
                roles);
  }

  private List<Variable> variables(JsonNode list) {
    List<Variable> out = new ArrayList<>();
    if (list.isMissingNode() || list.isNull()) {
      return out;
    }
    if (!list.isArray()) {
      invalid("variables", "variables");
      return out;
    }
    for (int i = 0; i < list.size(); i++) {
      JsonNode v = list.get(i);
      String path = "variables[" + i + "]";
      String name = text(v.path("name"));
      if (name == null) {
        required(path + ".name");
        continue;
      }
      if (!ID.matcher(name).matches()) {
        problem(path + ".name", "INVALID_ID", Msg.of("server.workflow.invalid.id", name));
      } else if (!variables.add(name)) {
        problem(
            path + ".name", "DUPLICATE_ID", Msg.of("server.workflow.invalid.duplicateId", name));
      }
      String type = defaulted(v.path("type"), "string");
      if (!VARIABLE_TYPES.contains(type)) {
        invalid(path + ".type", type);
      }
      Variable variable = new Variable(name, type, v.path("mandatory").asBoolean());
      out.add(variable);
      declared.add(variable);
    }
    return out;
  }

  /** 진행 중에 워크플로우로만 바꾸는 필드 (P-13 §5) */
  private List<String> protectedFields(JsonNode list) {
    List<String> out = strings("protected_fields", list);
    if (!out.isEmpty() && triggerTable() == null) {
      required("trigger.table");
    }
    for (int i = 0; i < out.size(); i++) {
      field("protected_fields[" + i + "]", table, out.get(i));
    }
    return out;
  }

  // ------------------------------------------------------------------ 단계·스텝

  /** 지금까지 나온 단계 id → 명령 위치 (되돌아갈 수 있는 단계) */
  private final Map<String, Integer> stagePositions = new HashMap<>();

  private void stages(JsonNode list) {
    if (list.isMissingNode() || list.isNull()) {
      return;
    }
    if (!list.isArray()) {
      invalid("stages", "stages");
      return;
    }
    Set<String> stageIds = new HashSet<>();
    for (int i = 0; i < list.size(); i++) {
      JsonNode s = list.get(i);
      String path = "stages[" + i + "]";
      String id = text(s.path("id"));
      if (id == null) {
        required(path + ".id");
      } else if (!ID.matcher(id).matches()) {
        problem(path + ".id", "INVALID_ID", Msg.of("server.workflow.invalid.id", id));
      } else if (!stageIds.add(id)) {
        problem(path + ".id", "DUPLICATE_ID", Msg.of("server.workflow.invalid.duplicateId", id));
      }
      String label = text(s.path("label"));
      JsonNode enter = s.path("enter_values");
      JsonNode values = null;
      if (!enter.isMissingNode() && !enter.isNull()) {
        if (!enter.isObject()) {
          invalid(path + ".enter_values", "enter_values");
        } else if (!enter.isEmpty()) {
          values = enter;
          recordValues(path + ".enter_values", enter);
        }
      }
      if (id != null && !stagePositions.containsKey(id)) {
        stagePositions.put(id, code.size());
      }
      code.add(new Stage(id, label == null ? id : label, values));
      steps(path + ".steps", s.path("steps"));
    }
  }

  /**
   * @return 마지막 스텝이 종료라서 이 목록 다음으로 이어지지 않으면 true
   */
  private boolean steps(String path, JsonNode list) {
    if (list.isMissingNode() || list.isNull()) {
      return false;
    }
    if (!list.isArray()) {
      invalid(path, "steps");
      return false;
    }
    boolean ended = false;
    for (int i = 0; i < list.size(); i++) {
      String p = path + "[" + i + "]";
      if (ended) {
        problem(p, "UNREACHABLE", Msg.of("server.workflow.invalid.unreachable"));
        return true;
      }
      ended = step(p, list.get(i));
    }
    return ended;
  }

  private boolean step(String path, JsonNode s) {
    if (!s.isObject()) {
      invalid(path, "step");
      return false;
    }
    String id = text(s.path("id"));
    if (at != null && at.equals(id)) {
      snapshot();
    }
    if (id == null) {
      required(path + ".id");
    } else if (!ID.matcher(id).matches()) {
      problem(path + ".id", "INVALID_ID", Msg.of("server.workflow.invalid.id", id));
    } else if (!ids.add(id)) {
      problem(path + ".id", "DUPLICATE_ID", Msg.of("server.workflow.invalid.duplicateId", id));
    }
    String type = text(s.path("type"));
    if (type == null) {
      required(path + ".type");
      return false;
    }
    switch (type) {
      case "action" -> action(path, id, s);
      case "if" -> {
        return ifStep(path, id, s);
      }
      case "end" -> {
        String state = defaulted(s.path("state"), "completed");
        if (!END_STATES.contains(state)) {
          invalid(path + ".state", state);
        }
        code.add(new End(id, state));
        return true;
      }
      case "user_task" -> userTask(path, id, s);
      case "approval" -> approval(path, id, s);
      case "go_to_stage" -> {
        String stage = text(s.path("stage"));
        int target = stageTarget(path + ".stage", stage);
        if (stage == null) {
          required(path + ".stage");
        }
        code.add(new GoTo(id, stage, target));
        return true;
      }
      default -> invalid(path + ".type", type);
    }
    return false;
  }

  // ------------------------------------------------------------------ 사람 (M8.4c)

  private void userTask(String path, String id, JsonNode s) {
    String label = text(s.path("label"));
    if (label == null) {
      required(path + ".label");
    }
    JsonNode assignee = s.path("assignee");
    assignee(path + ".assignee", assignee, true);
    String completeWhen = text(s.path("complete_when"));
    if (completeWhen != null) {
      needsTable(path + ".complete_when");
      condition(path + ".complete_when", completeWhen, table);
    }
    if (id != null) {
      outputs.put(id, TASK_OUTPUTS);
      kinds.put(id, "user_task");
    }
    // 결과 값에서는 이 작업의 출력을 쓸 수 있다
    JsonNode list = s.path("outcomes");
    List<Outcome> outcomes = new ArrayList<>();
    if (!list.isArray() || list.isEmpty()) {
      required(path + ".outcomes");
    } else {
      Set<String> seen = new HashSet<>();
      for (int i = 0; i < list.size(); i++) {
        Outcome o = outcome(path + ".outcomes[" + i + "]", list.get(i), seen);
        if (o != null) {
          outcomes.add(o);
        }
      }
    }
    code.add(new UserTask(id, label == null ? id : label, assignee, outcomes, completeWhen));
  }

  private Outcome outcome(String path, JsonNode o, Set<String> seen) {
    if (!o.isObject()) {
      invalid(path, "outcome");
      return null;
    }
    String id = text(o.path("id"));
    if (id == null) {
      required(path + ".id");
    } else if (!ID.matcher(id).matches() || "condition".equals(id)) {
      problem(path + ".id", "INVALID_ID", Msg.of("server.workflow.invalid.id", id));
    } else if (!seen.add(id)) {
      problem(path + ".id", "DUPLICATE_ID", Msg.of("server.workflow.invalid.duplicateId", id));
    }
    String label = text(o.path("label"));
    if (label == null) {
      required(path + ".label");
    }
    List<String> mandatory = strings(path + ".mandatory_fields", o.path("mandatory_fields"));
    if (!mandatory.isEmpty()) {
      needsTable(path + ".mandatory_fields");
    }
    for (int i = 0; i < mandatory.size(); i++) {
      field(path + ".mandatory_fields[" + i + "]", table, mandatory.get(i));
    }
    JsonNode values = resultValues(path, o);
    int target = NEXT;
    String stage = text(o.path("go_to_stage"));
    if (stage != null) {
      target = stageTarget(path + ".go_to_stage", stage);
    }
    boolean assignToMe = o.path("assign_to_me").asBoolean();
    if (assignToMe) {
      needsTable(path + ".assign_to_me");
      if (table != null) {
        FieldMeta f = table.activeField("assigned_to").orElse(null);
        if (f == null || !"sys_user".equals(f.reference())) {
          problem(
              path + ".assign_to_me",
              "UNKNOWN_FIELD",
              Msg.of("server.workflow.invalid.field", "assigned_to", table.name()));
        }
      }
    }
    List<String> choose = null;
    JsonNode next = o.path("choose_next");
    if (next.isObject()) {
      choose = strings(path + ".choose_next.groups", next.path("groups"));
      for (int i = 0; i < choose.size(); i++) {
        group(path + ".choose_next.groups[" + i + "]", choose.get(i));
      }
    } else if (!next.isMissingNode() && !next.isNull() && !next.isBoolean()) {
      invalid(path + ".choose_next", "choose_next");
    } else if (next.asBoolean()) {
      choose = List.of();
    }
    return new Outcome(
        id == null ? "" : id,
        label == null ? "" : label,
        mandatory,
        o.path("comment_required").asBoolean(),
        values,
        target,
        assignToMe,
        choose);
  }

  private void approval(String path, String id, JsonNode s) {
    needsTable(path);
    String template = text(s.path("template"));
    if (template == null) {
      required(path + ".template");
    } else if (lookup.templates() != null && !lookup.templates().contains(template)) {
      problem(
          path + ".template",
          "UNKNOWN_TEMPLATE",
          Msg.of("server.workflow.invalid.template", template));
    }
    JsonNode chosen = s.path("chosen");
    if (!chosen.isMissingNode() && !chosen.isNull()) {
      if (!chosen.isObject()) {
        invalid(path + ".chosen", "chosen");
      } else {
        for (Map.Entry<String, JsonNode> e : chosen.properties()) {
          String p = path + ".chosen." + e.getKey();
          if (!e.getKey().matches("[1-9][0-9]{0,2}")) {
            invalid(p, e.getKey());
          }
          assignee(p, e.getValue(), false);
        }
      }
    }
    if (id != null) {
      outputs.put(id, APPROVAL_OUTPUTS);
      kinds.put(id, "approval");
    }
    Map<String, ResultStep> results = new HashMap<>();
    for (String r : APPROVAL_RESULTS) {
      JsonNode n = s.path("on_" + r);
      if (n.isMissingNode() || n.isNull()) {
        continue;
      }
      String p = path + ".on_" + r;
      if (!n.isObject()) {
        invalid(p, "on_" + r);
        continue;
      }
      String stage = text(n.path("go_to_stage"));
      int target = stage == null ? NEXT : stageTarget(p + ".go_to_stage", stage);
      results.put(r, new ResultStep(resultValues(p, n), target));
    }
    code.add(new Approval(id, template, chosen.isObject() ? chosen : null, results));
  }

  /** 결과의 {@code values}: 대상 레코드의 필드 */
  private JsonNode resultValues(String path, JsonNode o) {
    JsonNode values = o.path("values");
    if (values.isMissingNode() || values.isNull()) {
      return null;
    }
    if (!values.isObject()) {
      invalid(path + ".values", "values");
      return null;
    }
    if (values.isEmpty()) {
      return null;
    }
    recordValues(path + ".values", values);
    return values;
  }

  /** 대상 레코드에 저장할 값 */
  private void recordValues(String path, JsonNode values) {
    needsTable(path);
    references(path, values);
    for (String f : values.propertyNames()) {
      field(path + "." + f, table, f);
    }
  }

  /** 담당자 지정 (P-13 §6.3). 작업은 예비 그룹 필수, 결재자는 사용자로 풀리는 방식만 */
  private void assignee(String path, JsonNode a, boolean task) {
    if (!a.isObject()) {
      required(path);
      return;
    }
    String type = text(a.path("type"));
    String value = text(a.path("value"));
    if (type == null) {
      required(path + ".type");
    } else if (!ASSIGNEE_TYPES.contains(type)
        || (!task && Set.of("rule", "manual").contains(type))) {
      invalid(path + ".type", type);
    } else {
      switch (type) {
        case "user" -> {
          if (value == null) {
            required(path + ".value");
          } else if (lookup.users() != null && !lookup.users().contains(value)) {
            problem(path + ".value", "UNKNOWN_USER", Msg.of("server.workflow.invalid.user", value));
          }
        }
        case "group" -> {
          if (value == null) {
            required(path + ".value");
          } else {
            group(path + ".value", value);
          }
        }
        case "role" -> {
          if (value == null) {
            required(path + ".value");
          } else if (lookup.roles() != null && !lookup.roles().contains(value)) {
            problem(path + ".value", "UNKNOWN_ROLE", Msg.of("server.workflow.invalid.role", value));
          }
        }
        case "field" -> {
          if (value == null) {
            required(path + ".value");
          } else {
            assigneeField(path + ".value", value);
          }
        }
        case "rule" -> needsTable(path);
        default -> {}
      }
    }
    String pick = defaulted(a.path("pick"), "group");
    if (!PICKS.contains(pick)) {
      invalid(path + ".pick", pick);
    }
    String fallback = text(a.path("fallback_group"));
    if (fallback != null) {
      group(path + ".fallback_group", fallback);
    } else if (task) {
      required(path + ".fallback_group");
    }
  }

  /** {@code assignment_group}, {@code requested_by.manager}: 사용자·그룹을 가리키는 reference */
  private void assigneeField(String path, String value) {
    needsTable(path);
    if (table == null) {
      return;
    }
    String[] parts = value.split("\\.", -1);
    TableMeta t = table;
    FieldMeta f = null;
    for (int i = 0; i < parts.length && i < 2; i++) {
      f = t == null ? null : t.activeField(parts[i]).orElse(null);
      if (f == null || f.reference() == null) {
        f = null;
        break;
      }
      t = lookup.tables().apply(f.reference());
    }
    if (parts.length > 2
        || f == null
        || !Set.of("sys_user", "sys_user_group").contains(f.reference())) {
      problem(path, "UNKNOWN_FIELD", Msg.of("server.workflow.invalid.field", value, table.name()));
    }
  }

  private void group(String path, String name) {
    if (lookup.groups() != null && !lookup.groups().contains(name)) {
      problem(path, "UNKNOWN_GROUP", Msg.of("server.workflow.invalid.group", name));
    }
  }

  /** 앞 단계(지금 단계 포함)의 위치 */
  private int stageTarget(String path, String stage) {
    if (stage == null) {
      return NEXT;
    }
    Integer at = stagePositions.get(stage);
    if (at == null) {
      problem(path, "INVALID_STAGE", Msg.of("server.workflow.invalid.stage", stage));
      return NEXT;
    }
    return at;
  }

  /** 대상 레코드가 있어야 하는 설정 */
  private void needsTable(String path) {
    if (triggerTable() == null && trigger != null) {
      problem(path, "INVALID_REFERENCE", Msg.of("server.workflow.invalid.reference", "record"));
    }
  }

  private void action(String path, String id, JsonNode s) {
    String name = text(s.path("action"));
    if (name == null) {
      required(path + ".action");
      return;
    }
    if (!ACTIONS.containsKey(name)) {
      invalid(path + ".action", name);
      return;
    }
    JsonNode inputs = s.path("inputs");
    if (!inputs.isMissingNode() && !inputs.isNull() && !inputs.isObject()) {
      invalid(path + ".inputs", "inputs");
      return;
    }
    String in = path + ".inputs";
    references(in, inputs);
    String tableName = text(inputs.path("table"));
    TableMeta target = null;
    switch (name) {
      case "lookup_record", "lookup_records", "create_record" -> {
        if (tableName == null) {
          required(in + ".table");
        } else {
          target = literalTable(in + ".table", tableName);
        }
        if ("lookup_records".equals(name) && inputs.has("limit")) {
          int limit = inputs.path("limit").asInt(0);
          if (limit < 1 || limit > LOOKUP_MAX) {
            invalid(in + ".limit", text(inputs.path("limit")));
          }
        }
        String query = text(inputs.path("query"));
        if (query != null && !query.contains("{{")) {
          condition(in + ".query", query, target);
        }
      }
      default -> {
        // update_record·delete_record: 비우면 대상 레코드
        if (tableName == null) {
          if (table == null && lookup.tables() != null) {
            required(in + ".table");
          }
          target = table;
          if (text(inputs.path("sys_id")) != null) {
            required(in + ".table");
          }
        } else {
          target = literalTable(in + ".table", tableName);
          if (text(inputs.path("sys_id")) == null && !tableName.equals(triggerTable())) {
            required(in + ".sys_id");
          }
        }
      }
    }
    if (!"delete_record".equals(name) && !name.startsWith("lookup")) {
      JsonNode values = inputs.path("values");
      if (!values.isObject() || values.isEmpty()) {
        required(in + ".values");
      } else if (target != null) {
        for (String f : values.propertyNames()) {
          field(in + ".values." + f, target, f);
        }
      }
    }
    if (id != null) {
      outputs.put(id, ACTIONS.get(name));
      kinds.put(id, name);
      if ("lookup_record".equals(name) && tableName != null && !tableName.contains("{{")) {
        lookupTables.put(id, tableName);
      }
    }
    code.add(new Action(id, name, inputs, s.path("run_as_system").asBoolean()));
  }

  private boolean ifStep(String path, String id, JsonNode s) {
    JsonNode list = s.path("branches");
    if (!list.isArray() || list.isEmpty()) {
      required(path + ".branches");
      return false;
    }
    int at = code.size();
    code.add(null); // 가지 위치를 안 뒤에 채운다
    List<Integer> jumps = new ArrayList<>();
    List<Branch> branches = new ArrayList<>();
    if (id != null) {
      outputs.put(id, Set.of("branch"));
      kinds.put(id, "if");
    }
    boolean allEnd = true;
    // 가지끼리는 서로의 출력을 쓸 수 없다. 각 가지는 if 앞의 값에서 시작하고, if 뒤에는 모든 가지의 출력을 합친다
    Scope before = scope();
    Scope after = scope();
    for (int i = 0; i < list.size(); i++) {
      before.restore(this);
      JsonNode b = list.get(i);
      String p = path + ".branches[" + i + "]";
      String match = defaulted(b.path("match"), "all");
      if (!Set.of("all", "any").contains(match)) {
        invalid(p + ".match", match);
      }
      String recordCondition = text(b.path("record_condition"));
      List<Comparison> comparisons = new ArrayList<>();
      JsonNode conds = b.path("conditions");
      if (recordCondition != null) {
        if (table == null && lookup.tables() != null) {
          problem(
              p + ".record_condition",
              "INVALID_REFERENCE",
              Msg.of("server.workflow.invalid.reference", "record"));
        }
        references(p + ".record_condition", b.path("record_condition"));
        if (!recordCondition.contains("{{")) {
          condition(p + ".record_condition", recordCondition, table);
        }
      } else if (!conds.isArray() || conds.isEmpty()) {
        required(p + ".conditions");
      } else {
        for (int j = 0; j < conds.size(); j++) {
          JsonNode c = conds.get(j);
          String cp = p + ".conditions[" + j + "]";
          String op = text(c.path("operator"));
          if (op == null) {
            required(cp + ".operator");
          } else if (!OPERATORS.contains(op)) {
            invalid(cp + ".operator", op);
          }
          references(cp, c);
          comparisons.add(new Comparison(text(c.path("value")), op, text(c.path("compare"))));
        }
      }
      int target = code.size();
      allEnd &= steps(p + ".steps", b.path("steps"));
      after.add(scope());
      jumps.add(code.size());
      code.add(null);
      branches.add(new Branch(match, comparisons, recordCondition, target));
    }
    int elseTarget = code.size();
    JsonNode otherwise = s.path("else");
    before.restore(this);
    allEnd &= steps(path + ".else", otherwise) && otherwise.isArray() && !otherwise.isEmpty();
    after.add(scope());
    after.restore(this);
    int end = code.size();
    for (int j : jumps) {
      code.set(j, new Jump(end));
    }
    code.set(at, new If(id, branches, elseTarget));
    return allEnd;
  }

  /** 지금 위치에서 쓸 수 있는 스텝 출력 (if 가지마다 따로 둔다) */
  private record Scope(
      Map<String, Set<String>> outputs,
      Map<String, String> kinds,
      Map<String, String> lookupTables) {

    void add(Scope other) {
      outputs.putAll(other.outputs);
      kinds.putAll(other.kinds);
      lookupTables.putAll(other.lookupTables);
    }

    void restore(WorkflowCompiler c) {
      c.outputs.clear();
      c.outputs.putAll(outputs);
      c.kinds.clear();
      c.kinds.putAll(kinds);
      c.lookupTables.clear();
      c.lookupTables.putAll(lookupTables);
    }
  }

  private Scope scope() {
    return new Scope(
        new HashMap<>(outputs), new java.util.LinkedHashMap<>(kinds), new HashMap<>(lookupTables));
  }

  // ------------------------------------------------------------------ 값

  /** 노드 안의 모든 문자열에서 {{…}}가 지금 위치에서 쓸 수 있는 값인지 */
  private void references(String path, JsonNode node) {
    if (node.isString()) {
      Matcher m = PLACEHOLDER.matcher(node.asString());
      while (m.find()) {
        reference(path, m.group(1));
      }
    } else if (node.isObject()) {
      for (Map.Entry<String, JsonNode> e : node.properties()) {
        references(path + "." + e.getKey(), e.getValue());
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        references(path + "[" + i + "]", node.get(i));
      }
    }
  }

  private void reference(String path, String expr) {
    String[] parts = expr.split("\\.", -1);
    boolean ok =
        switch (parts[0]) {
          case "record" -> parts.length == 2 && recordField(path, parts[1]);
          case "trigger" ->
              parts.length == 3
                  && (parts[1].equals("record")
                      || (parts[1].equals("previous") && triggerIs(Trigger::onUpdate)))
                  && triggerIs(Trigger::onRecord)
                  && recordField(path, parts[2]);
          case "variables" -> parts.length == 2 && variables.contains(parts[1]);
          case "run" -> parts.length == 2 && RUN_VALUES.contains(parts[1]);
          case "steps" ->
              parts.length >= 3
                  && outputs.containsKey(parts[1])
                  && outputs.get(parts[1]).contains(parts[2])
                  && (parts.length == 3 || ("values".equals(parts[2]) && parts.length == 4));
          default -> false;
        };
    if (!ok) {
      problem(path, "INVALID_REFERENCE", Msg.of("server.workflow.invalid.reference", expr));
    }
  }

  /** {@code record.x}: 대상 테이블에 있는 일반 필드만 (딕셔너리가 없으면 테이블이 있는지만) */
  private boolean recordField(String path, String element) {
    if (trigger == null || trigger.table() == null) {
      return false;
    }
    if (table == null) {
      return lookup.tables() == null;
    }
    FieldMeta f = table.activeField(element).orElse(null);
    if (f == null || !f.type().hasColumn()) {
      return false;
    }
    if (f.type().isSecret()) {
      problem(path, "SECRET_FIELD", Msg.of("server.workflow.invalid.secretField", element));
    }
    return true;
  }

  private boolean triggerIs(java.util.function.Predicate<Trigger> test) {
    return trigger != null && test.test(trigger);
  }

  private String triggerTable() {
    return trigger == null ? null : trigger.table();
  }

  // ------------------------------------------------------------------ 딕셔너리

  private TableMeta table(String path, String name) {
    if (lookup.tables() == null) {
      return null;
    }
    TableMeta t = lookup.tables().apply(name);
    if (t == null) {
      problem(path, "UNKNOWN_TABLE", Msg.of("server.workflow.invalid.table", name));
    }
    return t;
  }

  /** 액션의 테이블 이름에는 값을 넣을 수 없다 (검사·권한을 게시 전에 알 수 있도록) */
  private TableMeta literalTable(String path, String name) {
    if (name.contains("{{")) {
      invalid(path, name);
      return null;
    }
    return table(path, name);
  }

  private void field(String path, TableMeta t, String element) {
    if (t == null) {
      return;
    }
    FieldMeta f = t.activeField(element).orElse(null);
    if (f == null || !f.type().hasColumn()) {
      problem(path, "UNKNOWN_FIELD", Msg.of("server.workflow.invalid.field", element, t.name()));
    } else if (f.type().isSecret()) {
      problem(path, "SECRET_FIELD", Msg.of("server.workflow.invalid.secretField", element));
    }
  }

  private void condition(String path, String condition, TableMeta t) {
    EncodedQuery q;
    try {
      q = EncodedQuery.parse(condition);
    } catch (ApiException e) {
      problem(path, "INVALID_CONDITION", Msg.of("server.workflow.invalid.condition", condition));
      return;
    }
    if (t == null) {
      return;
    }
    for (String p : q.fieldPaths()) {
      String first = p.contains(".") ? p.substring(0, p.indexOf('.')) : p;
      if (t.field(first).isEmpty()) {
        problem(path, "UNKNOWN_FIELD", Msg.of("server.workflow.invalid.field", first, t.name()));
      }
    }
  }

  // ------------------------------------------------------------------ 도움

  private List<String> strings(String path, JsonNode list) {
    List<String> out = new ArrayList<>();
    if (list.isMissingNode() || list.isNull()) {
      return out;
    }
    if (!list.isArray()) {
      invalid(path, path);
      return out;
    }
    for (JsonNode n : list) {
      String v = text(n);
      if (v != null) {
        out.add(v);
      }
    }
    return out;
  }

  private void required(String path) {
    problem(path, "REQUIRED", Msg.of("server.workflow.invalid.required", path));
  }

  private void invalid(String path, String value) {
    problem(path, "INVALID_VALUE", Msg.of("server.workflow.invalid.value", value));
  }

  private void problem(String path, String code, Msg message) {
    problems.add(new Problem(path, code, message));
  }

  private static String defaulted(JsonNode n, String fallback) {
    String v = text(n);
    return v == null ? fallback : v;
  }

  /** 값 노드의 문자열. 없거나 비었으면 null, 객체·배열은 JSON */
  static String text(JsonNode n) {
    if (n == null || n.isMissingNode() || n.isNull()) {
      return null;
    }
    String v = n.isValueNode() ? n.asString() : n.toString();
    return v.isBlank() ? null : v;
  }
}
