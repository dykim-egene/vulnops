package com.vulnops.platform.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.event.EventService;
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
 * P-13 M8.4d-4a 사용자 정의 액션: 입력·출력 전달과 기본값, 워크플로우 게시 때 버전 고정, 오류와 try, 게시 전 검사, 액션만 시험(롤백), 사용 중
 * 삭제·이름 변경 금지, 권한, Update Set 캡처, 테넌트 격리
 */
class WorkflowCustomActionTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-action-pw-1";
  private static final List<String> JOB_TYPES = List.of(WorkflowEngine.TYPE);

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Autowired MockMvcTester mvc;
  @Autowired com.vulnops.tenant.TenantProvisioner provisioner;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired EventService events;
  @Autowired List<JobHandler> handlers;

  private static boolean provisioned;
  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_wfa_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow action test"));
    field("title", "string", Map.of());
    field("note", "string", Map.of());
    field("kind", "string", Map.of());
    field("due", "glide_date_time", Map.of());
    field("state", "string", Map.of());
  }

  private static final String ACTION_DEF =
      """
      {"inputs": [{"name": "title", "type": "string", "mandatory": true},
                  {"name": "prefix", "type": "string", "default": "%s"}],
       "steps": [{"id": "make", "type": "action", "action": "script",
                  "inputs": {"inputs": {"t": "{{inputs.title}}", "p": "{{inputs.prefix}}"},
                             "outputs": ["ticket"],
                             "script": "outputs.ticket = inputs.p + inputs.t;"}}],
       "outputs": [{"name": "ticket", "type": "string", "value": "{{steps.make.ticket}}"}]}
      """;

  private static final String CALLER =
      """
      {"trigger": {"type": "record_created", "table": "%s"},
       "stages": [{"id": "s", "label": "S", "steps": [
         {"id": "call", "type": "custom_action", "action": "%s", "inputs": {"title": "{{record.title}}"}},
         {"id": "set", "type": "action", "action": "update_record",
          "inputs": {"values": {"note": "{{steps.call.ticket}}"}}}]}]}
      """;

  // ------------------------------------------------------------------ 실행

  @Test
  void actionPassesInputsAndOutputsAndWorkflowsKeepTheVersionTheyPublished() {
    String name = actionName();
    String action = action(name);
    publishAction(action, ACTION_DEF.formatted("T-"));
    String wf = workflowWith(CALLER.formatted(table, name));
    String version =
        text("SELECT current_version::text FROM sys_workflow WHERE sys_id = '" + wf + "'");
    assertThat(
            text("SELECT actions::text FROM sys_workflow_version WHERE sys_id = '" + version + "'"))
        .isEqualTo("[\"" + name + "\"]");
    assertThat(
            text(
                "SELECT definition #>> '{stages,0,steps,0,version}' FROM sys_workflow_version WHERE sys_id = '"
                    + version
                    + "'"))
        .isEqualTo("1");

    String first = create(table, Map.of("title", "one"));
    runJobs();
    assertThat(value(first, "note")).isEqualTo("T-one");
    assertThat(count("sys_workflow_run WHERE action_version IS NOT NULL AND status = 'completed'"))
        .isGreaterThanOrEqualTo(1);

    // 새 액션 버전은 워크플로우를 다시 게시할 때까지 쓰지 않는다
    publishAction(action, ACTION_DEF.formatted("V2-"));
    String second = create(table, Map.of("title", "two"));
    runJobs();
    assertThat(value(second, "note")).isEqualTo("T-two");
    republish(wf);
    String third = create(table, Map.of("title", "three"));
    runJobs();
    assertThat(value(third, "note")).isEqualTo("V2-three");

    // 목록·사용처
    MvcTestResult list = send("GET", "/api/v1/workflow/action", null, admin);
    assertThat(status(list)).isEqualTo(200);
    assertThat(
            (List<Object>)
                JsonPath.read(body(list), "$.result.actions[?(@.name == '" + name + "')].version"))
        .containsExactly(2);
    assertThat(
            (List<Object>)
                JsonPath.read(body(list), "$.result.actions[?(@.name == '" + name + "')].used_by"))
        .containsExactly(1);
    MvcTestResult usage = send("GET", "/api/v1/workflow/action/" + action + "/usage", null, admin);
    assertThat((String) JsonPath.read(body(usage), "$.result.workflows[0].sys_id")).isEqualTo(wf);

    // 게시한 워크플로우가 부르는 동안 지우거나 이름을 바꿀 수 없다
    MvcTestResult del = send("DELETE", "/api/v1/table/sys_workflow_action/" + action, null, admin);
    assertThat(status(del)).as(body(del)).isEqualTo(409);
    MvcTestResult rename =
        send(
            "PATCH",
            "/api/v1/table/sys_workflow_action/" + action,
            Map.of("name", unique("x").replace('-', '_')),
            admin);
    assertThat(status(rename)).as(body(rename)).isEqualTo(409);
    assertThat(body(del)).contains("WORKFLOW_ACTION_IN_USE");

    // 게시한 버전은 Update Set에 캡처되고 초안은 캡처되지 않는다
    assertThat(count("sys_update_entry WHERE name LIKE 'sys_workflow_action_version_%'"))
        .isGreaterThanOrEqualTo(2);
    assertThat(count("sys_update_entry WHERE name LIKE 'sys_workflow_action_draft%'")).isZero();
  }

  @Test
  void anActionErrorIsAStepErrorThatTryCatches() {
    String name = actionName();
    String action = action(name);
    publishAction(
        action,
        """
        {"inputs": [], "steps": [{"id": "boom", "type": "action", "action": "script",
                                  "inputs": {"script": "throw new Error('boom');"}}],
         "outputs": []}
        """);
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "guard", "type": "try",
                "steps": [{"id": "call", "type": "custom_action", "action": "%s"}],
                "catch": [{"id": "handled", "type": "action", "action": "update_record",
                           "inputs": {"values": {"note": "caught {{steps.guard.failed_step}}"}}}]},
               {"id": "again", "type": "custom_action", "action": "%s"}]}]}
            """
                .formatted(table, name, name));
    String doc = create(table, Map.of("title", "x"));
    runJobs();
    assertThat(value(doc, "note")).isEqualTo("caught call");
    assertThat(
            text(
                "SELECT status FROM sys_workflow_run WHERE workflow = '"
                    + wf
                    + "' AND parent_run IS NULL"))
        .isEqualTo("error");
    // 액션의 자식 실행 둘 다 오류로 끝났다
    assertThat(
            count(
                "sys_workflow_run WHERE workflow = '"
                    + wf
                    + "' AND action_version IS NOT NULL AND status = 'error'"))
        .isEqualTo(2);
    assertThat(
            text(
                "SELECT error FROM sys_workflow_run WHERE workflow = '"
                    + wf
                    + "' AND parent_run IS NULL"))
        .contains("The action " + name);
  }

  // ------------------------------------------------------------------ 검사

  @Test
  void definitionsAreChecked() {
    String name = actionName();
    String action = action(name);
    int mod =
        JsonPath.read(
            body(send("GET", "/api/v1/workflow/action/" + action + "/draft", null, admin)),
            "$.result.mod_count");
    MvcTestResult saved =
        saveActionDraft(
            action,
            """
            {"inputs": [{"name": "a", "choices": ["x", "y"], "default": "z"}],
             "steps": [{"id": "t", "type": "user_task", "label": "T"},
                       {"id": "w", "type": "action", "action": "log",
                        "inputs": {"message": "{{record.title}} {{variables.a}} {{inputs.a}}"}}],
             "outputs": [{"name": "o", "value": "{{steps.nope.x}}"}, {"name": "p"}]}
            """,
            mod);
    assertThat(status(saved)).as(body(saved)).isEqualTo(200);
    MvcTestResult p =
        send(
            "POST", "/api/v1/workflow/action/" + action + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).isEqualTo(400);
    assertThat(body(p))
        .contains("inputs[0].default")
        .contains("steps[0].type")
        .contains("steps[1].inputs.message")
        .contains("outputs[0].value")
        .contains("outputs[1].value");
    assertThat(body(p)).doesNotContain("{{inputs.a}}");

    String other = action(actionName());
    publishAction(other, ACTION_DEF.formatted("T-"));
    String otherName = text("SELECT name FROM sys_workflow_action WHERE sys_id = '" + other + "'");
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    int wmod =
        JsonPath.read(
            body(send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin)),
            "$.result.mod_count");
    saveDraft(
        wf,
        admin,
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "a", "type": "custom_action", "action": "missing_action"},
           {"id": "b", "type": "custom_action", "action": "%s", "inputs": {"nope": "1"}},
           {"id": "c", "type": "action", "action": "log", "inputs": {"message": "{{steps.b.nope}}"}}]}]}
        """
            .formatted(table, otherName),
        wmod);
    MvcTestResult wp =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(wp)).isEqualTo(400);
    assertThat(body(wp))
        .contains("stages[0].steps[0].action")
        .contains("stages[0].steps[1].inputs.title")
        .contains("stages[0].steps[1].inputs.nope")
        .contains("stages[0].steps[2].inputs.message");
  }

  @Test
  void valuePickerShowsInputsAndEarlierOutputs() {
    String action = action(actionName());
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("definition", JSON.readTree(ACTION_DEF.formatted("T-")));
    MvcTestResult end = send("POST", "/api/v1/workflow/action/" + action + "/values", req, admin);
    assertThat(status(end)).as(body(end)).isEqualTo(200);
    assertThat((List<Object>) JsonPath.read(body(end), "$.result.values[*].path"))
        .contains("inputs.title", "inputs.prefix", "steps.make.ticket", "run.sys_id")
        .noneMatch(v ->
            String.valueOf(v).startsWith("variables.") || String.valueOf(v).startsWith("record."));
    req.put("step", "make");
    MvcTestResult before =
        send("POST", "/api/v1/workflow/action/" + action + "/values", req, admin);
    assertThat((List<Object>) JsonPath.read(body(before), "$.result.values[*].path"))
        .contains("inputs.title")
        .doesNotContain("steps.make.ticket");
  }

  // ------------------------------------------------------------------ 시험

  @Test
  void anActionIsTestedAloneAndInsideAWorkflowWithoutKeepingData() {
    String name = actionName();
    String action = action(name);
    String def =
        """
        {"inputs": [{"name": "title", "type": "string", "mandatory": true}],
         "steps": [{"id": "rec", "type": "action", "action": "create_record",
                    "inputs": {"table": "%s", "values": {"title": "made {{inputs.title}}"}}}],
         "outputs": [{"name": "id", "type": "string", "value": "{{steps.rec.sys_id}}"}]}
        """
            .formatted(table);
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("definition", JSON.readTree(def));
    req.put("inputs", Map.of("title", "alone"));
    MvcTestResult sim = send("POST", "/api/v1/workflow/action/" + action + "/simulate", req, admin);
    assertThat(status(sim)).as(body(sim)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(sim), "$.result.status")).isEqualTo("completed");
    assertThat((String) JsonPath.read(body(sim), "$.result.outputs.id")).isNotBlank();
    assertThat(body(sim)).contains("made alone");
    assertThat(count(table + " WHERE title = 'made alone'")).isZero();
    assertThat(count("sys_workflow WHERE name LIKE 'action_test_%'")).isZero();

    publishAction(action, def);
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    Map<String, Object> wreq = new LinkedHashMap<>();
    wreq.put(
        "definition",
        JSON.readTree(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "call", "type": "custom_action", "action": "%s", "inputs": {"title": "{{record.title}}"}},
               {"id": "say", "type": "action", "action": "log", "inputs": {"message": "id {{steps.call.id}}"}}]}]}
            """
                .formatted(table, name)));
    wreq.put("values", Map.of("title", "inside"));
    MvcTestResult wsim = send("POST", "/api/v1/workflow/" + wf + "/simulate", wreq, admin);
    assertThat(status(wsim)).as(body(wsim)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(wsim), "$.result.status")).isEqualTo("completed");
    assertThat(count(table + " WHERE title IN ('inside', 'made inside')")).isZero();
  }

  // ------------------------------------------------------------------ 권한·격리

  @Test
  void rolesAndTenantsAreRespected() {
    String action = action(actionName());
    UUID designer = user("designer");
    grant(designer, "workflow_admin");
    String token = login(designer);
    assertThat(status(send("GET", "/api/v1/workflow/action", null, token))).isEqualTo(200);
    int mod =
        JsonPath.read(
            body(send("GET", "/api/v1/workflow/action/" + action + "/draft", null, token)),
            "$.result.mod_count");
    MvcTestResult script = saveActionDraft(action, ACTION_DEF.formatted("T-"), mod, token);
    assertThat(status(script)).as(body(script)).isEqualTo(403);
    MvcTestResult plain =
        saveActionDraft(
            action,
            """
            {"inputs": [], "steps": [{"id": "l", "type": "action", "action": "log", "inputs": {"message": "hi"}}],
             "outputs": []}
            """,
            mod,
            token);
    assertThat(status(plain)).as(body(plain)).isEqualTo(200);
    assertThat(
            status(
                send(
                    "POST",
                    "/api/v1/workflow/action/" + action + "/publish",
                    Map.of("notes", "v1"),
                    token)))
        .isEqualTo(403);
    String nobody = login(user("nobody"));
    assertThat(status(send("GET", "/api/v1/workflow/action", null, nobody))).isEqualTo(403);
    assertThat(
            status(
                send(
                    "POST",
                    "/api/v1/table/sys_workflow_action_version",
                    Map.of("action", action),
                    admin)))
        .isEqualTo(403);

    if (!provisioned) {
      provisioner.provision(TenantKey.of(OTHER), "Workflow action isolation", OTHER_PASSWORD);
      provisioned = true;
    }
    String other = TestLogin.bearer(mvc, OTHER, "admin", OTHER_PASSWORD);
    assertThat(status(send("GET", "/api/v1/workflow/action/" + action + "/draft", null, other)))
        .isEqualTo(404);
  }

  private static final String OTHER = "wfaction";
  private static final String OTHER_PASSWORD = "wf-action-admin-pw-1";

  private String actionName() {
    return "act_" + UUID.randomUUID().toString().substring(0, 8).replace('-', '_');
  }

  private String action(String name) {
    return create("sys_workflow_action", Map.of("name", name, "label", name));
  }

  private MvcTestResult saveActionDraft(String action, String definition, int mod) {
    return saveActionDraft(action, definition, mod, admin);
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
    MvcTestResult s = saveActionDraft(action, definition, mod);
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/action/" + action + "/publish", Map.of("notes", "v"), admin);
    assertThat(status(p)).as(body(p)).isEqualTo(201);
  }

  /** 지금 게시한 정의를 초안으로 다시 저장해 게시한다 */
  private void republish(String wf) {
    MvcTestResult d = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    String def = JSON.writeValueAsString((Object) JsonPath.read(body(d), "$.result.definition"));
    MvcTestResult s = saveDraft(wf, admin, def, 0);
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v2"), admin);
    assertThat(status(p)).as(body(p)).isEqualTo(201);
  }

  // ------------------------------------------------------------------ 도움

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
