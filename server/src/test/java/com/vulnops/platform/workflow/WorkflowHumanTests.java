package com.vulnops.platform.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-13 M8.4c-1 사람이 하는 일: 단계 값, 작업(가져가기·완료·되돌아가기), 보호 필드, 결재 스텝(승인·반려·결정 롤백·취소), 담당자 지정 방식, 레코드 조건
 * 완료, 모의 실행의 작업 결과, 테넌트 격리
 */
class WorkflowHumanTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-human-pw-1";
  private static final String OTHER = "wfhuman";
  private static final String OTHER_PASSWORD = "wf-human-admin-pw-1";
  private static boolean provisioned;

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired TenantProvisioner provisioner;
  @Autowired List<JobHandler> handlers;

  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(OTHER), "Workflow human isolation", OTHER_PASSWORD);
      provisioned = true;
    }
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_wfh_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow human test"));
    field("title", "string", Map.of());
    field("state", "string", Map.of());
    field("note", "string", Map.of());
    field("priority", "integer", Map.of());
    field("assigned_to", "reference", Map.of("reference", "sys_user"));
    field("assignment_group", "reference", Map.of("reference", "sys_user_group"));
  }

  // ------------------------------------------------------------------ 작업

  @Test
  void taskIsClaimedCompletedSentBackAndProtectsFields() {
    UUID u1 = user("t1");
    UUID u2 = user("t2");
    String group = group(u1, u2);
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "protected_fields": ["state"],
             "stages": [
               {"id": "triage", "label": "Triage", "enter_values": {"state": "new"}, "steps": [
                 {"id": "accept", "type": "user_task", "label": "Accept {{record.title}}",
                  "assignee": {"type": "group", "value": "%s", "fallback_group": "%s"},
                  "outcomes": [
                    {"id": "accept", "label": "Accept", "assign_to_me": true, "values": {"state": "accepted"},
                     "mandatory_fields": ["note"]},
                    {"id": "back", "label": "Return", "comment_required": true, "go_to_stage": "triage"}]}]},
               {"id": "done", "label": "Done", "enter_values": {"state": "closed"}, "steps": []}]}
            """
                .formatted(table, name(group), name(group)));
    String doc = create(table, Map.of("title", "T1"));
    runJobs();
    assertThat(runStates(wf)).containsExactly("waiting");
    assertThat(value(doc, "state")).isEqualTo("new");
    String task = openTask(doc);

    // 그룹 목록과 건수
    String t1 = login(u1);
    MvcTestResult list = send("GET", "/api/v1/workflow/task?filter=group", null, t1);
    assertThat((List<String>) JsonPath.read(body(list), "$.result.tasks[*].sys_id"))
        .containsExactly(task);
    assertThat((Integer) JsonPath.read(body(list), "$.result.counts.group")).isEqualTo(1);
    assertThat((Boolean) JsonPath.read(body(list), "$.result.tasks[0].can_claim")).isTrue();

    // 보호 필드는 직접 바꿀 수 없다 (admin도)
    MvcTestResult direct =
        send("PATCH", "/api/v1/table/" + table + "/" + doc, Map.of("state", "x"), admin);
    assertThat(direct.getResponse().getStatus()).as(body(direct)).isEqualTo(409);
    assertThat(body(direct)).contains("WORKFLOW_PROTECTED");
    patch(doc, Map.of("title", "T1b"));

    // 한 명만 가져간다
    String t2 = login(u2);
    assertThat(status(send("POST", "/api/v1/workflow/task/" + task + "/claim", null, t2)))
        .isEqualTo(200);
    MvcTestResult again = send("POST", "/api/v1/workflow/task/" + task + "/claim", null, t1);
    assertThat(status(again)).isEqualTo(409);
    assertThat(body(again)).contains("WORKFLOW_TASK_TAKEN");
    assertThat(status(complete(task, t1, Map.of("outcome", "back", "comments", "x"))))
        .isEqualTo(403);

    // 의견 필수, 되돌아가기
    MvcTestResult noComment = complete(task, t2, Map.of("outcome", "back"));
    assertThat(status(noComment)).isEqualTo(400);
    assertThat(body(noComment)).contains("comments");
    assertThat(status(complete(task, t2, Map.of("outcome", "back", "comments", "not mine"))))
        .isEqualTo(200);
    assertThat(text("SELECT state FROM sys_workflow_task WHERE sys_id = '" + task + "'"))
        .isEqualTo("completed");
    runJobs();
    String second = openTask(doc);
    assertThat(second).isNotEqualTo(task);
    assertThat(text("SELECT label FROM sys_workflow_task WHERE sys_id = '" + second + "'"))
        .isEqualTo("Accept {{record.title}}");

    // 필수 필드: 없으면 완료되지 않고, 함께 보내면 사람의 권한으로 저장된다
    assertThat(status(send("POST", "/api/v1/workflow/task/" + second + "/claim", null, t1)))
        .isEqualTo(200);
    MvcTestResult missing = complete(second, t1, Map.of("outcome", "accept"));
    assertThat(status(missing)).isEqualTo(400);
    assertThat(body(missing)).contains("note");
    assertThat(openTask(doc)).isEqualTo(second);
    allowWrite("note");
    MvcTestResult ok =
        complete(second, t1, Map.of("outcome", "accept", "fields", Map.of("note", "checked")));
    assertThat(status(ok)).as(body(ok)).isEqualTo(200);
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "state")).isEqualTo("closed");
    assertThat(value(doc, "assigned_to")).isEqualTo(u1.toString());
    assertThat(value(doc, "note")).isEqualTo("checked");
    assertThat(
            list(
                "SELECT s.step_id FROM sys_workflow_step_run s JOIN sys_workflow_run r ON r.sys_id = s.run"
                    + " WHERE r.workflow = '"
                    + wf
                    + "' AND s.step_type IN ('stage', 'user_task') ORDER BY s.sys_created_on"))
        .containsExactly("triage", "accept", "triage", "accept", "done");
    // 끝난 뒤에는 보호하지 않는다
    patch(doc, Map.of("state", "reopened"));

    // 다른 테넌트에서는 보이지 않는다
    String other = TestLogin.bearer(mvc, OTHER, "admin", OTHER_PASSWORD);
    assertThat(status(send("POST", "/api/v1/workflow/task/" + second + "/claim", null, other)))
        .isEqualTo(404);
  }

  @Test
  void failedOutcomeValuesKeepTheTaskOpen() {
    UUID u1 = user("f1");
    String group = group(u1);
    workflowWith(
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "steps": [
           {"id": "t", "type": "user_task", "label": "Task",
            "assignee": {"type": "user", "value": "%s", "fallback_group": "%s"},
            "outcomes": [{"id": "bad", "label": "Bad", "values": {"priority": "not a number"}},
                         {"id": "good", "label": "Good", "values": {"priority": "2"}}]}]}]}
        """
            .formatted(table, userName(u1), name(group)));
    String doc = create(table, Map.of("title", "F"));
    runJobs();
    String task = openTask(doc);
    assertThat(
            text("SELECT assigned_to::text FROM sys_workflow_task WHERE sys_id = '" + task + "'"))
        .isEqualTo(u1.toString());
    String token = login(u1);
    MvcTestResult bad = complete(task, token, Map.of("outcome", "bad"));
    assertThat(status(bad)).as(body(bad)).isEqualTo(400);
    assertThat(openTask(doc)).isEqualTo(task);
    assertThat(status(complete(task, token, Map.of("outcome", "nope")))).isEqualTo(400);
    assertThat(status(complete(task, token, Map.of("outcome", "good")))).isEqualTo(200);
    assertThat(value(doc, "priority")).isEqualTo("2");
    assertThat(status(complete(task, token, Map.of("outcome", "good")))).isEqualTo(409);
  }

  @Test
  void recordConditionCompletesTheTask() {
    UUID u1 = user("c1");
    String group = group(u1);
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "steps": [
               {"id": "wait", "type": "user_task", "label": "Wait", "complete_when": "state=solved",
                "assignee": {"type": "group", "value": "%s", "fallback_group": "%s"},
                "outcomes": [{"id": "ok", "label": "OK"}]},
               {"id": "set", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "{{steps.wait.outcome}}"}}}]}]}
            """
                .formatted(table, name(group), name(group)));
    String doc = create(table, Map.of("title", "C"));
    runJobs();
    String task = openTask(doc);
    patch(doc, Map.of("state", "pending"));
    assertThat(openTask(doc)).isEqualTo(task);
    patch(doc, Map.of("state", "solved"));
    assertThat(text("SELECT outcome FROM sys_workflow_task WHERE sys_id = '" + task + "'"))
        .isEqualTo("condition");
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "note")).isEqualTo("condition");
  }

  // ------------------------------------------------------------------ 담당자 지정

  @Test
  void assignmentMethods() {
    UUID busy = user("busy");
    UUID idle = user("idle");
    UUID owner = user("owner");
    String team = group(busy, idle);
    String fallback = group(owner);
    // busy에게 열린 작업이 많다
    for (int i = 0; i < 5; i++) {
      insertOpenTask(busy);
    }
    String roleName = "wfh_" + UUID.randomUUID().toString().substring(0, 6);
    String role = create("sys_user_role", Map.of("name", roleName));
    create("sys_user_has_role", Map.of("user", idle.toString(), "role", role));
    create(
        "sys_assignment_rule",
        Map.of(
            "name",
            "high",
            "table_name",
            table,
            "condition",
            "priority=1",
            "order",
            10,
            "group",
            team,
            "pick",
            "least_busy"));

    Map<String, String> specs = new LinkedHashMap<>();
    specs.put("field", "{\"type\": \"field\", \"value\": \"assigned_to\"}");
    specs.put("group_field", "{\"type\": \"field\", \"value\": \"assignment_group\"}");
    specs.put("role", "{\"type\": \"role\", \"value\": \"" + roleName + "\"}");
    specs.put("rule", "{\"type\": \"rule\"}");
    specs.put(
        "least",
        "{\"type\": \"group\", \"value\": \"" + name(team) + "\", \"pick\": \"least_busy\"}");
    specs.put("none", "{\"type\": \"field\", \"value\": \"assigned_to\"}");
    for (Map.Entry<String, String> s : specs.entrySet()) {
      String spec = s.getValue().replace("}", ", \"fallback_group\": \"" + name(fallback) + "\"}");
      workflowWith(
          """
          {"trigger": {"type": "record_created", "table": "%s", "condition": "title=%s"},
           "stages": [{"id": "s", "steps": [
             {"id": "t", "type": "user_task", "label": "T", "assignee": %s,
              "outcomes": [{"id": "ok", "label": "OK"}]}]}]}
          """
              .formatted(table, s.getKey(), spec));
    }
    Map<String, Object> field = new HashMap<>(Map.of("title", "field", "assigned_to", owner));
    String byField = create(table, field);
    String byGroupField = create(table, Map.of("title", "group_field", "assignment_group", team));
    String byRole = create(table, Map.of("title", "role"));
    String byRule = create(table, Map.of("title", "rule", "priority", 1));
    String least = create(table, Map.of("title", "least"));
    String none = create(table, Map.of("title", "none"));
    String ruleMiss = create(table, Map.of("title", "rule", "priority", 2));
    runJobs();
    assertThat(assignee(byField)).isEqualTo(owner + "/");
    assertThat(assignee(byGroupField)).isEqualTo("/" + team);
    assertThat(assignee(byRole)).isEqualTo(idle + "/");
    assertThat(assignee(byRule)).isEqualTo(idle + "/" + team);
    assertThat(assignee(least)).isEqualTo(idle + "/" + team);
    assertThat(assignee(none)).isEqualTo("/" + fallback);
    assertThat(assignee(ruleMiss)).isEqualTo("/" + fallback);
  }

  @Test
  void nextAssigneeIsChosenByThePreviousTask() {
    UUID u1 = user("m1");
    UUID u2 = user("m2");
    String first = group(u1);
    String second = group(u2);
    workflowWith(
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "steps": [
           {"id": "one", "type": "user_task", "label": "One",
            "assignee": {"type": "group", "value": "%s", "fallback_group": "%s"},
            "outcomes": [{"id": "fwd", "label": "Forward", "choose_next": {"groups": ["%s"]}}]},
           {"id": "two", "type": "user_task", "label": "Two",
            "assignee": {"type": "manual", "fallback_group": "%s"},
            "outcomes": [{"id": "ok", "label": "OK"}]}]}]}
        """
            .formatted(table, name(first), name(first), name(second), name(first)));
    String doc = create(table, Map.of("title", "M"));
    runJobs();
    String task = openTask(doc);
    String token = login(u1);
    assertThat(status(complete(task, token, Map.of("outcome", "fwd")))).isEqualTo(400);
    assertThat(
            status(complete(task, token, Map.of("outcome", "fwd", "next", Map.of("group", first)))))
        .isEqualTo(400);
    assertThat(
            status(
                complete(
                    task, token, Map.of("outcome", "fwd", "next", Map.of("user", u2.toString())))))
        .isEqualTo(200);
    runJobs();
    assertThat(assignee(doc, "two")).isEqualTo(u2 + "/");
  }

  // ------------------------------------------------------------------ 결재

  @Test
  void approvalStepFollowsTheResultAndRollsBackTheDecision() {
    UUID approver = user("ap");
    String fallback = group(approver);
    String template = template();
    create(
        "sys_approval_template_line",
        Map.of(
            "template",
            template,
            "order",
            1,
            "kind",
            "approve",
            "approver_type",
            "user",
            "approvers",
            userName(approver),
            "rule",
            "one"));
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [
               {"id": "ask", "steps": [
                 {"id": "ok", "type": "approval", "template": "%s",
                  "on_approved": {"values": {"state": "{{steps.ok.result}}", "priority": "{{record.title}}"}},
                  "on_rejected": {"values": {"state": "rejected"}, "go_to_stage": "ask"}}]},
               {"id": "after", "steps": [
                 {"id": "set", "type": "action", "action": "update_record",
                  "inputs": {"values": {"note": "{{steps.ok.last_approver}}"}}}]}],
             "protected_fields": []}
            """
                .formatted(table, name(template, "sys_approval_template")));
    allowRead(approver);
    // 승인 결과 값(priority)이 숫자가 아니면 결정도 저장되지 않는다
    String doc = create(table, Map.of("title", "abc"));
    runJobs();
    assertThat(runStates(wf)).containsExactly("waiting");
    String request =
        text("SELECT sys_id::text FROM sys_approval_request WHERE document = '" + doc + "'");
    String token = login(approver);
    MvcTestResult failed =
        send(
            "POST",
            "/api/v1/approval/" + approval(request, approver) + "/approve",
            Map.of(),
            token);
    assertThat(status(failed)).as(body(failed)).isEqualTo(400);
    assertThat(text("SELECT state FROM sys_approval_request WHERE sys_id = '" + request + "'"))
        .isEqualTo("pending");

    // 반려 → 같은 단계로 돌아가 다시 결재 요청
    MvcTestResult reject =
        send(
            "POST",
            "/api/v1/approval/" + approval(request, approver) + "/reject",
            Map.of("comments", "no"),
            token);
    assertThat(status(reject)).as(body(reject)).isEqualTo(204);
    assertThat(value(doc, "state")).isEqualTo("rejected");
    runJobs();
    List<String> requests =
        list(
            "SELECT state FROM sys_approval_request WHERE document = '"
                + doc
                + "' ORDER BY sys_created_on");
    assertThat(requests).containsExactly("rejected", "pending");

    // 실행을 다시 시작(restart)하는 대신 레코드를 지우면 진행 중인 결재와 실행이 취소된다
    String doc2 = create(table, Map.of("title", "7"));
    runJobs();
    String request2 =
        text("SELECT sys_id::text FROM sys_approval_request WHERE document = '" + doc2 + "'");
    MvcTestResult approve =
        send(
            "POST",
            "/api/v1/approval/" + approval(request2, approver) + "/approve",
            Map.of(),
            token);
    assertThat(status(approve)).as(body(approve)).isEqualTo(204);
    assertThat(value(doc2, "state")).isEqualTo("approved");
    assertThat(value(doc2, "priority")).isEqualTo("7");
    runJobs();
    assertThat(value(doc2, "note")).isEqualTo(approver.toString());

    MvcTestResult del = send("DELETE", "/api/v1/table/" + table + "/" + doc, null, admin);
    assertThat(status(del)).as(body(del)).isEqualTo(204);
    assertThat(
            list(
                "SELECT state FROM sys_approval_request WHERE document = '"
                    + doc
                    + "' ORDER BY sys_created_on"))
        .containsExactly("rejected", "cancelled");
    assertThat(runStates(wf)).containsExactlyInAnyOrder("cancelled", "completed");
  }

  // ------------------------------------------------------------------ 모의 실행

  @Test
  void simulationFollowsTheChosenOutcomes() {
    UUID u1 = user("s1");
    String group = group(u1);
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    String definition =
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "steps": [
           {"id": "t", "type": "user_task", "label": "T",
            "assignee": {"type": "group", "value": "%s", "fallback_group": "%s"},
            "outcomes": [{"id": "a", "label": "A", "values": {"state": "a"}},
                         {"id": "b", "label": "B", "values": {"state": "b"}}]},
           {"id": "ok", "type": "approval", "template": "%s",
            "on_rejected": {"values": {"note": "rejected"}}}]}]}
        """
            .formatted(table, name(group), name(group), name(template(), "sys_approval_template"));
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("definition", JSON.readTree(definition));
    req.put("values", Map.of("title", "sim"));
    req.put("outcomes", Map.of("t", "b"));
    req.put("approvals", Map.of("ok", "rejected"));
    MvcTestResult r = send("POST", "/api/v1/workflow/" + wf + "/simulate", req, admin);
    assertThat(status(r)).as(body(r)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(r), "$.result.status"))
        .as(body(r))
        .isEqualTo("completed");
    assertThat((List<String>) JsonPath.read(body(r), "$.result.steps[*].step_id"))
        .containsExactly("s", "t", "ok");
    assertThat(body(r)).contains("\"note\":\"rejected\"").contains("\"state\":\"b\"");
    assertThat(count("sys_workflow_task WHERE workflow = '" + wf + "'")).isZero();
  }

  // ------------------------------------------------------------------ 도움

  // ------------------------------------------------------------------ 업무 화면 (M8.4c-2)

  @Test
  void progressBarHistoryAndStageColumn() {
    UUID u1 = user("p1");
    UUID u2 = user("p2");
    String group = group(u2);
    // 워크플로우가 없을 때 만든 레코드: 폼에 워크플로우 영역이 없다
    String before = create(table, Map.of("title", "B"));
    assertThat(formFlag(before)).isFalse();

    workflowWith(
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [
           {"id": "triage", "label": "Triage", "steps": [
             {"id": "t1", "type": "user_task", "label": "Check",
              "assignee": {"type": "user", "value": "%s", "fallback_group": "%s"},
              "outcomes": [{"id": "ok", "label": "OK"}]}]},
           {"id": "work", "label": "Work", "steps": [
             {"id": "t2", "type": "user_task", "label": "Fix",
              "assignee": {"type": "group", "value": "%s", "fallback_group": "%s"},
              "outcomes": [{"id": "fixed", "label": "Fixed"}]}]},
           {"id": "done", "label": "Done", "steps": []}]}
        """
            .formatted(table, userName(u1), name(group), name(group), name(group)));
    // 게시된 워크플로우가 있는 테이블이면 실행 없는 레코드도 영역을 보인다
    assertThat(formFlag(before)).isTrue();
    String doc = create(table, Map.of("title", "P1"));
    runJobs();

    String status = body(send("GET", "/api/v1/workflow/record/" + table + "/" + doc, null, admin));
    assertThat((List<String>) JsonPath.read(status, "$.result.progress.stages[*].state"))
        .containsExactly("current", "pending", "pending");
    assertThat((String) JsonPath.read(status, "$.result.progress.stages[0].assignee"))
        .isEqualTo(userName(u1));
    assertThat((String) JsonPath.read(status, "$.result.progress.status")).isEqualTo("waiting");

    assertThat(status(complete(openTask(doc), login(u1), Map.of("outcome", "ok")))).isEqualTo(200);
    runJobs();
    status = body(send("GET", "/api/v1/workflow/record/" + table + "/" + doc, null, admin));
    assertThat((List<String>) JsonPath.read(status, "$.result.progress.stages[*].state"))
        .containsExactly("done", "current", "pending");
    assertThat((String) JsonPath.read(status, "$.result.progress.stages[0].completed_by"))
        .isEqualTo(userName(u1));
    assertThat((String) JsonPath.read(status, "$.result.progress.stages[0].completed_on"))
        .isNotNull();
    assertThat((String) JsonPath.read(status, "$.result.progress.stages[1].assignee"))
        .isEqualTo(name(group));

    // 진행 기록: 단계 진입과 끝낸 작업 (스텝 입력·출력 없음)
    String history =
        body(send("GET", "/api/v1/workflow/record/" + table + "/" + doc + "/history", null, admin));
    assertThat((List<String>) JsonPath.read(history, "$.result.runs[0].entries[*].type"))
        .containsExactly("stage", "task", "stage");
    assertThat((String) JsonPath.read(history, "$.result.runs[0].entries[1].outcome"))
        .isEqualTo("OK");
    assertThat(history).doesNotContain("inputs").doesNotContain("outputs");

    // 목록의 현재 단계: 읽을 수 있는 레코드만
    Map<String, Object> ask = Map.of("table", table, "ids", List.of(doc, before));
    String stages = body(send("POST", "/api/v1/workflow/stages", ask, admin));
    assertThat((Map<String, String>) JsonPath.read(stages, "$.result.stages"))
        .containsExactly(Map.entry(doc, "Work"));
    String noRead = body(send("POST", "/api/v1/workflow/stages", ask, login(u2)));
    assertThat((Map<String, String>) JsonPath.read(noRead, "$.result.stages")).isEmpty();
    assertThat(
            status(
                send(
                    "GET",
                    "/api/v1/workflow/record/" + table + "/" + doc + "/history",
                    null,
                    login(u2))))
        .isEqualTo(404);

    // 목록 컬럼으로 고를 수 있고 저장된다
    String bundle = body(send("GET", "/api/v1/ui/list/" + table, null, admin));
    assertThat((List<String>) JsonPath.read(bundle, "$.result.available_fields[*].field"))
        .contains("$workflow_stage");
    String view = text("SELECT sys_id::text FROM sys_ui_view WHERE name = 'default'");
    create(
        "sys_ui_list",
        Map.of(
            "table",
            table,
            "view",
            view,
            "columns",
            List.of(Map.of("field", "title"), Map.of("field", "$workflow_stage"))));
    bundle = body(send("GET", "/api/v1/ui/list/" + table, null, admin));
    assertThat((List<String>) JsonPath.read(bundle, "$.result.columns[*].field"))
        .containsExactly("title", "$workflow_stage");
    assertThat((Boolean) JsonPath.read(bundle, "$.result.columns[1].sortable")).isFalse();
  }

  private boolean formFlag(String doc) {
    MvcTestResult r = send("GET", "/api/v1/ui/form/" + table + "?sys_id=" + doc, null, admin);
    assertThat(status(r)).as(body(r)).isEqualTo(200);
    return JsonPath.read(body(r), "$.result.tabs.workflow");
  }

  private String workflowWith(String definition) {
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    MvcTestResult d = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("definition", JSON.readTree(definition));
    body.put("mod_count", JsonPath.read(body(d), "$.result.mod_count"));
    MvcTestResult s = send("PUT", "/api/v1/workflow/" + wf + "/draft", body, admin);
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).as(body(p)).isEqualTo(201);
    return wf;
  }

  private MvcTestResult complete(String task, String token, Map<String, Object> body) {
    return send("POST", "/api/v1/workflow/task/" + task + "/complete", body, token);
  }

  private String openTask(String doc) {
    return text(
        "SELECT sys_id::text FROM sys_workflow_task WHERE document = '"
            + doc
            + "' AND state = 'open'");
  }

  private String assignee(String doc) {
    return text(
        "SELECT coalesce(assigned_to::text, '') || '/' || coalesce(assignment_group::text, '')"
            + " FROM sys_workflow_task WHERE document = '"
            + doc
            + "'");
  }

  private String assignee(String doc, String step) {
    return text(
        "SELECT coalesce(assigned_to::text, '') || '/' || coalesce(assignment_group::text, '')"
            + " FROM sys_workflow_task WHERE document = '"
            + doc
            + "' AND step_id = '"
            + step
            + "'");
  }

  /** 진행 중 작업 수를 늘리기 위한 다른 실행의 작업 */
  private void insertOpenTask(UUID user) {
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "INSERT INTO sys_workflow_task (sys_id, sys_created_by, sys_updated_by, run,"
                        + " workflow, step_id, label, state, assigned_to) VALUES (?, 'test', 'test',"
                        + " ?, ?, 'x', 'busy', 'open', ?)")
                .param(UUID.randomUUID())
                .param(UUID.randomUUID())
                .param(UUID.randomUUID())
                .param(user)
                .update());
  }

  private String template() {
    return create(
        "sys_approval_template",
        Map.of("name", unique("tpl"), "table_name", table, "subject", "Approve ${title}"));
  }

  private String approval(String request, UUID approver) {
    return text(
        "SELECT sys_id::text FROM sys_approval WHERE request = '"
            + request
            + "' AND approver = '"
            + approver
            + "' AND state = 'requested'");
  }

  private void runJobs() {
    JobHandler handler =
        handlers.stream()
            .filter(h -> h.type().equals(WorkflowEngine.TYPE))
            .findFirst()
            .orElseThrow();
    for (int guard = 0; guard < 500; guard++) {
      List<Map<String, Object>> ready =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql(
                          "SELECT sys_id, payload::text AS payload, sys_created_by AS actor FROM sys_job"
                              + " WHERE state = 'ready' AND type = ? ORDER BY sequence LIMIT 1")
                      .param(WorkflowEngine.TYPE)
                      .query()
                      .listOfRows());
      if (ready.isEmpty()) {
        return;
      }
      Map<String, Object> row = ready.getFirst();
      Job job =
          new Job(
              (UUID) row.get("sys_id"),
              WorkflowEngine.TYPE,
              WorkflowEngine.TYPE,
              (String) row.get("payload"),
              UUID.randomUUID(),
              1,
              1,
              null,
              (String) row.get("actor"),
              null,
              0,
              null);
      tenantJdbc.inTenant(
          TENANT,
          j -> {
            handler.run(RecordContext.system(TENANT, (String) row.get("actor")), job);
            j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?")
                .param(row.get("sys_id"))
                .update();
            return null;
          });
    }
    throw new AssertionError("workflow jobs did not finish");
  }

  /** 사용자에게 테스트 테이블 읽기를 연다 */
  private void allowRead(UUID user) {
    String roleName = "wfr_" + UUID.randomUUID().toString().substring(0, 6);
    UUID role = records.insert(SYSTEM, "sys_user_role", Map.of("name", roleName)).sysId();
    records.insert(SYSTEM, "sys_user_has_role", Map.of("user", user, "role", role));
    for (String name : List.of(table, table + ".*")) {
      UUID acl =
          records
              .insert(
                  SYSTEM,
                  "sys_security_acl",
                  Map.of(
                      "name",
                      name,
                      "type",
                      name.endsWith("*") ? "field" : "record",
                      "operation",
                      "read"))
              .sysId();
      records.insert(SYSTEM, "sys_security_acl_role", Map.of("acl", acl, "role", role));
    }
  }

  /** 모든 로그인 사용자에게 테스트 테이블 읽기와 한 필드 쓰기를 연다 (Role 없는 ACL) */
  private void allowWrite(String element) {
    for (String[] a :
        List.of(
            new String[] {table, "record", "read"},
            new String[] {table + ".*", "field", "read"},
            new String[] {table, "record", "write"},
            new String[] {table + "." + element, "field", "write"})) {
      records.insert(
          SYSTEM, "sys_security_acl", Map.of("name", a[0], "type", a[1], "operation", a[2]));
    }
  }

  private List<String> runStates(String wf) {
    return list(
        "SELECT status FROM sys_workflow_run WHERE workflow = '" + wf + "' ORDER BY started_on");
  }

  private String value(String doc, String field) {
    return text("SELECT " + field + "::text FROM " + table + " WHERE sys_id = '" + doc + "'");
  }

  private void field(String element, String type, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>(extra);
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    create("sys_dictionary", v);
  }

  private UUID user(String prefix) {
    String name = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> v = new HashMap<>();
    v.put("user_name", name);
    v.put("name", prefix);
    v.put("password_hash", PASSWORD);
    v.put("email", name + "@example.com");
    return records.insert(SYSTEM, "sys_user", v).sysId();
  }

  private String group(UUID... members) {
    String id = create("sys_user_group", Map.of("name", unique("grp")));
    for (UUID m : members) {
      create("sys_user_grmember", Map.of("group", id, "user", m.toString()));
    }
    return id;
  }

  private String name(String group) {
    return name(group, "sys_user_group");
  }

  private String name(String id, String t) {
    return text("SELECT name FROM " + t + " WHERE sys_id = '" + id + "'");
  }

  private String userName(UUID user) {
    return text("SELECT user_name FROM sys_user WHERE sys_id = '" + user + "'");
  }

  private static String unique(String prefix) {
    return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  private String login(UUID user) {
    return TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD);
  }

  private String create(String t, Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/" + t, values, admin);
    assertThat(status(r)).as(body(r)).isEqualTo(201);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String doc, Map<String, Object> values) {
    MvcTestResult r = send("PATCH", "/api/v1/table/" + table + "/" + doc, values, admin);
    assertThat(status(r)).as(body(r)).isEqualTo(200);
  }

  private MvcTestResult send(String method, String uri, Object payload, String token) {
    return mvc.method(HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(payload == null ? "" : JSON.writeValueAsString(payload))
        .exchange();
  }

  private long count(String from) {
    return tenantJdbc.inTenant(
        TENANT, j -> j.sql("SELECT count(*) FROM " + from).query(Long.class).single());
  }

  private String text(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).optional().orElse(null));
  }

  private List<String> list(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).list());
  }

  private static int status(MvcTestResult r) {
    return r.getResponse().getStatus();
  }

  private static String body(MvcTestResult r) {
    return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }
}
