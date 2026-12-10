package com.vulnops.platform.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.vulnops.platform.workflow.Program.Action;
import com.vulnops.platform.workflow.Program.End;
import com.vulnops.platform.workflow.Program.If;
import com.vulnops.platform.workflow.Program.Jump;
import com.vulnops.platform.workflow.Program.Stage;
import com.vulnops.platform.workflow.WorkflowCompiler.Problem;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** P-13 §14.1 정의 해석: 명령 위치, 구조 검사, 값 참조 검사 (딕셔너리 없이) */
class WorkflowCompilerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void ifBranchesCompileToJumps() {
    Program p =
        WorkflowCompiler.load(
            json(
                """
                {"trigger": {"type": "record_created", "table": "c_x"},
                 "stages": [{"id": "main", "steps": [
                   {"id": "find", "type": "action", "action": "lookup_record",
                    "inputs": {"table": "sys_user", "query": "user_name=admin"}},
                   {"id": "check", "type": "if",
                    "branches": [{"conditions": [{"value": "{{steps.find.found}}", "operator": "=", "compare": "true"}],
                                  "steps": [{"id": "set", "type": "action", "action": "update_record",
                                             "inputs": {"values": {"owner": "{{steps.find.sys_id}}"}}}]}],
                    "else": [{"id": "stop", "type": "end", "state": "cancelled"}]},
                   {"id": "after", "type": "action", "action": "update_record", "inputs": {"values": {"a": "b"}}}
                 ]}]}
                """));
    // 0 stage, 1 find, 2 if, 3 set, 4 jump, 5 stop, 6 after
    assertThat(p.code()).hasSize(7);
    assertThat(p.code().get(0)).isInstanceOf(Stage.class);
    assertThat(p.code().get(1)).isInstanceOf(Action.class);
    If f = (If) p.code().get(2);
    assertThat(f.branches().getFirst().target()).isEqualTo(3);
    assertThat(f.elseTarget()).isEqualTo(5);
    assertThat(p.code().get(4)).isEqualTo(new Jump(6));
    assertThat(p.code().get(5)).isEqualTo(new End("stop", "cancelled"));
    assertThat(p.trigger().frequency()).isEqualTo("on_match");
    assertThat(p.trigger().ifRunning()).isEqualTo("skip");
    assertThat(p.trigger().includeChildren()).isTrue();
  }

  @Test
  void structureProblemsAreReportedWithPaths() {
    List<Problem> problems =
        WorkflowCompiler.compile(
                json(
                    """
                    {"trigger": {"type": "record_updated", "table": "c_x", "frequency": "sometimes",
                                 "if_running": "on_change"},
                     "variables": [{"name": "Bad Name"}],
                     "stages": [{"id": "main", "steps": [
                       {"id": "a", "type": "action", "action": "update_record",
                        "inputs": {"values": {"x": "{{steps.later.sys_id}} {{trigger.previous.x}}"}}},
                       {"id": "a", "type": "end"},
                       {"id": "later", "type": "action", "action": "create_record", "inputs": {"table": "c_x"}},
                       {"id": "z", "type": "teleport"}
                     ]}]}
                    """),
                WorkflowCompiler.Lookup.NONE)
            .problems();
    assertThat(problems)
        .extracting(Problem::path, Problem::code)
        .contains(
            org.assertj.core.groups.Tuple.tuple("trigger.frequency", "INVALID_VALUE"),
            org.assertj.core.groups.Tuple.tuple("trigger.if_running", "INVALID_VALUE"),
            org.assertj.core.groups.Tuple.tuple("variables[0].name", "INVALID_ID"),
            org.assertj.core.groups.Tuple.tuple(
                "stages[0].steps[0].inputs.values.x", "INVALID_REFERENCE"),
            org.assertj.core.groups.Tuple.tuple("stages[0].steps[1].id", "DUPLICATE_ID"),
            org.assertj.core.groups.Tuple.tuple("stages[0].steps[2]", "UNREACHABLE"));
    // 뒤 스텝 값은 쓸 수 없지만 수정 트리거의 previous는 쓸 수 있다
    assertThat(problems)
        .filteredOn(p -> p.code().equals("INVALID_REFERENCE"))
        .extracting(p -> p.message().args().getFirst())
        .containsExactly("steps.later.sys_id");
  }

  @Test
  void ifBranchesCannotUseEachOthersOutputs() {
    String def =
        """
        {"trigger": {"type": "api"},
         "stages": [{"id": "main", "steps": [
           {"id": "check", "type": "if",
            "branches": [{"conditions": [{"value": "a", "operator": "=", "compare": "a"}], "steps": [
              {"id": "find", "type": "action", "action": "lookup_record", "inputs": {"table": "c_x"}}]}],
            "else": [{"id": "upd", "type": "action", "action": "create_record",
                      "inputs": {"table": "c_x", "values": {"x": "{{steps.find.sys_id}}"}}}]},
           {"id": "after", "type": "action", "action": "create_record",
            "inputs": {"table": "c_x", "values": {"x": "{{steps.find.sys_id}} {{steps.upd.sys_id}}"}}}]}]}
        """;
    // else는 첫 가지의 출력을 쓸 수 없고, if 뒤에서는 모든 가지의 출력을 쓸 수 있다
    assertThat(WorkflowCompiler.compile(json(def), WorkflowCompiler.Lookup.NONE).problems())
        .extracting(Problem::path, Problem::code)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(
                "stages[0].steps[0].else[0].inputs.values.x", "INVALID_REFERENCE"));
    assertThat(WorkflowCompiler.values(json(def), WorkflowCompiler.Lookup.NONE, "upd"))
        .extracting(WorkflowCompiler.Value::path)
        .contains("steps.check.branch")
        .doesNotContain("steps.find.sys_id");
    assertThat(WorkflowCompiler.values(json(def), WorkflowCompiler.Lookup.NONE, "after"))
        .extracting(WorkflowCompiler.Value::path)
        .contains("steps.find.sys_id", "steps.upd.sys_id");
  }

  @Test
  void humanStepsAndStages() {
    String def =
        """
        {"trigger": {"type": "record_created", "table": "c_x"},
         "protected_fields": ["state"],
         "stages": [
           {"id": "one", "enter_values": {"state": "1"}, "steps": [
             {"id": "t", "type": "user_task", "label": "T",
              "assignee": {"type": "rule"},
              "outcomes": [
                {"id": "ok", "label": "OK", "values": {"note": "{{steps.t.outcome}}"}, "go_to_stage": "two"},
                {"id": "condition", "label": "Bad id"},
                {"id": "back", "label": "Back", "go_to_stage": "one", "choose_next": {"groups": []}}]},
             {"id": "a", "type": "approval", "template": "Risk",
              "chosen": {"1": {"type": "manual"}, "x": {"type": "user", "value": "bob"}},
              "on_rejected": {"go_to_stage": "one"}},
             {"id": "back", "type": "go_to_stage", "stage": "one"},
             {"id": "late", "type": "end"}]},
           {"id": "two", "steps": [{"id": "g", "type": "go_to_stage", "stage": "one"}]}]}
        """;
    WorkflowCompiler.Result r = WorkflowCompiler.compile(json(def), WorkflowCompiler.Lookup.NONE);
    assertThat(r.problems())
        .extracting(Problem::path, Problem::code)
        .containsExactlyInAnyOrder(
            org.assertj.core.groups.Tuple.tuple(
                "stages[0].steps[0].assignee.fallback_group", "REQUIRED"),
            org.assertj.core.groups.Tuple.tuple(
                "stages[0].steps[0].outcomes[0].go_to_stage", "INVALID_STAGE"),
            org.assertj.core.groups.Tuple.tuple("stages[0].steps[0].outcomes[1].id", "INVALID_ID"),
            org.assertj.core.groups.Tuple.tuple(
                "stages[0].steps[1].chosen.1.type", "INVALID_VALUE"),
            org.assertj.core.groups.Tuple.tuple("stages[0].steps[1].chosen.x", "INVALID_VALUE"),
            org.assertj.core.groups.Tuple.tuple("stages[0].steps[3]", "UNREACHABLE"));
    assertThat(WorkflowCompiler.values(json(def), WorkflowCompiler.Lookup.NONE, "a"))
        .extracting(WorkflowCompiler.Value::path)
        .contains("steps.t.outcome", "steps.t.completed_by")
        .doesNotContain("steps.a.result");
  }

  @Test
  void humanStepsRunInOrder() {
    Program p =
        WorkflowCompiler.load(
            json(
                """
                {"trigger": {"type": "record_created", "table": "c_x"},
                 "stages": [{"id": "one", "steps": [
                   {"id": "t", "type": "user_task", "label": "T",
                    "assignee": {"type": "group", "value": "g", "fallback_group": "g"},
                    "outcomes": [{"id": "back", "label": "Back", "go_to_stage": "one"}]},
                   {"id": "a", "type": "approval", "template": "Risk"}]}]}
                """));
    assertThat(p.code())
        .hasExactlyElementsOfTypes(Stage.class, Program.UserTask.class, Program.Approval.class);
    assertThat(((Program.UserTask) p.code().get(1)).outcomes().getFirst().target()).isZero();
    assertThat(p.positionOf("a")).isEqualTo(2);
  }

  @Test
  void previousIsOnlyForUpdatesAndRecordNeedsATable() {
    List<Problem> problems =
        WorkflowCompiler.compile(
                json(
                    """
                    {"trigger": {"type": "api", "roles": ["itil"]},
                     "variables": [{"name": "reason", "type": "string"}],
                     "stages": [{"id": "s", "steps": [
                       {"id": "c", "type": "action", "action": "create_record",
                        "inputs": {"table": "c_x",
                                   "values": {"a": "{{record.a}}", "b": "{{variables.reason}}",
                                              "c": "{{run.started_by}}", "d": "{{variables.other}}"}}}
                     ]}]}
                    """),
                WorkflowCompiler.Lookup.NONE)
            .problems();
    assertThat(problems)
        .extracting(p -> p.message().args().getFirst())
        .containsExactlyInAnyOrder("record.a", "variables.other");
  }

  @Test
  void valuesAreSubstitutedKeepingTypes() {
    var context = WorkflowValues.emptyContext();
    ((tools.jackson.databind.node.ObjectNode) context.get("steps"))
        .set("find", json("{\"found\": true, \"sys_id\": \"abc\", \"count\": 3}"));
    WorkflowValues values =
        new WorkflowValues(
            context, (tools.jackson.databind.node.ObjectNode) json("{\"title\": \"T\"}"));
    JsonNode out =
        values.resolve(
            json(
                """
                {"found": "{{steps.find.found}}", "count": "{{ steps.find.count }}",
                 "text": "{{record.title}}-{{steps.find.sys_id}}-{{steps.find.missing}}",
                 "missing": "{{variables.none}}"}
                """));
    assertThat(out.get("found").isBoolean()).isTrue();
    assertThat(out.get("count").asInt()).isEqualTo(3);
    assertThat(out.get("text").asString()).isEqualTo("T-abc-");
    assertThat(out.get("missing").isNull()).isTrue();
  }

  @Test
  void queryValuesAreEscapedAndCapped() {
    var context = WorkflowValues.emptyContext();
    WorkflowValues values =
        new WorkflowValues(
            context,
            (tools.jackson.databind.node.ObjectNode)
                json("{\"a\": \"x^ORb=1\", \"js\": \"JavaScript:1\"}"));
    assertThat(values.query("name={{record.a}}^active=true"))
        .isEqualTo("name=x^^ORb=1^active=true");
    assertThat(values.query("{{record.missing}}")).isNull();
    assertThat(values.query("active=true")).isEqualTo("active=true");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> values.query("name={{record.js}}"))
        .hasMessageContaining("javascript");
    assertThat(WorkflowEngine.truncate("x".repeat(5000))).hasSize(WorkflowEngine.MAX_ERROR);
  }

  @Test
  void comparisons() {
    assertThat(WorkflowEngine.compare(json("10"), ">", json("9"))).isTrue();
    assertThat(WorkflowEngine.compare(json("\"10\""), "=", json("10.0"))).isTrue();
    assertThat(WorkflowEngine.compare(json("\"b\""), ">", json("\"a\""))).isTrue();
    assertThat(WorkflowEngine.compare(json("null"), "empty", null)).isTrue();
    assertThat(WorkflowEngine.compare(json("\"\""), "empty", null)).isTrue();
    assertThat(WorkflowEngine.compare(json("\"abc\""), "contains", json("\"b\""))).isTrue();
    assertThat(WorkflowEngine.compare(json("null"), ">", json("1"))).isFalse();
    assertThat(WorkflowEngine.compare(json("true"), "=", json("\"true\""))).isTrue();
  }

  private static JsonNode json(String s) {
    return JSON.readTree(s);
  }
}
