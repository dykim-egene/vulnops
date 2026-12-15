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
 * P-13 M8.4e-2a 저장한 시험: 실행·비교(끝 상태·단계·스텝·필드 값), 롤백, 게시 전 실행과 거부, 사용 안 함, 작업 결과별 경로, 권한, Update Set
 * 캡처(마지막 결과는 캡처하지 않음), 워크플로우 삭제
 */
class WorkflowSavedTestTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-test-pw-1";
  private static final List<String> JOB_TYPES = List.of(WorkflowEngine.TYPE);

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
    table = "c_wft_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow saved test"));
    field("note", "string", Map.of());
    field("kind", "string", Map.of());
  }

  /** set(note = done {kind}) */
  private static final String FLOW =
      """
      {"trigger": {"type": "record_created", "table": "%s"},
       "stages": [{"id": "s", "label": "S", "steps": [
         {"id": "set", "type": "action", "action": "update_record",
          "inputs": {"values": {"note": "%s {{record.kind}}"}}}]}]}
      """;

  /** 작업 결과에 따라 갈라진다: ok → good, 그 밖 → bad */
  private static final String TASK_FLOW =
      """
      {"trigger": {"type": "record_created", "table": "%s"},
       "stages": [{"id": "s", "label": "S", "steps": [
         {"id": "review", "type": "user_task", "label": "Review",
          "assignee": {"type": "user", "value": "admin", "fallback_group": "%s"},
          "outcomes": [{"id": "ok", "label": "OK"}, {"id": "no", "label": "No"}]},
         {"id": "route", "type": "if",
          "branches": [{"match": "all",
                        "conditions": [{"value": "{{steps.review.outcome}}", "operator": "=", "compare": "ok"}],
                        "steps": [{"id": "good", "type": "action", "action": "update_record",
                                   "inputs": {"values": {"note": "good"}}}]}],
          "else": [{"id": "bad", "type": "action", "action": "update_record",
                    "inputs": {"values": {"note": "bad"}}}]}]}]}
      """;

  @Test
  void savedTestsRunAgainstTheDraftAndBlockPublishingWhenTheyFail() {
    String wf = workflowWith(FLOW.formatted(table, "done"));
    String test =
        saveTest(
            wf,
            "makes note",
            Map.of("values", Map.of("kind", "a")),
            Map.of(
                "status", "completed",
                "stages", List.of("s"),
                "steps", List.of("set"),
                "values", Map.of("note", "done a")));
    // 시험 레코드는 Update Set에 캡처된다
    assertThat(count("sys_update_entry WHERE name = 'sys_workflow_test_" + test + "'"))
        .isEqualTo(1);

    MvcTestResult run = send("POST", "/api/v1/workflow/" + wf + "/tests/run", null, admin);
    assertThat(status(run)).as(body(run)).isEqualTo(200);
    assertThat((Boolean) JsonPath.read(body(run), "$.result.results[0].passed"))
        .as(body(run))
        .isTrue();
    assertThat(text("SELECT last_result FROM sys_workflow_test WHERE sys_id = '" + test + "'"))
        .isEqualTo("passed");
    // 모의 실행이라 데이터가 남지 않고, 마지막 결과는 Update Set에 남기지 않는다
    assertThat(count(table)).isZero();
    assertThat(
            count(
                "sys_update_entry WHERE name = 'sys_workflow_test_"
                    + test
                    + "' AND payload::text LIKE '%passed%'"))
        .isZero();

    // 초안이 기대와 다르면 실패하고 게시를 거부한다
    saveDraft(wf, admin, FLOW.formatted(table, "changed"), draftMod(wf));
    MvcTestResult failed = send("POST", "/api/v1/workflow/" + wf + "/tests/run", null, admin);
    assertThat((Boolean) JsonPath.read(body(failed), "$.result.results[0].passed")).isFalse();
    assertThat((String) JsonPath.read(body(failed), "$.result.results[0].mismatches[0].path"))
        .isEqualTo("values.note");
    assertThat((String) JsonPath.read(body(failed), "$.result.results[0].mismatches[0].actual"))
        .isEqualTo("changed a");
    MvcTestResult publish =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v2"), admin);
    assertThat(status(publish)).as(body(publish)).isEqualTo(400);
    assertThat((String) JsonPath.read(body(publish), "$.code")).isEqualTo("WORKFLOW_TEST_FAILED");
    assertThat(body(publish)).contains("tests.makes note.values.note");
    assertThat(count("sys_workflow_version WHERE workflow = '" + wf + "'")).isEqualTo(1);
    assertThat(text("SELECT last_result FROM sys_workflow_test WHERE sys_id = '" + test + "'"))
        .isEqualTo("failed");

    // 시험을 쓰지 않으면 게시할 수 있다
    patchRecord("sys_workflow_test/" + test, Map.of("active", false));
    MvcTestResult ok =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v2"), admin);
    assertThat(status(ok)).as(body(ok)).isEqualTo(201);
  }

  @Test
  void expectedPathFollowsTheChosenTaskOutcome() {
    String wf = workflowWith(TASK_FLOW.formatted(table, groupName(group())));
    saveTest(
        wf,
        "approve path",
        Map.of("values", Map.of("kind", "a"), "outcomes", Map.of("review", "ok")),
        Map.of("steps", List.of("review", "good"), "values", Map.of("note", "good")));
    saveTest(
        wf,
        "wrong path",
        Map.of("values", Map.of("kind", "a"), "outcomes", Map.of("review", "no")),
        Map.of("steps", List.of("good")));
    MvcTestResult run = send("POST", "/api/v1/workflow/" + wf + "/tests/run", null, admin);
    assertThat(status(run)).as(body(run)).isEqualTo(200);
    assertThat(
            (List<Boolean>)
                JsonPath.read(body(run), "$.result.results[?(@.name == 'approve path')].passed"))
        .containsExactly(true);
    assertThat(
            (List<Boolean>)
                JsonPath.read(body(run), "$.result.results[?(@.name == 'wrong path')].passed"))
        .containsExactly(false);
    assertThat(
            (List<String>)
                JsonPath.read(
                    body(run), "$.result.results[?(@.name == 'wrong path')].mismatches[0].path"))
        .containsExactly("steps");
  }

  @Test
  void onlyWorkflowAdminsUseTestsAndDeletingTheWorkflowDeletesThem() {
    String wf = workflowWith(FLOW.formatted(table, "done"));
    String test =
        saveTest(wf, "t", Map.of("values", Map.of("kind", "a")), Map.of("status", "completed"));
    UUID plain = user("plain");
    String token = login(plain);
    assertThat(status(send("POST", "/api/v1/workflow/" + wf + "/tests/run", null, token)))
        .isEqualTo(403);
    assertThat(status(send("GET", "/api/v1/table/sys_workflow_test/" + test, null, token)))
        .isIn(403, 404);

    UUID wfAdmin = user("wfadmin");
    grant(wfAdmin, "workflow_admin");
    // 시험은 시험하는 사람의 권한으로 실행한다 (이 테이블에 쓸 권한이 없으면 실패로 나온다)
    MvcTestResult run = send("POST", "/api/v1/workflow/" + wf + "/tests/run", null, login(wfAdmin));
    assertThat(status(run)).as(body(run)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(run), "$.result.results[0].name")).isEqualTo("t");

    MvcTestResult del = send("DELETE", "/api/v1/table/sys_workflow/" + wf, null, admin);
    assertThat(status(del)).as(body(del)).isEqualTo(204);
    assertThat(count("sys_workflow_test WHERE sys_id = '" + test + "'")).isZero();
  }

  // ------------------------------------------------------------------ 도움

  private String saveTest(String wf, String name, Object request, Object expected) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("workflow", wf);
    v.put("name", name);
    v.put("request", request);
    v.put("expected", expected);
    return create("sys_workflow_test", v);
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
