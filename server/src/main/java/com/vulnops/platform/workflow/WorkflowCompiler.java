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
import com.vulnops.platform.workflow.Program.ErrorPolicy;
import com.vulnops.platform.workflow.Program.ForEach;
import com.vulnops.platform.workflow.Program.GoTo;
import com.vulnops.platform.workflow.Program.If;
import com.vulnops.platform.workflow.Program.Instruction;
import com.vulnops.platform.workflow.Program.Jump;
import com.vulnops.platform.workflow.Program.Loop;
import com.vulnops.platform.workflow.Program.Outcome;
import com.vulnops.platform.workflow.Program.ResultStep;
import com.vulnops.platform.workflow.Program.Stage;
import com.vulnops.platform.workflow.Program.Trigger;
import com.vulnops.platform.workflow.Program.TryEnd;
import com.vulnops.platform.workflow.Program.TryStart;
import com.vulnops.platform.workflow.Program.UntilCheck;
import com.vulnops.platform.workflow.Program.UntilStart;
import com.vulnops.platform.workflow.Program.UserTask;
import com.vulnops.platform.workflow.Program.Variable;
import com.vulnops.platform.workflow.Program.Wait;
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
import tools.jackson.databind.node.ObjectNode;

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
  /**
   * @param notifications 호출형 알림 이름 (null이면 검사하지 않는다)
   * @param events 등록된 이벤트 이름 (null이면 검사하지 않는다)
   * @param calendars 업무 시간표 이름 (null이면 검사하지 않는다)
   * @param slas 활성 SLA 정의 (null이면 검사하지 않는다)
   * @param restMethods {@code 메시지#함수} → HTTP 메서드 (null이면 검사하지 않는다)
   */
  record Lookup(
      Function<String, TableMeta> tables,
      Set<String> roles,
      Set<String> groups,
      Set<String> users,
      Set<String> templates,
      Set<String> notifications,
      Set<String> events,
      Map<String, String> restMethods,
      Map<String, SubflowInfo> subflows,
      Map<String, ActionInfo> actions,
      Map<String, SlaInfo> slas,
      Set<String> calendars) {

    Lookup(
        Function<String, TableMeta> tables,
        Set<String> roles,
        Set<String> groups,
        Set<String> users,
        Set<String> templates,
        Set<String> notifications,
        Set<String> events,
        Map<String, String> restMethods,
        Map<String, SubflowInfo> subflows,
        Map<String, ActionInfo> actions) {
      this(
          tables,
          roles,
          groups,
          users,
          templates,
          notifications,
          events,
          restMethods,
          subflows,
          actions,
          null,
          null);
    }

    static final Lookup NONE = new Lookup(null, null, null, null, null);

    Lookup(
        Function<String, TableMeta> tables,
        Set<String> roles,
        Set<String> groups,
        Set<String> users,
        Set<String> templates,
        Set<String> notifications,
        Set<String> events,
        Map<String, String> restMethods,
        Map<String, SubflowInfo> subflows) {
      this(
          tables,
          roles,
          groups,
          users,
          templates,
          notifications,
          events,
          restMethods,
          subflows,
          null);
    }

    Lookup(
        Function<String, TableMeta> tables,
        Set<String> roles,
        Set<String> groups,
        Set<String> users,
        Set<String> templates,
        Set<String> notifications,
        Set<String> events,
        Map<String, String> restMethods) {
      this(tables, roles, groups, users, templates, notifications, events, restMethods, null);
    }

    Lookup(Function<String, TableMeta> tables, Set<String> roles) {
      this(tables, roles, null, null, null);
    }

    Lookup(
        Function<String, TableMeta> tables,
        Set<String> roles,
        Set<String> groups,
        Set<String> users,
        Set<String> templates) {
      this(tables, roles, groups, users, templates, null, null, null, null);
    }
  }

  /** SLA 트리거가 고를 수 있는 정의와 기준점 (M8.5c-1) */
  record SlaInfo(String table, Set<Integer> checkpoints) {}

  /**
   * 부를 수 있는 하위 워크플로우 (트리거 {@code subflow}, 게시·활성)
   *
   * @param table 대상 테이블 (없으면 레코드 없이 실행)
   */
  record SubflowInfo(String table, List<Variable> inputs, List<String> outputs) {}

  /**
   * 부를 수 있는 사용자 정의 액션 (게시·활성, M8.4d-4a)
   *
   * @param version 지금 게시한 버전 번호 (워크플로우를 게시할 때 고정한다)
   * @param defaulted 기본값이 있는 입력 (필수여도 비울 수 있다)
   */
  record ActionInfo(
      int version, List<Variable> inputs, Set<String> defaulted, List<Value> outputs) {}

  /** 사용자 정의 액션 안에서 쓸 수 없는 스텝: 사람·결재·단계·종료·기다림·자식 실행 */
  static final Set<String> ACTION_FORBIDDEN_STEPS =
      Set.of(
          "user_task",
          "approval",
          "go_to_stage",
          "end",
          "wait",
          "parallel",
          "subflow",
          "sub_tasks",
          "custom_action");

  /** 되돌아가기 상한 (P-13 §5) */
  static final int MAX_RETURNS = 10;

  static final Set<String> ASSIGNEE_TYPES =
      Set.of("user", "group", "field", "role", "rule", "manual", "value");
  static final Set<String> PICKS = Set.of("group", "least_busy");
  static final Set<String> APPROVAL_RESULTS = Set.of("approved", "rejected", "withdrawn");

  static final Set<String> TASK_OUTPUTS =
      Set.of("outcome", "completed_by", "comments", "assigned_to", "assignment_group");
  static final Set<String> APPROVAL_OUTPUTS =
      Set.of("result", "request", "last_approver", "comments");

  static final int LOOKUP_MAX = 500;

  /** 이벤트 트리거의 {@code trigger.event.*} */
  static final List<String> EVENT_VALUES = List.of("name", "parm1", "parm2");

  /** SLA 트리거의 {@code trigger.sla.*} → 타입 */
  static final Map<String, String> SLA_VALUES =
      Map.of("name", "string", "due", "date_time", "percent", "integer", "breached", "boolean");

  static final Set<String> FREQUENCIES = Set.of("on_match", "on_change", "first_only", "every");
  static final Set<String> IF_RUNNING = Set.of("skip", "restart", "parallel");
  static final Set<String> SOURCES = Set.of("all", "ui", "api");
  static final Set<String> VARIABLE_TYPES = Set.of("string", "integer", "boolean", "reference");
  static final Set<String> OPERATORS =
      Set.of("=", "!=", ">", ">=", "<", "<=", "empty", "not_empty", "contains");
  static final Set<String> END_STATES = Set.of("completed", "cancelled");

  /** 기본 액션과 출력 (M8.4a 레코드 액션, M8.4d-1 스크립트·REST·알림·이벤트·변수·로그·담당자). 스크립트의 출력은 정의가 정한다 */
  static final Map<String, Set<String>> ACTIONS =
      Map.ofEntries(
          Map.entry("lookup_record", Set.of("found", "sys_id", "values")),
          Map.entry("lookup_records", Set.of("count", "sys_ids")),
          Map.entry("create_record", Set.of("sys_id")),
          Map.entry("update_record", Set.of("sys_id")),
          Map.entry("delete_record", Set.of("sys_id")),
          Map.entry("script", Set.of()),
          Map.entry("rest", Set.of("status", "body", "values")),
          Map.entry("send_notification", Set.of("sent", "emails")),
          Map.entry("fire_event", Set.of("fired")),
          Map.entry("set_variable", Set.of()),
          Map.entry("log", Set.of()),
          Map.entry("assign", Set.of("assigned_to", "assignment_group")));

  static final Set<String> LOG_LEVELS = Set.of("info", "warn", "error");

  /** 스크립트 스텝 시간 제한 (초, P-13 §7.1) */
  static final int SCRIPT_TIMEOUT = 10;

  static final int SCRIPT_TIMEOUT_MAX = 60;

  /** 재시도 (P-13 §7.3) */
  static final int MAX_ATTEMPTS = 5;

  static final int MIN_INTERVAL = 10;
  static final int MAX_INTERVAL = 3600;

  /** 다시 보내면 결과가 달라질 수 있는 메서드: "다시 보내도 안전함"을 켜야 재시도한다 */
  static final Set<String> UNSAFE_METHODS = Set.of("POST", "PATCH");

  static final Set<String> RUN_VALUES =
      Set.of("sys_id", "started_by", "started_on", "table_name", "document");

  static final Pattern ID = Pattern.compile("^[a-z][a-z0-9_]{0,99}$");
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

  /** 출력을 정의가 정하는 스텝(스크립트·REST·try 등) id → 출력 (값 목록의 타입) */
  private final Map<String, List<Value>> typedOutputs = new HashMap<>();

  /** 지금 try 블록 안인지 (단계 이동은 try 밖에서만) */
  private int tryDepth;

  /** 지금 반복(for_each·until) 안인지 (단계 이동은 반복 밖에서만) */
  private int loopDepth;

  /** 지금 parallel 갈래 안인지 (단계 이동·종료는 갈래 밖에서만) */
  private int branchDepth;

  /** 출력 이름을 모르는 스텝 (게시한 정의를 다시 읽을 때의 subflow: 게시 때 이미 확인했다) */
  private final Set<String> openOutputs = new HashSet<>();

  /** subflow 트리거의 출력 변수 (변수를 읽은 뒤 확인한다) */
  private List<String> triggerOutputs = List.of();

  /** wait 방식 (M8.4d-2) */
  static final Set<String> WAIT_MODES = Set.of("duration", "field", "condition", "event");

  /** 기다리는 최대 시간 (30일) */
  static final int MAX_WAIT_SECONDS = 30 * 24 * 3600;

  /** 사용자 정의 액션의 정의를 읽는 중 ({@code inputs.x}만, 레코드·단계 없음) */
  private boolean actionMode;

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
      Map<String, String> lookupTables,
      Map<String, List<Value>> typedOutputs) {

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
      if (trigger != null && Program.EVENT.equals(trigger.type())) {
        for (String f : EVENT_VALUES) {
          out.add(new Value("trigger.event." + f, "string", null, null));
        }
      }
      if (trigger != null && Program.SLA.equals(trigger.type())) {
        for (String f : List.of("name", "due", "percent", "breached")) {
          out.add(new Value("trigger.sla." + f, SLA_VALUES.get(f), null, null));
        }
      }
      // 사용자 정의 액션의 입력은 inputs.x (M8.4d-4)
      String root =
          trigger != null && Program.ACTION.equals(trigger.type()) ? "inputs." : "variables.";
      for (Variable v : variables) {
        out.add(new Value(root + v.name(), v.type(), v.name(), null));
      }
      out.add(new Value("run.sys_id", "string", null, null));
      out.add(new Value("run.started_by", "reference", null, "sys_user"));
      out.add(new Value("run.started_on", "date_time", null, null));
      out.add(new Value("run.table_name", "string", null, null));
      out.add(new Value("run.document", "string", null, null));
      for (Map.Entry<String, String> e : steps.entrySet()) {
        String p = "steps." + e.getKey() + ".";
        List<Value> typed = typedOutputs.get(e.getKey());
        if (typed != null) {
          typed.forEach(v -> out.add(new Value(p + v.path(), v.type(), v.label(), v.reference())));
          continue;
        }
        switch (e.getValue()) {
          case "if" -> out.add(new Value(p + "branch", "string", null, null));
          case "lookup_record", "lookup_records" ->
              recordActionValues(out, p, e.getValue(), lookupTables.get(e.getKey()), lookup);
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

    /** 레코드 액션의 출력 */
    static void recordActionValues(
        List<Value> out, String p, String action, String table, Lookup lookup) {
      switch (action) {
        case "lookup_record" -> {
          out.add(new Value(p + "found", "boolean", null, null));
          out.add(new Value(p + "sys_id", "reference", null, table));
          TableMeta meta =
              table == null || lookup.tables() == null ? null : lookup.tables().apply(table);
          fields(out, p + "values", meta);
        }
        case "lookup_records" -> {
          out.add(new Value(p + "count", "integer", null, null));
          out.add(new Value(p + "sys_ids", "list", null, null));
        }
        default -> out.add(new Value(p + "sys_id", "string", null, null));
      }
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

  /** 사용자 정의 액션 정의에서 스텝 {@code step} 앞(없으면 끝, 출력 값)에서 쓸 수 있는 값 */
  static List<Value> actionValues(JsonNode definition, Lookup lookup, String step) {
    WorkflowCompiler c = new WorkflowCompiler(lookup);
    c.actionMode = true;
    c.at = step;
    c.trigger = Program.ACTION_TRIGGER;
    if (definition != null && definition.isObject()) {
      c.variables("inputs", definition.path("inputs"));
      c.steps("steps", definition.path("steps"));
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
              Map.copyOf(lookupTables),
              Map.copyOf(typedOutputs));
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
    for (int i = 0; i < c.triggerOutputs.size(); i++) {
      if (!c.variables.contains(c.triggerOutputs.get(i))) {
        c.problem(
            "trigger.outputs[" + i + "]",
            "INVALID_REFERENCE",
            Msg.of("server.workflow.invalid.reference", "variables." + c.triggerOutputs.get(i)));
      }
    }
    List<String> protectedFields = c.protectedFields(definition.path("protected_fields"));
    c.stages(definition.path("stages"));
    Program program =
        c.trigger == null ? null : new Program(c.trigger, vars, c.code, protectedFields);
    return new Result(c.problems.isEmpty() ? program : null, List.copyOf(c.problems));
  }

  // ------------------------------------------------------------------ 사용자 정의 액션 (M8.4d-4a)

  /**
   * 사용자 정의 액션 정의: {@code {inputs: [{name, label, type, mandatory, default, choices}], steps,
   * outputs: [{name, label, type, value}]}}. 스텝은 기본 액션과 흐름 제어만 쓰고 값은 {@code inputs.x}와 앞 스텝 출력만 쓴다
   */
  static Result compileAction(JsonNode definition, Lookup lookup) {
    WorkflowCompiler c = new WorkflowCompiler(lookup);
    c.actionMode = true;
    if (definition == null || !definition.isObject()) {
      c.problem("", "INVALID_DEFINITION", Msg.of("server.workflow.invalid.json"));
      return new Result(null, c.problems);
    }
    c.trigger = Program.ACTION_TRIGGER;
    List<Variable> inputs = c.variables("inputs", definition.path("inputs"));
    c.inputExtras(definition.path("inputs"));
    c.steps("steps", definition.path("steps"));
    c.code.add(new Program.ActionEnd(c.actionOutputs(definition.path("outputs"))));
    Program program = new Program(c.trigger, inputs, c.code, List.of());
    return new Result(c.problems.isEmpty() ? program : null, List.copyOf(c.problems));
  }

  /** 실행용: 이미 게시한 액션 정의 */
  static Program loadAction(JsonNode definition) {
    Result r = compileAction(definition, Lookup.NONE);
    if (!r.ok()) {
      throw new IllegalStateException(
          "Published workflow action definition is not valid: " + r.problems());
    }
    return r.program();
  }

  /** 게시한 액션 정의의 입력·출력 (부르는 쪽의 검사·값 선택기) */
  static ActionInfo actionInfo(JsonNode definition, int version) {
    List<Variable> inputs = new ArrayList<>();
    Set<String> defaulted = new HashSet<>();
    for (JsonNode i : definition.path("inputs")) {
      String name = text(i.path("name"));
      if (name == null) {
        continue;
      }
      inputs.add(
          new Variable(name, defaulted(i.path("type"), "string"), i.path("mandatory").asBoolean()));
      if (!i.path("default").isMissingNode() && !i.path("default").isNull()) {
        defaulted.add(name);
      }
    }
    List<Value> outputs = new ArrayList<>();
    for (JsonNode o : definition.path("outputs")) {
      String name = text(o.path("name"));
      if (name != null) {
        outputs.add(
            new Value(name, defaulted(o.path("type"), "string"), text(o.path("label")), null));
      }
    }
    return new ActionInfo(
        version, List.copyOf(inputs), Set.copyOf(defaulted), List.copyOf(outputs));
  }

  /** 입력의 라벨·기본값·선택값 */
  private void inputExtras(JsonNode list) {
    if (!list.isArray()) {
      return;
    }
    for (int i = 0; i < list.size(); i++) {
      JsonNode v = list.get(i);
      String path = "inputs[" + i + "]";
      JsonNode def = v.path("default");
      if (!def.isMissingNode() && !def.isNull() && !def.isValueNode()) {
        invalid(path + ".default", "default");
      }
      JsonNode choices = v.path("choices");
      if (choices.isMissingNode() || choices.isNull()) {
        continue;
      }
      List<String> values = strings(path + ".choices", choices);
      if (!def.isMissingNode() && !def.isNull() && !values.contains(def.asString())) {
        invalid(path + ".default", def.asString());
      }
    }
  }

  /** 액션 출력: 이름 → 값 (정의 끝에서 쓸 수 있는 값) */
  private ObjectNode actionOutputs(JsonNode list) {
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    if (list.isMissingNode() || list.isNull()) {
      return out;
    }
    if (!list.isArray()) {
      invalid("outputs", "outputs");
      return out;
    }
    for (int i = 0; i < list.size(); i++) {
      JsonNode o = list.get(i);
      String path = "outputs[" + i + "]";
      String name = text(o.path("name"));
      if (name == null) {
        required(path + ".name");
      } else if (!ID.matcher(name).matches()) {
        problem(path + ".name", "INVALID_ID", Msg.of("server.workflow.invalid.id", name));
      } else if (out.has(name)) {
        problem(
            path + ".name", "DUPLICATE_ID", Msg.of("server.workflow.invalid.duplicateId", name));
      }
      String type = defaulted(o.path("type"), "string");
      if (!VARIABLE_TYPES.contains(type)) {
        invalid(path + ".type", type);
      }
      JsonNode value = o.path("value");
      if (!value.isString() || value.asString().isBlank()) {
        required(path + ".value");
      } else {
        references(path + ".value", value);
      }
      if (name != null) {
        out.set(name, value.isString() ? value : WorkflowValues.JSON.nullNode());
      }
    }
    return out;
  }

  /** {@code custom_action}: 게시한 사용자 정의 액션 부르기. 게시한 워크플로우는 액션 버전 번호를 담고 있다 */
  private void customAction(String path, String id, JsonNode s) {
    String name = text(s.path("action"));
    JsonNode inputs = s.path("inputs");
    if (!inputs.isMissingNode() && !inputs.isNull() && !inputs.isObject()) {
      invalid(path + ".inputs", "inputs");
    }
    references(path + ".inputs", inputs);
    ActionInfo info = null;
    int version = s.path("version").isIntegralNumber() ? s.path("version").asInt() : 0;
    if (name == null) {
      required(path + ".action");
    } else if (lookup.actions() != null) {
      info = lookup.actions().get(name);
      if (info == null) {
        problem(path + ".action", "UNKNOWN_ACTION", Msg.of("server.workflow.invalid.action", name));
      } else {
        version = info.version();
      }
    } else if (version < 1) {
      required(path + ".version");
    }
    if (info != null) {
      Set<String> declaredNames = new HashSet<>();
      for (Variable v : info.inputs()) {
        declaredNames.add(v.name());
        if (v.mandatory()
            && !info.defaulted().contains(v.name())
            && text(inputs.path(v.name())) == null) {
          required(path + ".inputs." + v.name());
        }
      }
      for (Map.Entry<String, JsonNode> e :
          inputs.isObject() ? inputs.properties() : Set.<Map.Entry<String, JsonNode>>of()) {
        if (!declaredNames.contains(e.getKey())) {
          invalid(path + ".inputs." + e.getKey(), e.getKey());
        }
      }
    }
    if (id != null) {
      List<Value> typed = info == null ? List.of() : info.outputs();
      outputs.put(id, typed.stream().map(Value::path).collect(java.util.stream.Collectors.toSet()));
      kinds.put(id, "custom_action");
      typedOutputs.put(id, typed);
      if (lookup.actions() == null) {
        openOutputs.add(id);
      }
    }
    code.add(
        new Program.CallAction(
            id,
            name,
            version,
            inputs.isObject() ? inputs : WorkflowValues.JSON.createObjectNode()));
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
            || Program.MANUAL.equals(type)
            || Program.SLA.equals(type);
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
    Map<String, Object> schedule = null;
    if (Program.SCHEDULED.equals(type)) {
      schedule = schedule(path + ".schedule", t.path("schedule"));
    }
    String event = text(t.path("event"));
    if (Program.EVENT.equals(type)) {
      if (event == null) {
        required(path + ".event");
      } else if (lookup.events() != null && !lookup.events().contains(event)) {
        problem(path + ".event", "UNKNOWN_EVENT", Msg.of("server.workflow.invalid.event", event));
      }
    }
    String sla = text(t.path("sla"));
    int at = t.path("at").isNumber() ? t.path("at").asInt() : 0;
    if (Program.SLA.equals(type)) {
      sla(path, sla, at, tableName);
    }
    List<String> outputs = strings(path + ".outputs", t.path("outputs"));
    if (!outputs.isEmpty() && !Program.SUBFLOW.equals(type)) {
      invalid(path + ".outputs", String.join(",", outputs));
    }
    triggerOutputs = outputs;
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
                roles,
                outputs,
                schedule,
                Program.EVENT.equals(type) ? event : null,
                Program.SLA.equals(type) ? sla : null,
                Program.SLA.equals(type) ? at : 0);
  }

  /** SLA 정의와 기준점. 테이블은 정의의 테이블과 같아야 한다 */
  private void sla(String path, String sla, int at, String tableName) {
    if (at < 1) {
      required(path + ".at");
    }
    if (sla == null) {
      required(path + ".sla");
      return;
    }
    if (lookup.slas() == null) {
      return;
    }
    SlaInfo info = lookup.slas().get(sla);
    if (info == null) {
      problem(path + ".sla", "UNKNOWN_SLA", Msg.of("server.workflow.invalid.sla", sla));
      return;
    }
    if (at >= 1 && !info.checkpoints().contains(at)) {
      problem(
          path + ".at", "UNKNOWN_SLA_THRESHOLD", Msg.of("server.workflow.invalid.slaAt", sla, at));
    }
    if (tableName != null && !tableName.equals(info.table())) {
      problem(
          path + ".table",
          "SLA_TABLE",
          Msg.of("server.workflow.invalid.slaTable", sla, info.table()));
    }
  }

  /** 예약 일정: P-12 예약 작업과 같은 검사 (시간대가 비면 테넌트 시간대) */
  private Map<String, Object> schedule(String path, JsonNode s) {
    if (!s.isObject()) {
      required(path);
      return null;
    }
    Map<String, Object> values = new HashMap<>();
    values.put("schedule", text(s.path("type")));
    for (String f : List.of("run_time", "days_of_week", "run_at", "time_zone")) {
      String v = text(s.path(f));
      if (v != null) {
        values.put(f, v);
      }
    }
    for (String f : List.of("day_of_month", "interval_minutes")) {
      if (s.path(f).isNumber()) {
        values.put(f, s.path(f).asLong());
      } else if (text(s.path(f)) != null) {
        try {
          values.put(f, Long.parseLong(text(s.path(f))));
        } catch (NumberFormatException e) {
          invalid(path + "." + f, text(s.path(f)));
        }
      }
    }
    List<com.vulnops.common.ApiException.FieldError> errors = new ArrayList<>();
    com.vulnops.platform.job.Schedule.parse(values::get, java.time.ZoneOffset.UTC, errors);
    for (com.vulnops.common.ApiException.FieldError e : errors) {
      String field = "schedule".equals(e.field()) ? "type" : e.field();
      problem(path + "." + field, "INVALID_SCHEDULE", e.message());
    }
    return values;
  }

  private List<Variable> variables(JsonNode list) {
    return variables("variables", list);
  }

  /**
   * @param root {@code variables} (워크플로우) 또는 {@code inputs} (사용자 정의 액션)
   */
  private List<Variable> variables(String root, JsonNode list) {
    List<Variable> out = new ArrayList<>();
    if (list.isMissingNode() || list.isNull()) {
      return out;
    }
    if (!list.isArray()) {
      invalid(root, root);
      return out;
    }
    for (int i = 0; i < list.size(); i++) {
      JsonNode v = list.get(i);
      String path = root + "[" + i + "]";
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
    if (actionMode && ACTION_FORBIDDEN_STEPS.contains(type)) {
      problem(path + ".type", "ACTION_STEP", Msg.of("server.workflow.invalid.actionStep", type));
      return false;
    }
    switch (type) {
      case "action" -> action(path, id, s);
      case "custom_action" -> customAction(path, id, s);
      case "if" -> {
        return ifStep(path, id, s);
      }
      case "end" -> {
        if (branchDepth > 0) {
          problem(path, "BRANCH_END", Msg.of("server.workflow.invalid.branchEnd"));
        }
        String state = defaulted(s.path("state"), "completed");
        if (!END_STATES.contains(state)) {
          invalid(path + ".state", state);
        }
        code.add(new End(id, state));
        return true;
      }
      case "user_task" -> userTask(path, id, s);
      case "approval" -> approval(path, id, s);
      case "try" -> {
        return tryStep(path, id, s);
      }
      case "switch" -> {
        return switchStep(path, id, s);
      }
      case "for_each" -> forEach(path, id, s);
      case "until" -> until(path, id, s);
      case "wait" -> waitStep(path, id, s);
      case "parallel" -> parallel(path, id, s);
      case "subflow" -> subflow(path, id, s);
      case "sub_tasks" -> subTasks(path, id, s);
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
    Program.Due due = null;
    if (!s.path("due").isMissingNode() && !s.path("due").isNull()) {
      due = due(path + ".due", s.path("due"));
    }
    code.add(new UserTask(id, label == null ? id : label, assignee, outcomes, completeWhen, due));
  }

  /** 업무 시간표 이름 (비우면 24시간 기준, P-16 §8) */
  private String calendar(String path, JsonNode n) {
    String name = text(n);
    if (name != null && lookup.calendars() != null && !lookup.calendars().contains(name)) {
      problem(path, "UNKNOWN_WORK_CALENDAR", Msg.of("server.workflow.invalid.calendar", name));
    }
    return name;
  }

  /** 작업 기한 (M8.4d-3b) */
  private Program.Due due(String path, JsonNode d) {
    if (!d.isObject()) {
      invalid(path, "due");
      return null;
    }
    Integer hours = null;
    String field = text(d.path("field"));
    if (!d.path("after_hours").isMissingNode() && !d.path("after_hours").isNull()) {
      int h = d.path("after_hours").asInt(-1);
      if (h < 1 || h > 24 * 365) {
        problem(path + ".after_hours", "OUT_OF_RANGE", Msg.of("server.field.range", 24 * 365));
      }
      hours = h;
    }
    if ((hours == null) == (field == null)) {
      required(path + ".after_hours");
    }
    if (field != null) {
      needsTable(path + ".field");
      if (table != null) {
        FieldMeta f = table.activeField(field).orElse(null);
        if (f == null
            || (f.type() != com.vulnops.platform.dictionary.FieldType.DATE_TIME
                && f.type() != com.vulnops.platform.dictionary.FieldType.DATE)) {
          problem(
              path + ".field",
              "UNKNOWN_FIELD",
              Msg.of("server.workflow.invalid.field", field, table.name()));
        }
      }
    }
    String action = defaulted(d.path("action"), "notify");
    String notification = null;
    JsonNode assignee = null;
    int target = NEXT;
    switch (action) {
      case "notify" -> {
        notification = text(d.path("notification"));
        if (notification == null) {
          required(path + ".notification");
        } else if (lookup.notifications() != null
            && !lookup.notifications().contains(notification)) {
          problem(
              path + ".notification",
              "UNKNOWN_NOTIFICATION",
              Msg.of("server.workflow.invalid.notification", notification));
        }
      }
      case "reassign" -> {
        assignee = d.path("assignee");
        assignee(path + ".assignee", assignee, true);
      }
      case "go_to_stage" -> {
        String stage = text(d.path("stage"));
        if (stage == null) {
          required(path + ".stage");
        } else {
          target = stageTarget(path + ".stage", stage);
        }
      }
      default -> invalid(path + ".action", action);
    }
    String calendar = null;
    if (hours != null) {
      calendar = calendar(path + ".calendar", d.path("calendar"));
    }
    return new Program.Due(hours, calendar, field, action, notification, assignee, target);
  }

  /** {@code sub_tasks}: 다른 테이블에 레코드를 만들고 완료 조건을 기다린다 (M8.4d-3b) */
  private void subTasks(String path, String id, JsonNode s) {
    String tableName = text(s.path("table"));
    TableMeta target = null;
    if (tableName == null) {
      required(path + ".table");
    } else {
      target = literalTable(path + ".table", tableName);
    }
    JsonNode list = s.path("records");
    List<JsonNode> recs = new ArrayList<>();
    if (!list.isArray() || list.isEmpty()) {
      required(path + ".records");
    } else if (list.size() > Program.MAX_SUB_TASKS) {
      invalid(path + ".records", String.valueOf(list.size()));
    } else {
      for (int i = 0; i < list.size(); i++) {
        String p = path + ".records[" + i + "]";
        JsonNode values = list.get(i).path("values");
        if (!values.isObject() || values.isEmpty()) {
          required(p + ".values");
          continue;
        }
        references(p + ".values", values);
        if (target != null) {
          for (String f : values.propertyNames()) {
            field(p + ".values." + f, target, f);
          }
        }
        recs.add(values);
      }
    }
    String parentField = text(s.path("parent_field"));
    if (parentField != null) {
      needsTable(path + ".parent_field");
      if (target != null) {
        FieldMeta f = target.activeField(parentField).orElse(null);
        if (f == null || f.reference() == null) {
          problem(
              path + ".parent_field",
              "UNKNOWN_FIELD",
              Msg.of("server.workflow.invalid.field", parentField, target.name()));
        }
      }
    }
    String completeWhen = text(s.path("complete_when"));
    if (completeWhen == null) {
      required(path + ".complete_when");
    } else if (target != null) {
      condition(path + ".complete_when", completeWhen, target);
    }
    String mode = defaulted(s.path("mode"), "all");
    if (!Set.of("all", "any").contains(mode)) {
      invalid(path + ".mode", mode);
    }
    if (id != null) {
      outputs.put(id, Set.of("sys_ids", "completed"));
      kinds.put(id, "sub_tasks");
      typedOutputs.put(
          id,
          List.of(
              new Value("sys_ids", "list", null, null),
              new Value("completed", "integer", null, null)));
    }
    code.add(new Program.SubTasks(id, tableName, recs, parentField, completeWhen, mode));
  }

  private Outcome outcome(String path, JsonNode o, Set<String> seen) {
    if (!o.isObject()) {
      invalid(path, "outcome");
      return null;
    }
    String id = text(o.path("id"));
    if (id == null) {
      required(path + ".id");
    } else if (!ID.matcher(id).matches() || "condition".equals(id) || "overdue".equals(id)) {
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
        case "value" -> {
          // 앞 스텝(스크립트 등)의 출력: 사용자 또는 그룹 sys_id
          if (value == null) {
            required(path + ".value");
          } else if (!value.contains("{{")) {
            invalid(path + ".value", value);
          } else {
            references(path + ".value", a.path("value"));
          }
        }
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
    if (tryDepth > 0) {
      // try의 오류 처리 범위를 벗어나는 이동은 실행 중 try 상태를 어긋나게 한다
      problem(path, "TRY_STAGE", Msg.of("server.workflow.invalid.tryStage"));
      return NEXT;
    }
    if (loopDepth > 0) {
      problem(path, "LOOP_STAGE", Msg.of("server.workflow.invalid.loopStage"));
      return NEXT;
    }
    if (branchDepth > 0) {
      problem(path, "BRANCH_STAGE", Msg.of("server.workflow.invalid.branchStage"));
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
    if (!RECORD_ACTIONS.contains(name)) {
      ErrorPolicy onError = errorPolicy(path + ".on_error", s.path("on_error"), name, inputs);
      Map<String, String> typed = otherAction(in, name, inputs);
      if (id != null) {
        Set<String> names = new HashSet<>(typed.keySet());
        List<Value> list = new ArrayList<>();
        typed.forEach((k, v) -> list.add(typedValue(k, v)));
        if (ErrorPolicy.CONTINUE.equals(onError.mode())) {
          names.add("error");
          list.add(new Value("error", "string", null, null));
        }
        if ("rest".equals(name)) {
          names.add("values");
        }
        outputs.put(id, names);
        kinds.put(id, name);
        typedOutputs.put(id, list);
      }
      code.add(new Action(id, name, inputs, s.path("run_as_system").asBoolean(), onError));
      return;
    }
    ErrorPolicy onError = errorPolicy(path + ".on_error", s.path("on_error"), name, inputs);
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
      Set<String> names = new HashSet<>(ACTIONS.get(name));
      outputs.put(id, names);
      kinds.put(id, name);
      if ("lookup_record".equals(name) && tableName != null && !tableName.contains("{{")) {
        lookupTables.put(id, tableName);
      }
      if (ErrorPolicy.CONTINUE.equals(onError.mode())) {
        // 레코드 액션은 kinds로 타입을 정하므로 error를 더하려면 목록을 따로 담는다
        names.add("error");
        List<Value> list = new ArrayList<>();
        Available.recordActionValues(list, "", name, lookupTables.get(id), lookup);
        list.add(new Value("error", "string", null, null));
        typedOutputs.put(id, list);
      }
    }
    code.add(new Action(id, name, inputs, s.path("run_as_system").asBoolean(), onError));
  }

  static final Set<String> RECORD_ACTIONS =
      Set.of("lookup_record", "lookup_records", "create_record", "update_record", "delete_record");

  private static Value typedValue(String name, String type) {
    int colon = type.indexOf(':');
    return colon < 0
        ? new Value(name, type, null, null)
        : new Value(name, type.substring(0, colon), null, type.substring(colon + 1));
  }

  /**
   * 레코드 액션이 아닌 기본 액션의 입력 검사 (M8.4d-1)
   *
   * @return 출력 이름 → 타입 ({@code reference:테이블}이면 참조)
   */
  private Map<String, String> otherAction(String in, String name, JsonNode inputs) {
    Map<String, String> out = new java.util.LinkedHashMap<>();
    switch (name) {
      case "script" -> {
        JsonNode script = inputs.path("script");
        if (!script.isString() || script.asString().isBlank()) {
          required(in + ".script");
        } else if (script.asString().contains("{{")) {
          // 스크립트 본문은 값을 치환하지 않는다. 값은 inputs로 넘긴다
          problem(
              in + ".script",
              "SCRIPT_PLACEHOLDER",
              Msg.of("server.workflow.invalid.scriptPlaceholder"));
        }
        object(in + ".inputs", inputs.path("inputs"));
        for (String o : strings(in + ".outputs", inputs.path("outputs"))) {
          if (!ID.matcher(o).matches()) {
            problem(in + ".outputs", "INVALID_ID", Msg.of("server.workflow.invalid.id", o));
          } else {
            out.put(o, "string");
          }
        }
        if (inputs.has("timeout")) {
          int t = inputs.path("timeout").asInt(0);
          if (t < 1 || t > SCRIPT_TIMEOUT_MAX) {
            invalid(in + ".timeout", text(inputs.path("timeout")));
          }
        }
      }
      case "rest" -> {
        String api = text(inputs.path("api"));
        String fn = text(inputs.path("function"));
        if (api == null) {
          required(in + ".api");
        }
        if (fn == null) {
          required(in + ".function");
        }
        if (api != null
            && fn != null
            && lookup.restMethods() != null
            && !lookup.restMethods().containsKey(api + "#" + fn)) {
          problem(
              in + ".function", "UNKNOWN_REST", Msg.of("server.workflow.invalid.rest", api, fn));
        }
        for (String part : List.of("params", "query", "headers")) {
          object(in + "." + part, inputs.path(part));
        }
        JsonNode extract = inputs.path("extract");
        if (object(in + ".extract", extract)) {
          for (Map.Entry<String, JsonNode> e : extract.properties()) {
            String pointer = text(e.getValue());
            if (!ID.matcher(e.getKey()).matches()) {
              problem(
                  in + ".extract", "INVALID_ID", Msg.of("server.workflow.invalid.id", e.getKey()));
            } else if (pointer == null || !pointer.startsWith("/")) {
              invalid(in + ".extract." + e.getKey(), pointer);
            } else {
              out.put("values." + e.getKey(), "string");
            }
          }
        }
        out.put("status", "integer");
        out.put("body", "string");
      }
      case "send_notification" -> {
        String n = text(inputs.path("notification"));
        if (n == null) {
          required(in + ".notification");
        } else if (lookup.notifications() != null && !lookup.notifications().contains(n)) {
          problem(
              in + ".notification",
              "UNKNOWN_NOTIFICATION",
              Msg.of("server.workflow.invalid.notification", n));
        }
        List<String> users = strings(in + ".users", inputs.path("users"));
        for (int i = 0; i < users.size(); i++) {
          String u = users.get(i);
          if (!u.contains("{{") && lookup.users() != null && !lookup.users().contains(u)) {
            problem(
                in + ".users[" + i + "]",
                "UNKNOWN_USER",
                Msg.of("server.workflow.invalid.user", u));
          }
        }
        List<String> groups = strings(in + ".groups", inputs.path("groups"));
        for (int i = 0; i < groups.size(); i++) {
          if (!groups.get(i).contains("{{")) {
            group(in + ".groups[" + i + "]", groups.get(i));
          }
        }
        object(in + ".variables", inputs.path("variables"));
        out.put("sent", "boolean");
        out.put("emails", "integer");
      }
      case "fire_event" -> {
        String e = text(inputs.path("event"));
        if (e == null) {
          required(in + ".event");
        } else if (lookup.events() != null && !lookup.events().contains(e)) {
          problem(in + ".event", "UNKNOWN_EVENT", Msg.of("server.workflow.invalid.event", e));
        }
        out.put("fired", "boolean");
      }
      case "set_variable" -> {
        JsonNode values = inputs.path("values");
        if (!values.isObject() || values.isEmpty()) {
          required(in + ".values");
        } else {
          for (String v : values.propertyNames()) {
            if (!variables.contains(v)) {
              problem(
                  in + ".values." + v,
                  "INVALID_REFERENCE",
                  Msg.of("server.workflow.invalid.reference", "variables." + v));
            }
          }
        }
      }
      case "log" -> {
        if (text(inputs.path("message")) == null) {
          required(in + ".message");
        }
        String level = defaulted(inputs.path("level"), "info");
        if (!LOG_LEVELS.contains(level)) {
          invalid(in + ".level", level);
        }
      }
      case "assign" -> {
        needsTable(in);
        assignee(in + ".assignee", inputs.path("assignee"), true);
        if ("manual".equals(text(inputs.path("assignee").path("type")))) {
          invalid(in + ".assignee.type", "manual");
        }
        for (String[] f :
            List.of(
                new String[] {"user_field", "assigned_to", "sys_user"},
                new String[] {"group_field", "assignment_group", "sys_user_group"})) {
          String element = defaulted(inputs.path(f[0]), f[1]);
          if (table != null) {
            FieldMeta meta = table.activeField(element).orElse(null);
            if (meta == null || !f[2].equals(meta.reference())) {
              problem(
                  in + "." + f[0],
                  "UNKNOWN_FIELD",
                  Msg.of("server.workflow.invalid.field", element, table.name()));
            }
          }
        }
        out.put("assigned_to", "reference:sys_user");
        out.put("assignment_group", "reference:sys_user_group");
      }
      default -> throw new IllegalStateException(name);
    }
    return out;
  }

  /** 객체이거나 없어야 하는 입력. 객체면 true */
  private boolean object(String path, JsonNode node) {
    if (node.isMissingNode() || node.isNull()) {
      return false;
    }
    if (!node.isObject()) {
      invalid(path, path.substring(path.lastIndexOf('.') + 1));
      return false;
    }
    return true;
  }

  /** 스텝 오류 처리 (P-13 §7.3) */
  private ErrorPolicy errorPolicy(String path, JsonNode e, String action, JsonNode inputs) {
    if (e.isMissingNode() || e.isNull()) {
      return ErrorPolicy.DEFAULT;
    }
    if (!e.isObject()) {
      invalid(path, "on_error");
      return ErrorPolicy.DEFAULT;
    }
    String mode = defaulted(e.path("action"), ErrorPolicy.STOP);
    if (!Set.of(ErrorPolicy.STOP, ErrorPolicy.CONTINUE, ErrorPolicy.RETRY).contains(mode)) {
      invalid(path + ".action", mode);
      return ErrorPolicy.DEFAULT;
    }
    if (!ErrorPolicy.RETRY.equals(mode)) {
      return new ErrorPolicy(mode, 1, 0);
    }
    int attempts = e.has("attempts") ? e.path("attempts").asInt(0) : 3;
    if (attempts < 2 || attempts > MAX_ATTEMPTS) {
      invalid(path + ".attempts", text(e.path("attempts")));
    }
    int interval = e.has("interval") ? e.path("interval").asInt(0) : 60;
    if (interval < MIN_INTERVAL || interval > MAX_INTERVAL) {
      invalid(path + ".interval", text(e.path("interval")));
    }
    if ("rest".equals(action) && !inputs.path("retry_safe").asBoolean()) {
      String method =
          lookup.restMethods() == null
              ? null
              : lookup
                  .restMethods()
                  .get(text(inputs.path("api")) + "#" + text(inputs.path("function")));
      if (method != null && UNSAFE_METHODS.contains(method.toUpperCase(java.util.Locale.ROOT))) {
        problem(path + ".action", "RETRY_UNSAFE", Msg.of("server.workflow.invalid.retryUnsafe"));
      }
    }
    return new ErrorPolicy(
        mode,
        Math.clamp(attempts, 2, MAX_ATTEMPTS),
        Math.clamp(interval, MIN_INTERVAL, MAX_INTERVAL));
  }

  /** {@code try}: 안의 스텝이 처리하지 못한 오류를 내면 {@code catch} 스텝으로 (P-13 §7.3) */
  private boolean tryStep(String path, String id, JsonNode s) {
    JsonNode body = s.path("steps");
    if (!body.isArray() || body.isEmpty()) {
      required(path + ".steps");
      return false;
    }
    int at = code.size();
    code.add(null);
    Scope before = scope();
    tryDepth++;
    boolean ended = steps(path + ".steps", body);
    tryDepth--;
    Scope after = scope();
    int end = code.size();
    code.add(null);
    int catchTarget = code.size();
    before.restore(this);
    if (id != null) {
      outputs.put(id, Set.of("error", "failed_step"));
      kinds.put(id, "try");
      typedOutputs.put(
          id,
          List.of(
              new Value("error", "string", null, null),
              new Value("failed_step", "string", null, null)));
    }
    JsonNode handler = s.path("catch");
    boolean caught = steps(path + ".catch", handler) && handler.isArray() && !handler.isEmpty();
    after.add(scope());
    after.restore(this);
    code.set(at, new TryStart(id, catchTarget));
    code.set(end, new TryEnd(id, code.size()));
    return ended && caught;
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
      Branch condition = condition(p, b, code.size());
      allEnd &= steps(p + ".steps", b.path("steps"));
      after.add(scope());
      jumps.add(code.size());
      code.add(null);
      branches.add(condition);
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

  /** if 가지·until의 조건: {@code match}·{@code conditions} 또는 {@code record_condition} */
  private Branch condition(String p, JsonNode b, int target) {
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
    return new Branch(match, comparisons, recordCondition, target);
  }

  // ------------------------------------------------------------------ 흐름 제어 (M8.4d-2)

  /** {@code switch}: 값이 같은 첫 case로, 없으면 default로. if와 같은 명령으로 펼친다(출력 branch = case 순서 또는 else) */
  private boolean switchStep(String path, String id, JsonNode s) {
    String value = text(s.path("value"));
    if (value == null) {
      required(path + ".value");
    } else {
      references(path + ".value", s.path("value"));
    }
    JsonNode list = s.path("cases");
    if (!list.isArray() || list.isEmpty()) {
      required(path + ".cases");
      return false;
    }
    int at = code.size();
    code.add(null);
    if (id != null) {
      outputs.put(id, Set.of("branch"));
      kinds.put(id, "if");
    }
    List<Integer> jumps = new ArrayList<>();
    List<Branch> branches = new ArrayList<>();
    boolean allEnd = true;
    Scope before = scope();
    Scope after = scope();
    for (int i = 0; i < list.size(); i++) {
      before.restore(this);
      JsonNode c = list.get(i);
      String p = path + ".cases[" + i + "]";
      if (!c.has("equals")) {
        required(p + ".equals");
      }
      references(p + ".equals", c.path("equals"));
      int target = code.size();
      allEnd &= steps(p + ".steps", c.path("steps"));
      after.add(scope());
      jumps.add(code.size());
      code.add(null);
      branches.add(
          new Branch(
              "all", List.of(new Comparison(value, "=", text(c.path("equals")))), null, target));
    }
    int elseTarget = code.size();
    JsonNode otherwise = s.path("default");
    before.restore(this);
    allEnd &= steps(path + ".default", otherwise) && otherwise.isArray() && !otherwise.isEmpty();
    after.add(scope());
    after.restore(this);
    int end = code.size();
    for (int j : jumps) {
      code.set(j, new Jump(end));
    }
    code.set(at, new If(id, branches, elseTarget));
    return allEnd;
  }

  /**
   * {@code for_each}: 목록(조회 결과의 sys_ids 등)을 하나씩. 본문에서 {@code steps.{id}.item}·{@code index}, 끝나면
   * {@code count}. 본문의 출력은 반복 뒤에도 마지막 회차 값으로 남는다
   */
  private void forEach(String path, String id, JsonNode s) {
    String items = text(s.path("items"));
    String reference = null;
    if (items == null) {
      required(path + ".items");
    } else if (!PLACEHOLDER.matcher(items).matches()) {
      invalid(path + ".items", items);
    } else {
      references(path + ".items", s.path("items"));
      // 조회 결과의 sys_ids면 항목은 그 테이블의 참조
      String[] parts = PLACEHOLDER.matcher(items).replaceAll("$1").split("\\.");
      if (parts.length == 3 && "steps".equals(parts[0]) && "sys_ids".equals(parts[2])) {
        reference = lookupTables.get(parts[1]);
      }
    }
    JsonNode body = s.path("steps");
    if (!body.isArray() || body.isEmpty()) {
      required(path + ".steps");
      return;
    }
    int start = code.size();
    code.add(null);
    if (id != null) {
      outputs.put(id, Set.of("item", "index", "count"));
      kinds.put(id, "for_each");
      typedOutputs.put(
          id,
          List.of(
              new Value("item", reference == null ? "string" : "reference", null, reference),
              new Value("index", "integer", null, null),
              new Value("count", "integer", null, null)));
    }
    loopDepth++;
    steps(path + ".steps", body);
    loopDepth--;
    code.add(new Loop(id, start));
    code.set(start, new ForEach(id, items, code.size()));
  }

  /** {@code until}: 본문을 실행한 뒤 조건에 맞을 때까지 되풀이 (최대 100회). 출력 {@code count} */
  private void until(String path, String id, JsonNode s) {
    JsonNode body = s.path("steps");
    if (!body.isArray() || body.isEmpty()) {
      required(path + ".steps");
      return;
    }
    code.add(new UntilStart(id));
    int start = code.size();
    if (id != null) {
      outputs.put(id, Set.of("count"));
      kinds.put(id, "until");
      typedOutputs.put(id, List.of(new Value("count", "integer", null, null)));
    }
    loopDepth++;
    steps(path + ".steps", body);
    loopDepth--;
    // 조건은 본문의 출력을 쓸 수 있다
    code.add(new UntilCheck(id, condition(path, s, NEXT), start));
  }

  /** {@code wait} (P-13 §8): 시간·날짜 필드·레코드 조건·이벤트. 조건·이벤트는 최대 시간이 필요하다 */
  private void waitStep(String path, String id, JsonNode s) {
    String mode = text(s.path("mode"));
    int seconds = 0;
    int timeout = 0;
    String calendar = null;
    String field = null;
    String condition = null;
    String event = null;
    if (mode == null) {
      required(path + ".mode");
    } else if (!WAIT_MODES.contains(mode)) {
      invalid(path + ".mode", mode);
    } else {
      switch (mode) {
        case "duration" -> {
          seconds = seconds(path + ".seconds", s.path("seconds"), true);
          calendar = calendar(path + ".calendar", s.path("calendar"));
        }
        case "field" -> {
          field = text(s.path("field"));
          needsTable(path + ".field");
          if (field == null) {
            required(path + ".field");
          } else if (table != null) {
            FieldMeta f = table.activeField(field).orElse(null);
            if (f == null
                || (f.type() != com.vulnops.platform.dictionary.FieldType.DATE_TIME
                    && f.type() != com.vulnops.platform.dictionary.FieldType.DATE)) {
              problem(
                  path + ".field",
                  "UNKNOWN_FIELD",
                  Msg.of("server.workflow.invalid.field", field, table.name()));
            }
          }
        }
        case "condition" -> {
          condition = text(s.path("condition"));
          needsTable(path + ".condition");
          if (condition == null) {
            required(path + ".condition");
          } else {
            condition(path + ".condition", condition, table);
          }
          timeout = seconds(path + ".timeout", s.path("timeout"), true);
        }
        default -> {
          event = text(s.path("event"));
          needsTable(path + ".event");
          if (event == null) {
            required(path + ".event");
          } else if (lookup.events() != null && !lookup.events().contains(event)) {
            problem(
                path + ".event", "UNKNOWN_EVENT", Msg.of("server.workflow.invalid.event", event));
          }
          timeout = seconds(path + ".timeout", s.path("timeout"), true);
        }
      }
    }
    if (id != null) {
      outputs.put(id, Set.of("timed_out"));
      kinds.put(id, "wait");
      typedOutputs.put(id, List.of(new Value("timed_out", "boolean", null, null)));
    }
    code.add(new Wait(id, mode, seconds, calendar, field, condition, event, timeout));
  }

  /** {@code parallel}: 갈래마다 자식 실행 (2~10갈래). 갈래끼리는 서로의 출력을 쓸 수 없고, 뒤에서는 모든 갈래의 출력을 쓸 수 있다 */
  private void parallel(String path, String id, JsonNode s) {
    String mode = defaulted(s.path("mode"), "all");
    if (!Set.of("all", "any").contains(mode)) {
      invalid(path + ".mode", mode);
    }
    JsonNode list = s.path("branches");
    if (!list.isArray() || list.size() < 2) {
      required(path + ".branches");
      return;
    }
    if (list.size() > Program.MAX_BRANCHES) {
      invalid(path + ".branches", String.valueOf(list.size()));
    }
    int at = code.size();
    code.add(null);
    List<Integer> starts = new ArrayList<>();
    List<Set<String>> stepIds = new ArrayList<>();
    Scope before = scope();
    Scope after = scope();
    branchDepth++;
    for (int i = 0; i < list.size(); i++) {
      before.restore(this);
      String p = path + ".branches[" + i + "]";
      JsonNode body = list.get(i).path("steps");
      if (!body.isArray() || body.isEmpty()) {
        required(p + ".steps");
      }
      Set<String> idsBefore = new HashSet<>(ids);
      starts.add(code.size());
      steps(p + ".steps", body);
      code.add(new Program.BranchEnd(id));
      Set<String> added = new HashSet<>(ids);
      added.removeAll(idsBefore);
      stepIds.add(added);
      after.add(scope());
    }
    branchDepth--;
    after.restore(this);
    if (id != null) {
      outputs.put(id, Set.of("first", "completed"));
      kinds.put(id, "parallel");
      typedOutputs.put(
          id,
          List.of(
              new Value("first", "integer", null, null),
              new Value("completed", "integer", null, null)));
    }
    code.set(at, new Program.Parallel(id, mode, starts, stepIds, code.size()));
  }

  /** {@code subflow}: 트리거가 subflow인 게시 워크플로우. 입력은 그 변수, 출력은 그 트리거의 outputs */
  private void subflow(String path, String id, JsonNode s) {
    String name = text(s.path("workflow"));
    JsonNode inputs = s.path("inputs");
    if (!inputs.isMissingNode() && !inputs.isNull() && !inputs.isObject()) {
      invalid(path + ".inputs", "inputs");
    }
    references(path + ".inputs", inputs);
    SubflowInfo info = null;
    if (name == null) {
      required(path + ".workflow");
    } else if (lookup.subflows() != null) {
      info = lookup.subflows().get(name);
      if (info == null) {
        problem(
            path + ".workflow", "UNKNOWN_SUBFLOW", Msg.of("server.workflow.invalid.subflow", name));
      }
    }
    if (info != null) {
      Set<String> declaredNames = new HashSet<>();
      for (Variable v : info.inputs()) {
        declaredNames.add(v.name());
        if (v.mandatory() && text(inputs.path(v.name())) == null) {
          required(path + ".inputs." + v.name());
        }
      }
      for (Map.Entry<String, JsonNode> e :
          inputs.isObject() ? inputs.properties() : Set.<Map.Entry<String, JsonNode>>of()) {
        if (!declaredNames.contains(e.getKey())) {
          invalid(path + ".inputs." + e.getKey(), e.getKey());
        }
      }
      if (info.table() != null && !info.table().equals(triggerTable())) {
        problem(
            path + ".workflow",
            "SUBFLOW_TABLE",
            Msg.of("server.workflow.invalid.subflowTable", name, info.table()));
      }
    }
    if (id != null) {
      List<Value> typed = new ArrayList<>();
      if (info != null) {
        for (String out : info.outputs()) {
          String type =
              info.inputs().stream()
                  .filter(v -> v.name().equals(out))
                  .map(Variable::type)
                  .findFirst()
                  .orElse("string");
          typed.add(new Value(out, type, null, null));
        }
      }
      outputs.put(id, typed.stream().map(Value::path).collect(java.util.stream.Collectors.toSet()));
      kinds.put(id, "subflow");
      typedOutputs.put(id, typed);
      if (lookup.subflows() == null) {
        openOutputs.add(id);
      }
    }
    code.add(
        new Program.Subflow(
            id, name, inputs.isObject() ? inputs : WorkflowValues.JSON.createObjectNode()));
  }

  /** 초 (1초 ~ 30일) */
  private int seconds(String path, JsonNode n, boolean mandatory) {
    if (n.isMissingNode() || n.isNull()) {
      if (mandatory) {
        required(path);
      }
      return 0;
    }
    if (!n.isIntegralNumber() || n.asInt() < 1 || n.asInt() > MAX_WAIT_SECONDS) {
      invalid(path, n.asString(""));
      return 0;
    }
    return n.asInt();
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
              (parts.length == 3
                      && parts[1].equals("event")
                      && triggerIs(t -> Program.EVENT.equals(t.type()))
                      && EVENT_VALUES.contains(parts[2]))
                  || (parts.length == 3
                      && parts[1].equals("sla")
                      && triggerIs(t -> Program.SLA.equals(t.type()))
                      && SLA_VALUES.containsKey(parts[2]))
                  || parts.length == 3
                      && (parts[1].equals("record")
                          || (parts[1].equals("previous") && triggerIs(Trigger::onUpdate)))
                      && triggerIs(Trigger::onRecord)
                      && recordField(path, parts[2]);
          case "variables" -> !actionMode && parts.length == 2 && variables.contains(parts[1]);
          case "inputs" -> actionMode && parts.length == 2 && variables.contains(parts[1]);
          case "run" -> parts.length == 2 && RUN_VALUES.contains(parts[1]);
          case "steps" ->
              parts.length >= 3
                  && outputs.containsKey(parts[1])
                  && (outputs.get(parts[1]).contains(parts[2])
                      || (openOutputs.contains(parts[1]) && parts.length == 3))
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
