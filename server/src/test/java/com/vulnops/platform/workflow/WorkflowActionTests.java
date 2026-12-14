package com.vulnops.platform.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.rest.outbound.RestMessageService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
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
 * P-13 M8.4d-1 기본 액션과 오류 처리: 스크립트(실행 사용자·외부 호출 금지·샌드박스·편집 권한·구문 검사), REST(트랜잭션 밖 호출·값 추출·멱등 키·
 * needs_check), 알림·이벤트·로그·담당자 지정·변수, 재시도·계속·try, 처리하지 못한 오류 알림
 */
class WorkflowActionTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-action-pw-1";
  private static final List<String> JOB_TYPES =
      List.of(WorkflowEngine.TYPE, WorkflowOutbound.TYPE, WorkflowOutbound.SAFE_TYPE);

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
  private HttpServer server;
  private final List<String> received = new CopyOnWriteArrayList<>();
  private volatile int status = 201;

  @BeforeEach
  void setUp() throws IOException {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_wfa_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow action test"));
    field("title", "string", Map.of());
    field("note", "string", Map.of());
    field("assigned_to", "reference", Map.of("reference", "sys_user"));
    field("assignment_group", "reference", Map.of("reference", "sys_user_group"));
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/tickets", this::ticket);
    server.start();
    setProperty(RestMessageService.PROP_ALLOWLIST, "127.0.0.1");
  }

  @AfterEach
  void tearDown() {
    server.stop(0);
  }

  // ------------------------------------------------------------------ 스크립트

  @Test
  void scriptStepUsesInputsRunsAsTheRunUserAndCannotCallOut() {
    UUID plain = user("run");
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "calc", "type": "action", "action": "script", "run_as_system": true,
                "inputs": {"inputs": {"title": "{{record.title}}", "n": 2},
                           "outputs": ["text", "user", "blocked"],
                           "script": "outputs.text = inputs.title + '-' + (inputs.n * 3);\\noutputs.user = gs.getUserName();\\nvar r = new RestMessage('global.Nope', 'get').execute();\\noutputs.blocked = r.getErrorCode();"}},
               {"id": "escape", "type": "action", "action": "script",
                "on_error": {"action": "continue"},
                "inputs": {"script": "Java.type('java.lang.Runtime').getRuntime();"}},
               {"id": "keep", "type": "action", "action": "set_variable",
                "inputs": {"values": {"result": "{{steps.calc.text}}", "why": "{{steps.escape.error}}"}}}]}],
             "variables": [{"name": "result", "type": "string"}, {"name": "why", "type": "string"}]}
            """
                .formatted(table));
    patchRecord("sys_workflow/" + wf, Map.of("run_as", plain.toString()));
    String doc = create(table, Map.of("title", "T1"));
    runJobs();

    assertThat(runStates(wf)).containsExactly("completed");
    String out = stepOutputs(wf, "calc");
    assertThat((String) JsonPath.read(out, "$.text")).isEqualTo("T1-6");
    assertThat((String) JsonPath.read(out, "$.user")).isEqualTo(userName(plain));
    assertThat((String) JsonPath.read(out, "$.blocked")).isEqualTo("NOT_ALLOWED");
    String context = runContext(wf);
    assertThat((String) JsonPath.read(context, "$.variables.result")).isEqualTo("T1-6");
    assertThat((String) JsonPath.read(context, "$.variables.why")).isNotBlank();
    assertThat(doc).isNotNull();
  }

  @Test
  void changingScriptStepsNeedsScriptAdminAndSyntaxErrorsBlockPublish() {
    UUID editor = user("ed");
    grant(editor, "workflow_admin");
    String token = login(editor);
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    String script =
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "x", "type": "action", "action": "script", "inputs": {"script": "%s"}}]}]}
        """;
    MvcTestResult denied = saveDraft(wf, token, script.formatted(table, "outputs.a = 1;"), 0);
    assertThat(status(denied)).as(body(denied)).isEqualTo(403);
    assertThat(body(denied)).contains("WORKFLOW_SCRIPT_ROLE");

    // 스크립트가 없는 변경은 된다
    String noScript =
        """
        {"trigger": {"type": "record_created", "table": "%s"}, "stages": []}
        """
            .formatted(table);
    assertThat(status(saveDraft(wf, token, noScript, 0))).isEqualTo(200);

    // 구문 오류는 검사에서 막는다
    MvcTestResult check =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/validate",
            Map.of("definition", JSON.readTree(script.formatted(table, "if ("))),
            admin);
    assertThat(body(check)).contains("SCRIPT_SYNTAX");
  }

  // ------------------------------------------------------------------ REST

  @Test
  void restStepCallsOutsideTheTransactionAndExtractsValues() {
    String api = restMessage("POST");
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "call", "type": "action", "action": "rest",
                "inputs": {"api": "%s", "function": "create", "params": {"title": "{{record.title}}"},
                           "extract": {"ticket": "/id"}}},
               {"id": "save", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "{{steps.call.values.ticket}}"}}}]}]}
            """
                .formatted(table, api));
    String doc = create(table, Map.of("title", "Disk"));
    // 엔진 작업은 호출을 등록하고 기다린다 (호출은 트랜잭션 밖의 별도 작업)
    runJobs(List.of(WorkflowEngine.TYPE));
    assertThat(runStates(wf)).containsExactly("waiting");
    assertThat(received).isEmpty();
    assertThat(
            text(
                "SELECT type FROM sys_job WHERE state = 'ready' AND group_key = 'workflow:' ||"
                    + " (SELECT sys_id::text FROM sys_workflow_run WHERE workflow = '"
                    + wf
                    + "')"))
        .isEqualTo(WorkflowOutbound.TYPE);

    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "note")).isEqualTo("T-Disk");
    assertThat(received).hasSize(1);
    assertThat(received.getFirst()).startsWith("POST ").contains("Idempotency-Key=");
  }

  @Test
  void failedRestCallStopsTheRunAndNotifiesWorkflowAdmins() {
    UUID watcher = user("wa");
    grant(watcher, "workflow_admin");
    status = 500;
    String api = restMessage("GET");
    String name = unique("failing");
    String wf =
        workflowWith(
            name,
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "call", "type": "action", "action": "rest",
                "inputs": {"api": "%s", "function": "create"}}]}]}
            """
                .formatted(table, api));
    create(table, Map.of("title", "x"));
    runJobs();
    assertThat(runStates(wf)).containsExactly("error");
    assertThat(text("SELECT error FROM sys_workflow_run WHERE workflow = '" + wf + "'"))
        .contains("HTTP 500");
    assertThat(
            count(
                "sys_email WHERE recipient = '"
                    + watcher
                    + "' AND table_name = 'sys_workflow_run' AND subject LIKE '%"
                    + name
                    + "%'"))
        .isEqualTo(1);
  }

  @Test
  void interruptedUnsafeRestCallLeavesTheRunNeedingCheck() {
    String api = restMessage("POST");
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "call", "type": "action", "action": "rest",
                "inputs": {"api": "%s", "function": "create"}}]}]}
            """
                .formatted(table, api));
    create(table, Map.of("title", "x"));
    runJobs(List.of(WorkflowEngine.TYPE));
    // 호출 중 서버가 꺼졌다: 작업 큐가 다시 보내지 않고 needs_check로 남긴 상태
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("UPDATE sys_job SET state = 'needs_check' WHERE state = 'ready' AND type = ?")
                .param(WorkflowOutbound.TYPE)
                .update());
    JobHandler handler = handler(WorkflowOutbound.TYPE);
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          handler.reconcile(j);
          return null;
        });
    assertThat(runStates(wf)).containsExactly("needs_check");
    assertThat(received).isEmpty();
  }

  @Test
  void retryingAPostNeedsSafeToResend() {
    String api = restMessage("POST");
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    String def =
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "call", "type": "action", "action": "rest",
            "on_error": {"action": "retry", "attempts": 3, "interval": 30},
            "inputs": {"api": "%s", "function": "create"%s}}]}]}
        """;
    MvcTestResult unsafe =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/validate",
            Map.of("definition", JSON.readTree(def.formatted(table, api, ""))),
            admin);
    assertThat(body(unsafe)).contains("RETRY_UNSAFE");
    MvcTestResult safe =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/validate",
            Map.of(
                "definition", JSON.readTree(def.formatted(table, api, ", \"retry_safe\": true"))),
            admin);
    assertThat(body(safe)).doesNotContain("RETRY_UNSAFE");
  }

  // ------------------------------------------------------------------ 오류 처리

  @Test
  void retryThenTryCatchHandlesTheError() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "guard", "type": "try",
                "steps": [
                  {"id": "boom", "type": "action", "action": "script",
                   "on_error": {"action": "retry", "attempts": 2, "interval": 10},
                   "inputs": {"script": "throw new Error('boom');"}},
                  {"id": "never", "type": "action", "action": "update_record",
                   "inputs": {"values": {"note": "not reached"}}}],
                "catch": [
                  {"id": "handled", "type": "action", "action": "update_record",
                   "inputs": {"values": {"note": "caught {{steps.guard.failed_step}}"}}}]},
               {"id": "after", "type": "action", "action": "log",
                "inputs": {"level": "warn", "message": "after {{steps.guard.error}}"}}]}]}
            """
                .formatted(table));
    String doc = create(table, Map.of("title", "x"));
    runJobs(List.of(WorkflowEngine.TYPE), 1);
    // 첫 실패: 나중에 다시 실행하도록 등록했다
    assertThat(
            list(
                "SELECT s.status FROM sys_workflow_step_run s JOIN sys_workflow_run r ON r.sys_id = s.run"
                    + " WHERE r.workflow = '"
                    + wf
                    + "' AND s.step_id = 'boom'"))
        .containsExactly("retrying");
    assertThat(
            text(
                "SELECT (run_at > now())::text FROM sys_job WHERE state = 'ready' AND type = '"
                    + WorkflowEngine.TYPE
                    + "' ORDER BY sequence DESC LIMIT 1"))
        .isEqualTo("true");
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "note")).isEqualTo("caught boom");
    assertThat(
            text(
                "SELECT message FROM syslog WHERE level = 'warn' AND source LIKE 'workflow:%/after'"
                    + " ORDER BY sys_created_on DESC LIMIT 1"))
        .startsWith("after ")
        .contains("boom");
  }

  // ------------------------------------------------------------------ 알림·이벤트·담당자

  @Test
  void notificationEventAndAssignment() {
    UUID to = user("to");
    UUID member = user("mem");
    String group = create("sys_user_group", Map.of("name", unique("grp")));
    create("sys_user_grmember", Map.of("group", group, "user", member.toString()));
    String groupName = text("SELECT name FROM sys_user_group WHERE sys_id = '" + group + "'");
    String notification = unique("wf.called");
    create(
        "sysevent_email_action",
        Map.of(
            "name",
            notification,
            "send_when",
            "called",
            "variables",
            "[{\"name\":\"ticket\"}]",
            "subject",
            "Ticket ${var.ticket}",
            "body",
            "<p>${var.ticket}</p>"));
    String event = "wf.event_" + UUID.randomUUID().toString().substring(0, 8);
    create("sysevent_register", Map.of("name", event));
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "who", "type": "action", "action": "assign",
                "inputs": {"assignee": {"type": "group", "value": "%s", "pick": "least_busy",
                                        "fallback_group": "%s"}}},
               {"id": "mail", "type": "action", "action": "send_notification",
                "inputs": {"notification": "%s", "users": ["%s", "{{steps.who.assigned_to}}"],
                           "variables": {"ticket": "{{record.title}}"}}},
               {"id": "ev", "type": "action", "action": "fire_event",
                "inputs": {"event": "%s", "parm1": "{{record.title}}"}}]}]}
            """
                .formatted(table, groupName, groupName, notification, userName(to), event));
    String doc = create(table, Map.of("title", "T-77"));
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "assigned_to")).isEqualTo(member.toString());
    assertThat(value(doc, "assignment_group")).isEqualTo(group);
    assertThat(count("sys_email WHERE subject = 'Ticket T-77'")).isEqualTo(2);
    assertThat((Integer) JsonPath.read(stepOutputs(wf, "mail"), "$.emails")).isEqualTo(2);
    assertThat(count("sysevent WHERE name = '" + event + "' AND parm1 = 'T-77'")).isEqualTo(1);
  }

  @Test
  @SuppressWarnings("unchecked")
  void simulationAnswersRestCallsWithoutSendingThem() {
    String api = restMessage("POST");
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "call", "type": "action", "action": "rest",
                "inputs": {"api": "%s", "function": "create"}}]}]}
            """
                .formatted(table, api));
    MvcTestResult sim =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/simulate",
            Map.of("values", Map.of("title", "sim")),
            admin);
    assertThat(status(sim)).as(body(sim)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(sim), "$.result.status")).isEqualTo("completed");
    assertThat(
            (List<Integer>)
                JsonPath.read(body(sim), "$.result.steps[?(@.step_id == 'call')].outputs.status"))
        .containsExactly(200);
    assertThat(received).isEmpty();
  }

  // ------------------------------------------------------------------ 도움

  private void ticket(HttpExchange ex) throws IOException {
    String key = ex.getRequestHeaders().getFirst("Idempotency-Key");
    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    received.add(ex.getRequestMethod() + " " + ex.getRequestURI() + " Idempotency-Key=" + key);
    String title = ex.getRequestURI().getQuery();
    byte[] out =
        ("{\"id\":\"T-"
                + (title == null ? "" : title.replace("title=", ""))
                + "\","
                + "\"body\":"
                + JSON.writeValueAsString(body)
                + "}")
            .getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(status, out.length);
    ex.getResponseBody().write(out);
    ex.close();
  }

  /** {@code global.이름} 메시지와 함수 {@code create} */
  private String restMessage(String method) {
    String name = "wfa_" + UUID.randomUUID().toString().substring(0, 8);
    String id =
        create(
            "sys_rest_message",
            Map.of("name", name, "endpoint", "http://127.0.0.1:" + server.getAddress().getPort()));
    create(
        "sys_rest_message_fn",
        Map.of(
            "rest_message",
            id,
            "name",
            "create",
            "http_method",
            method,
            "path",
            "/tickets",
            "query",
            "{\"title\": \"${title}\"}"));
    return "global." + name;
  }

  private void setProperty(String name, String value) {
    String id = text("SELECT sys_id::text FROM sys_properties WHERE name = '" + name + "'");
    patchRecord("sys_properties/" + id, Map.of("value", value));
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
                          "SELECT sys_id, type, payload::text AS payload, sys_created_by AS actor FROM sys_job"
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
              null);
      RecordContext ctx = RecordContext.system(TENANT, (String) row.get("actor"));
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
