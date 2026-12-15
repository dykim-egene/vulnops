package com.vulnops.platform.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.common.MailRedirect;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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
 * P-13 M8.4e-2b 실제 실행 시험: 속성으로 켜기, admin만, 저장한 초안을 실제로 실행(게시하지 않음), 메일은 시험하는 사람에게만(이어진 작업 포함, 다른
 * 실행에는 새지 않음), 실행 상세의 표시, 대상 레코드 검사
 */
class WorkflowLiveTestTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-live-pw-1";
  private static final List<String> JOB_TYPES = List.of(WorkflowEngine.TYPE);
  private static final String PROPERTY = "vulnops.workflow.live_test_enabled";

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired List<JobHandler> handlers;

  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_wfl_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow live test"));
    field("note", "string", Map.of());
    field("kind", "string", Map.of());
  }

  @AfterEach
  void turnOff() {
    setProperty("false");
  }

  /** note를 바꾸고 u1에게 알림 */
  private static final String FLOW =
      """
      {"trigger": {"type": "record_created", "table": "%s"},
       "stages": [{"id": "s", "label": "S", "steps": [
         {"id": "set", "type": "action", "action": "update_record",
          "inputs": {"values": {"note": "%s {{record.kind}}"}}},
         {"id": "tell", "type": "action", "action": "send_notification",
          "inputs": {"notification": "%s", "users": ["%s"]}}]}]}
      """;

  @Test
  void liveTestRunsTheDraftForRealAndMailsOnlyTheTester() {
    UUID tester = user("tester");
    grant(tester, "admin");
    String testerToken = login(tester);
    UUID u1 = user("rcpt");
    String notification = unique("wf.live");
    create(
        "sysevent_email_action",
        Map.of(
            "name", notification, "send_when", "called", "subject", "Hello", "body", "<p>Hi</p>"));
    // 레코드를 먼저 만들어 게시한 버전이 이 레코드로 시작하지 않게 한다
    String doc = create(table, Map.of("kind", "a"));
    String wf = workflowWith(FLOW.formatted(table, "v1", notification, userName(u1)));
    saveDraft(wf, admin, FLOW.formatted(table, "draft", notification, userName(u1)), draftMod(wf));

    // 꺼져 있으면 409, 버튼도 보이지 않는다
    MvcTestResult off =
        send("POST", "/api/v1/workflow/" + wf + "/live-test", Map.of("sys_id", doc), testerToken);
    assertThat(status(off)).as(body(off)).isEqualTo(409);
    assertThat((String) JsonPath.read(body(off), "$.code"))
        .isEqualTo("WORKFLOW_LIVE_TEST_DISABLED");
    assertThat(
            (Boolean)
                JsonPath.read(
                    body(send("GET", "/api/v1/workflow/live-test", null, testerToken)),
                    "$.result.enabled"))
        .isFalse();

    setProperty("true");
    assertThat(
            (Boolean)
                JsonPath.read(
                    body(send("GET", "/api/v1/workflow/live-test", null, testerToken)),
                    "$.result.enabled"))
        .isTrue();
    // 테이블 트리거는 대상 레코드가 필요하다
    MvcTestResult noRecord =
        send("POST", "/api/v1/workflow/" + wf + "/live-test", Map.of(), testerToken);
    assertThat(status(noRecord)).as(body(noRecord)).isEqualTo(400);

    MvcTestResult started =
        send("POST", "/api/v1/workflow/" + wf + "/live-test", Map.of("sys_id", doc), testerToken);
    assertThat(status(started)).as(body(started)).isEqualTo(200);
    String run = JsonPath.read(body(started), "$.result.run");
    runJobs();

    // 게시하지 않은 초안이 실제로 실행된다
    assertThat(value(doc, "note")).isEqualTo("draft a");
    assertThat(count("sys_workflow_version WHERE workflow = '" + wf + "'")).isEqualTo(1);
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("completed");
    assertThat(text("SELECT live_test_by::text FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo(tester.toString());
    assertThat(
            text(
                "SELECT coalesce(version::text, 'none') FROM sys_workflow_run WHERE sys_id = '"
                    + run
                    + "'"))
        .isEqualTo("none");
    // 메일은 시험하는 사람에게만, 원래 받을 사람은 제목에
    String rcpt = userName(u1) + "@example.com";
    assertThat(count("sys_email WHERE address = '" + rcpt + "'")).isZero();
    assertThat(list("SELECT subject FROM sys_email WHERE recipient = '" + tester + "'"))
        .containsExactly("[Live test to " + rcpt + "] Hello");
    // 메일 발송 작업도 표시를 이어 받는다
    assertThat(count("sys_job WHERE mail_to = '" + tester + "'")).isPositive();

    // 실행 상세: 시험한 사람과 시험한 정의, 버전은 없다
    MvcTestResult detail = send("GET", "/api/v1/workflow/run/" + run, null, testerToken);
    assertThat(status(detail)).as(body(detail)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(detail), "$.result.live_test_by"))
        .isEqualTo(userName(tester));
    assertThat(body(detail)).doesNotContain("\"version\"");
    assertThat(body(detail)).contains("draft {{record.kind}}");

    // 표시는 다른 실행에 새지 않는다: 게시한 버전의 실행은 원래 받을 사람에게 보낸다
    String other = create(table, Map.of("kind", "b"));
    runJobs();
    assertThat(value(other, "note")).isEqualTo("v1 b");
    assertThat(list("SELECT subject FROM sys_email WHERE address = '" + rcpt + "'"))
        .containsExactly("Hello");
  }

  @Test
  void onlyAdminsMayRunLiveTests() {
    setProperty("true");
    UUID designer = user("designer");
    grant(designer, "workflow_admin");
    String doc = create(table, Map.of("kind", "a"));
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "set", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "x"}}}]}]}
            """
                .formatted(table));
    MvcTestResult denied =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/live-test",
            Map.of("sys_id", doc),
            login(designer));
    assertThat(status(denied)).as(body(denied)).isEqualTo(403);
    assertThat(
            (Boolean)
                JsonPath.read(
                    body(send("GET", "/api/v1/workflow/live-test", null, login(designer))),
                    "$.result.enabled"))
        .isFalse();
    assertThat(count("sys_workflow_run WHERE workflow = '" + wf + "'")).isZero();
  }

  @Test
  void approvalMailsOfALiveTestGoOnlyToTheTester() {
    UUID tester = user("tester");
    grant(tester, "admin");
    UUID a1 = user("ap1");
    UUID a2 = user("ap2");
    allowRead(a1);
    allowRead(a2);
    String tpl = unique("tpl");
    String template =
        create(
            "sys_approval_template",
            Map.of("name", tpl, "table_name", table, "subject", "Approve ${kind}"));
    approvalLine(template, 1, a1);
    approvalLine(template, 2, a2);
    String doc = create(table, Map.of("kind", "a"));
    String wf =
        draftOnly(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "ok", "type": "approval", "template": "%s"},
               {"id": "set", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "{{steps.ok.result}}"}}}]}]}
            """
                .formatted(table, tpl));
    setProperty("true");
    String run = startLiveTest(wf, doc, login(tester));
    runJobs(APPROVAL_JOBS);
    String request =
        text("SELECT sys_id::text FROM sys_approval_request WHERE document = '" + doc + "'");
    assertOnlyTesterMailed(tester, a1, 1);

    // 1차 승인은 결재자의 요청에서 처리되고 2차 결재자에게 알린다
    approve(request, a1);
    runJobs(APPROVAL_JOBS);
    assertOnlyTesterMailed(tester, a2, 1);

    // 기한 지남 알림은 여러 결재 문서를 함께 처리하는 작업이 보낸다
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "UPDATE sys_approval_line SET due_on = now() - interval '1 hour'"
                        + " WHERE request = ? AND state = 'pending'")
                .param(UUID.fromString(request))
                .update());
    JobHandler due = handler("approval_due");
    due.run(
        SYSTEM,
        new Job(
            UUID.randomUUID(),
            due.type(),
            due.type(),
            "{}",
            UUID.randomUUID(),
            1,
            1,
            null,
            "system",
            null,
            0,
            null));
    runJobs(APPROVAL_JOBS);
    assertOnlyTesterMailed(tester, a2, 2);

    approve(request, a2);
    runJobs(APPROVAL_JOBS);
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("completed");
    assertThat(value(doc, "note")).isEqualTo("approved");
    assertThat(count("sys_email WHERE address IN ('" + address(a1) + "', '" + address(a2) + "')"))
        .isZero();
  }

  @Test
  void branchesSubflowsAndCustomActionsStayInTheLiveTest() {
    UUID tester = user("tester");
    grant(tester, "admin");
    UUID u1 = user("rcpt");
    String notification = unique("wf.live");
    create(
        "sysevent_email_action",
        Map.of(
            "name", notification, "send_when", "called", "subject", "Hello", "body", "<p>Hi</p>"));
    String tell =
        """
        {"id": "%s", "type": "action", "action": "send_notification",
         "inputs": {"notification": "%s", "users": ["%s"]}}
        """;
    String sub = unique("sub");
    workflowWith(
        sub,
        """
        {"trigger": {"type": "subflow", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "mark", "type": "action", "action": "update_record",
            "inputs": {"values": {"kind": "sub"}}}, %s]}]}
        """
            .formatted(table, tell.formatted("subtell", notification, userName(u1))));
    String action = "act_" + UUID.randomUUID().toString().substring(0, 8);
    publishAction(
        create("sys_workflow_action", Map.of("name", action, "label", action)),
        """
        {"inputs": [{"name": "t", "type": "string"}],
         "steps": [%s, {"id": "make", "type": "action", "action": "script",
                    "inputs": {"inputs": {"t": "{{inputs.t}}"}, "outputs": ["r"],
                               "script": "outputs.r = 'act-' + inputs.t;"}}],
         "outputs": [{"name": "r", "type": "string", "value": "{{steps.make.r}}"}]}
        """
            .formatted(tell.formatted("acttell", notification, userName(u1))));
    String doc = create(table, Map.of("kind", "a"));
    String wf =
        draftOnly(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "variables": [{"name": "left", "type": "string"}],
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "both", "type": "parallel", "mode": "all", "branches": [
                 {"steps": [{"id": "l", "type": "action", "action": "set_variable",
                             "inputs": {"values": {"left": "L"}}}]},
                 {"steps": [%s]}]},
               {"id": "call", "type": "subflow", "workflow": "%s"},
               {"id": "act", "type": "custom_action", "action": "%s", "inputs": {"t": "x"}},
               {"id": "after", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "{{variables.left}}/{{steps.act.r}}"}}}]}]}
            """
                .formatted(
                    table, tell.formatted("partell", notification, userName(u1)), sub, action));
    setProperty("true");
    String run = startLiveTest(wf, doc, login(tester));
    runJobs();

    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("completed");
    assertThat(value(doc, "note")).isEqualTo("L/act-x");
    assertThat(value(doc, "kind")).isEqualTo("sub");
    String children = "sys_workflow_run WHERE parent_run = '" + run + "'";
    assertThat(count(children)).isEqualTo(4);
    assertThat(count(children + " AND live_test_by = '" + tester + "' AND status = 'completed'"))
        .isEqualTo(4);
    // 갈래는 시험한 정의, subflow는 자기 게시 버전
    assertThat(count(children + " AND definition IS NOT NULL")).isEqualTo(2);
    assertThat(count(children + " AND version IS NOT NULL")).isEqualTo(1);
    assertThat(count(children + " AND action_version IS NOT NULL")).isEqualTo(1);
    assertOnlyTesterMailed(tester, u1, 3);
  }

  /** 시험 실행은 버전이 없다: 진행 중에 대상 레코드를 저장할 수 있고, 시험한 정의의 보호 필드를 지킨다 */
  @Test
  void recordCanBeSavedWhileALiveTestWaitsAndProtectedFieldsApply() {
    UUID tester = user("tester");
    grant(tester, "admin");
    String doc = create(table, Map.of("kind", "a", "note", "n"));
    String wf =
        draftOnly(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "review", "type": "user_task", "label": "Review",
                "assignee": {"type": "user", "value": "admin", "fallback_group": "%s"},
                "outcomes": [{"id": "ok", "label": "OK"}]}]}],
             "protected_fields": ["kind"]}
            """
                .formatted(table, groupName(group())));
    setProperty("true");
    String run = startLiveTest(wf, doc, login(tester));
    runJobs();
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("waiting");
    MvcTestResult save =
        send("PATCH", "/api/v1/table/" + table + "/" + doc, Map.of("note", "edited"), admin);
    assertThat(status(save)).as(body(save)).isEqualTo(200);
    MvcTestResult locked =
        send("PATCH", "/api/v1/table/" + table + "/" + doc, Map.of("kind", "b"), admin);
    assertThat(status(locked)).as(body(locked)).isEqualTo(409);
    assertThat((String) JsonPath.read(body(locked), "$.code")).isEqualTo("WORKFLOW_PROTECTED");
  }

  private static final List<String> APPROVAL_JOBS = List.of(WorkflowEngine.TYPE, "approval_notify");

  private void approvalLine(String template, int order, UUID approver) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("template", template);
    v.put("order", order);
    v.put("kind", "approve");
    v.put("approver_type", "user");
    v.put("approvers", userName(approver));
    v.put("rule", "one");
    create("sys_approval_template_line", v);
  }

  private void approve(String request, UUID approver) {
    MvcTestResult r =
        send(
            "POST",
            "/api/v1/approval/" + approval(request, approver) + "/approve",
            Map.of(),
            login(approver));
    assertThat(status(r)).as(body(r)).isEqualTo(204);
  }

  private String address(UUID user) {
    return userName(user) + "@example.com";
  }

  /** 원래 받을 사람에게는 한 통도 가지 않고, 그 사람 몫의 메일이 시험하는 사람에게 갔다 */
  private void assertOnlyTesterMailed(UUID tester, UUID original, int mails) {
    assertThat(count("sys_email WHERE address = '" + address(original) + "'"))
        .as("mails to the original recipient")
        .isZero();
    assertThat(
            count(
                "sys_email WHERE recipient = '"
                    + tester
                    + "' AND subject LIKE '[Live test to "
                    + address(original)
                    + "]%'"))
        .isEqualTo(mails);
  }

  /** 한 번도 게시하지 않은 워크플로우 */
  private String draftOnly(String definition) {
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    MvcTestResult s = saveDraft(wf, admin, definition, draftMod(wf));
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    return wf;
  }

  private String startLiveTest(String wf, String doc, String token) {
    MvcTestResult r =
        send("POST", "/api/v1/workflow/" + wf + "/live-test", Map.of("sys_id", doc), token);
    assertThat(status(r)).as(body(r)).isEqualTo(200);
    return JsonPath.read(body(r), "$.result.run");
  }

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

  private String approval(String request, UUID approver) {
    return text(
        "SELECT sys_id::text FROM sys_approval WHERE request = '"
            + request
            + "' AND approver = '"
            + approver
            + "' AND state = 'requested'");
  }

  private MvcTestResult saveActionDraft(String action, String definition, int mod, String token) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("definition", JSON.readTree(definition));
    body.put("mod_count", mod);
    return send("PUT", "/api/v1/workflow/action/" + action + "/draft", body, token);
  }

  private void publishAction(String action, String definition) {
    int mod =
        JsonPath.read(
            body(send("GET", "/api/v1/workflow/action/" + action + "/draft", null, admin)),
            "$.result.mod_count");
    MvcTestResult s = saveActionDraft(action, definition, mod, admin);
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/action/" + action + "/publish", Map.of("notes", "v"), admin);
    assertThat(status(p)).as(body(p)).isEqualTo(201);
  }

  private void setProperty(String value) {
    String id = text("SELECT sys_id::text FROM sys_properties WHERE name = '" + PROPERTY + "'");
    patchRecord("sys_properties/" + id, Map.of("value", value));
  }

  private int draftMod(String wf) {
    return JsonPath.read(
        body(send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin)), "$.result.mod_count");
  }

  private String workflowWith(String definition) {
    return workflowWith(unique("wf"), definition);
  }

  private String workflowWith(String name, String definition) {
    String wf = create("sys_workflow", Map.of("name", name, "table_name", table));
    MvcTestResult d = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    int mod = JsonPath.read(body(d), "$.result.mod_count");
    MvcTestResult s = saveDraft(wf, admin, definition, mod);
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).as(body(p)).isEqualTo(201);
    return wf;
  }

  private MvcTestResult saveDraft(String wf, String token, String definition, int modCount) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("definition", JSON.readTree(definition));
    body.put("mod_count", modCount);
    return send("PUT", "/api/v1/workflow/" + wf + "/draft", body, token);
  }

  private void runJobs() {
    runJobs(JOB_TYPES, 500);
  }

  private void runJobs(List<String> types) {
    runJobs(types, 500);
  }

  /** 등록된 작업을 차례로 실행한다 (실행 시각은 무시). EXTERNAL 작업은 트랜잭션 밖에서 */
  private void runJobs(List<String> types, int max) {
    for (int n = 0; n < max; n++) {
      List<Map<String, Object>> ready =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql(
                          "SELECT sys_id, type, payload::text AS payload, sys_created_by AS actor, mail_to"
                              + " FROM sys_job"
                              + " WHERE state = 'ready' AND type = ANY(?) ORDER BY sequence LIMIT 1")
                      .param(types.toArray(String[]::new))
                      .query()
                      .listOfRows());
      if (ready.isEmpty()) {
        return;
      }
      Map<String, Object> row = ready.getFirst();
      String type = (String) row.get("type");
      JobHandler handler = handler(type);
      Job job =
          new Job(
              (UUID) row.get("sys_id"),
              type,
              type,
              (String) row.get("payload"),
              UUID.randomUUID(),
              1,
              1,
              null,
              (String) row.get("actor"),
              null,
              0,
              null,
              (UUID) row.get("mail_to"));
      RecordContext ctx = RecordContext.system(TENANT, (String) row.get("actor"));
      MailRedirect.run(
          job.mailTo(),
          () -> {
            if (handler.mode() == JobHandler.Mode.TRANSACTIONAL) {
              tenantJdbc.inTenant(
                  TENANT,
                  j -> {
                    handler.run(ctx, job);
                    return null;
                  });
            } else {
              handler.run(ctx, job);
            }
          });
      tenantJdbc.inTenant(
          TENANT,
          j ->
              j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?")
                  .param(row.get("sys_id"))
                  .update());
    }
    if (max >= 500) {
      throw new AssertionError("workflow jobs did not finish");
    }
  }

  private JobHandler handler(String type) {
    return handlers.stream().filter(h -> h.type().equals(type)).findFirst().orElseThrow();
  }

  private String stepOutputs(String wf, String step) {
    return text(
        "SELECT s.outputs::text FROM sys_workflow_step_run s JOIN sys_workflow_run r ON r.sys_id ="
            + " s.run WHERE r.workflow = '"
            + wf
            + "' AND s.step_id = '"
            + step
            + "' AND s.status IN ('completed', 'error') ORDER BY s.sys_created_on DESC LIMIT 1");
  }

  private String runContext(String wf) {
    return text("SELECT context::text FROM sys_workflow_run WHERE workflow = '" + wf + "'");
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

  private String group(UUID... members) {
    String id = create("sys_user_group", Map.of("name", unique("grp")));
    for (UUID m : members) {
      create("sys_user_grmember", Map.of("group", id, "user", m.toString()));
    }
    return id;
  }

  private String groupName(String id) {
    return text("SELECT name FROM sys_user_group WHERE sys_id = '" + id + "'");
  }

  private String task(String doc, String step, String column) {
    return text(
        "SELECT coalesce("
            + column
            + "::text, '') FROM sys_workflow_task WHERE document = '"
            + doc
            + "' AND step_id = '"
            + step
            + "' ORDER BY sys_created_on DESC LIMIT 1");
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

  private void grant(UUID user, String role) {
    UUID id =
        UUID.fromString(text("SELECT sys_id::text FROM sys_user_role WHERE name = '" + role + "'"));
    records.insert(SYSTEM, "sys_user_has_role", Map.of("user", user, "role", id));
  }

  private String userName(UUID user) {
    return text("SELECT user_name FROM sys_user WHERE sys_id = '" + user + "'");
  }

  private String login(UUID user) {
    return TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD);
  }

  private static String unique(String prefix) {
    return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
  }

  private String create(String t, Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/" + t, values, admin);
    assertThat(status(r)).as(body(r)).isEqualTo(201);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patchRecord(String path, Map<String, Object> values) {
    MvcTestResult r = send("PATCH", "/api/v1/table/" + path, values, admin);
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
