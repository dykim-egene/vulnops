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
 * P-13 M8.4e-1 실행 관리: 상세, 실패한 스텝부터 재시도(앞 스텝은 다시 실행하지 않음), 건너뛰기, 취소, 이유 필수·조작 기록, 권한, 비활성 실행 사용자, 보존
 * 기간, 테넌트 격리
 */
class WorkflowRunManagementTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-run-pw-1";
  private static final List<String> JOB_TYPES = List.of(WorkflowEngine.TYPE);
  private static final String OTHER = "wfrun";
  private static final String OTHER_PASSWORD = "wf-run-admin-pw-1";

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Autowired MockMvcTester mvc;
  @Autowired com.vulnops.tenant.TenantProvisioner provisioner;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired List<JobHandler> handlers;

  private static boolean provisioned;
  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_wfr_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow run test"));
    field("note", "string", Map.of());
    field("kind", "string", Map.of());
    field("state", "string", Map.of());
  }

  /** first(기록) → check(state가 ok가 아니면 실패) → last(기록) */
  private static final String FLOW =
      """
      {"trigger": {"type": "record_created", "table": "%s"},
       "stages": [{"id": "s", "label": "S", "steps": [
         {"id": "first", "type": "action", "action": "script",
          "inputs": {"inputs": {"k": "{{record.kind}}"}, "outputs": ["n"],
                     "script": "outputs.n = 'x' + inputs.k;"}},
         {"id": "check", "type": "action", "action": "script",
          "inputs": {"inputs": {"s": "{{record.state}}"}, "outputs": ["ok"],
                     "script": "if (inputs.s !== 'ok') { throw new Error('not ready'); } outputs.ok = 'yes';"}},
         {"id": "last", "type": "action", "action": "update_record",
          "inputs": {"values": {"note": "finished {{steps.check.ok}}"}}}]}]}
      """;

  // ------------------------------------------------------------------ 재시도

  @Test
  void retryRunsFromTheFailedStepWithoutRunningEarlierStepsAgain() {
    String wf = workflowWith(FLOW.formatted(table));
    String doc = create(table, Map.of("kind", "a"));
    runJobs();
    String run = runOf(doc);
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("error");

    MvcTestResult d = send("GET", "/api/v1/workflow/run/" + run, null, admin);
    assertThat(status(d)).as(body(d)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(d), "$.result.status")).isEqualTo("error");
    assertThat((String) JsonPath.read(body(d), "$.result.workflow")).isEqualTo(wf);
    assertThat((Integer) JsonPath.read(body(d), "$.result.version")).isEqualTo(1);
    assertThat((String) JsonPath.read(body(d), "$.result.definition.stages[0].id")).isEqualTo("s");
    assertThat((List<String>) JsonPath.read(body(d), "$.result.steps[*].step_id"))
        .contains("first", "check");
    assertThat((Boolean) JsonPath.read(body(d), "$.result.operations.retry")).isTrue();
    assertThat((Boolean) JsonPath.read(body(d), "$.result.operations.skip")).isTrue();
    assertThat((String) JsonPath.read(body(d), "$.result.operations.skip_step")).isEqualTo("check");
    assertThat((Boolean) JsonPath.read(body(d), "$.result.operations.cancel")).isTrue();

    // 이유 없이는 조작할 수 없다
    MvcTestResult noReason =
        send("POST", "/api/v1/workflow/run/" + run + "/retry", Map.of(), admin);
    assertThat(status(noReason)).isEqualTo(400);
    assertThat(body(noReason)).contains("reason");

    patchRecord(table + "/" + doc, Map.of("state", "ok"));
    MvcTestResult r =
        send(
            "POST",
            "/api/v1/workflow/run/" + run + "/retry",
            Map.of("reason", "fixed data"),
            admin);
    assertThat(status(r)).as(body(r)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(r), "$.result.status")).isEqualTo("running");
    runJobs();
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("completed");
    assertThat(value(doc, "note")).isEqualTo("finished yes");
    // 앞 스텝은 다시 실행하지 않았다
    assertThat(count("sys_workflow_step_run WHERE run = '" + run + "' AND step_id = 'first'"))
        .isEqualTo(1);
    // 조작 기록: 누가·무엇을·왜
    assertThat(
            text(
                "SELECT run_user || '|' || action || '|' || step_id || '|' || (inputs ->> 'reason')"
                    + " FROM sys_workflow_step_run WHERE run = '"
                    + run
                    + "' AND step_type = 'operation'"))
        .isEqualTo("admin|retry|check|fixed data");

    // 끝난 실행은 다시 시도할 수 없다
    MvcTestResult again =
        send("POST", "/api/v1/workflow/run/" + run + "/retry", Map.of("reason", "again"), admin);
    assertThat(status(again)).isEqualTo(409);
    assertThat((String) JsonPath.read(body(again), "$.code")).isEqualTo("WORKFLOW_RUN_STATE");
  }

  // ------------------------------------------------------------------ 건너뛰기·취소

  @Test
  void skipContinuesWithoutTheStepsOutputsAndCancelEndsTheRun() {
    workflowWith(FLOW.formatted(table));
    String skipped = create(table, Map.of("kind", "a"));
    String cancelled = create(table, Map.of("kind", "b"));
    runJobs();

    String run = runOf(skipped);
    MvcTestResult s =
        send(
            "POST", "/api/v1/workflow/run/" + run + "/skip", Map.of("reason", "not needed"), admin);
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    runJobs();
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("completed");
    // 건너뛴 스텝의 출력은 비어 있다
    assertThat(value(skipped, "note")).startsWith("finished").doesNotContain("yes");
    assertThat(
            count(
                "sys_workflow_step_run WHERE run = '"
                    + run
                    + "' AND step_id = 'check' AND status = 'skipped'"))
        .isEqualTo(1);

    String other = runOf(cancelled);
    MvcTestResult c =
        send("POST", "/api/v1/workflow/run/" + other + "/cancel", Map.of("reason", "dup"), admin);
    assertThat(status(c)).as(body(c)).isEqualTo(200);
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + other + "'"))
        .isEqualTo("cancelled");
    assertThat((Boolean) JsonPath.read(body(c), "$.result.operations.retry")).isFalse();
    assertThat((Boolean) JsonPath.read(body(c), "$.result.operations.cancel")).isFalse();
    MvcTestResult retry =
        send("POST", "/api/v1/workflow/run/" + other + "/retry", Map.of("reason", "x"), admin);
    assertThat(status(retry)).isEqualTo(409);
  }

  // ------------------------------------------------------------------ 권한·사용자

  @Test
  void workflowAdminsSeeRunsButOnlyAdminsChangeThem() {
    workflowWith(FLOW.formatted(table));
    String doc = create(table, Map.of("kind", "a"));
    runJobs();
    String run = runOf(doc);

    UUID wfAdmin = user("wfadmin");
    grant(wfAdmin, "workflow_admin");
    String token = login(wfAdmin);
    MvcTestResult d = send("GET", "/api/v1/workflow/run/" + run, null, token);
    assertThat(status(d)).as(body(d)).isEqualTo(200);
    assertThat((Boolean) JsonPath.read(body(d), "$.result.operations.retry")).isFalse();
    assertThat(
            status(
                send(
                    "POST",
                    "/api/v1/workflow/run/" + run + "/retry",
                    Map.of("reason", "x"),
                    token)))
        .isEqualTo(403);

    UUID plain = user("plain");
    assertThat(status(send("GET", "/api/v1/workflow/run/" + run, null, login(plain))))
        .isEqualTo(403);
  }

  @Test
  void retryIsRefusedWhenTheRunUserIsInactive() {
    workflowWith(FLOW.formatted(table));
    String doc = create(table, Map.of("kind", "a"));
    runJobs();
    String run = runOf(doc);
    UUID inactive = user("gone");
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          j.sql("UPDATE sys_user SET active = false WHERE sys_id = ?").param(inactive).update();
          return j.sql("UPDATE sys_workflow_run SET run_as = ? WHERE sys_id = ?::uuid")
              .param(inactive)
              .param(run)
              .update();
        });
    MvcTestResult r =
        send("POST", "/api/v1/workflow/run/" + run + "/retry", Map.of("reason", "x"), admin);
    assertThat(status(r)).isEqualTo(409);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("WORKFLOW_RUN_USER_INACTIVE");
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("error");
    // 취소는 할 수 있다
    assertThat(
            status(
                send(
                    "POST",
                    "/api/v1/workflow/run/" + run + "/cancel",
                    Map.of("reason", "x"),
                    admin)))
        .isEqualTo(200);
  }

  // ------------------------------------------------------------------ 보존

  @Test
  void finishedRunsAreRemovedAfterTheRetentionPeriodButRunsToCheckAreKept() {
    workflowWith(FLOW.formatted(table));
    String oldDoc = create(table, Map.of("kind", "a", "state", "ok"));
    String checkDoc = create(table, Map.of("kind", "b", "state", "ok"));
    String newDoc = create(table, Map.of("kind", "c", "state", "ok"));
    runJobs();
    String old = runOf(oldDoc);
    String check = runOf(checkDoc);
    String recent = runOf(newDoc);
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          j.sql(
                  "UPDATE sys_workflow_run SET ended_on = now() - interval '200 days'"
                      + " WHERE sys_id IN (?::uuid, ?::uuid)")
              .param(old)
              .param(check)
              .update();
          return j.sql("UPDATE sys_workflow_run SET status = 'needs_check' WHERE sys_id = ?::uuid")
              .param(check)
              .update();
        });
    JobHandler retention = handler("retention_cleanup");
    retention.run(RecordContext.system(TENANT, "system"), job("retention_cleanup"));

    assertThat(count("sys_workflow_run WHERE sys_id = '" + old + "'")).isZero();
    assertThat(count("sys_workflow_step_run WHERE run = '" + old + "'")).isZero();
    assertThat(count("sys_workflow_run WHERE sys_id = '" + check + "'")).isEqualTo(1);
    assertThat(count("sys_workflow_run WHERE sys_id = '" + recent + "'")).isEqualTo(1);
    assertThat(count("sys_workflow_step_run WHERE run = '" + recent + "'")).isPositive();
  }

  // ------------------------------------------------------------------ 테넌트 격리

  @Test
  void otherTenantsCannotSeeOrChangeRuns() {
    workflowWith(FLOW.formatted(table));
    String doc = create(table, Map.of("kind", "a"));
    runJobs();
    String run = runOf(doc);
    if (!provisioned) {
      provisioner.provision(TenantKey.of(OTHER), "Workflow run isolation", OTHER_PASSWORD);
      provisioned = true;
    }
    String other = TestLogin.bearer(mvc, OTHER, "admin", OTHER_PASSWORD);
    assertThat(status(send("GET", "/api/v1/workflow/run/" + run, null, other))).isEqualTo(404);
    assertThat(
            status(
                send(
                    "POST",
                    "/api/v1/workflow/run/" + run + "/cancel",
                    Map.of("reason", "x"),
                    other)))
        .isEqualTo(404);
    assertThat(text("SELECT status FROM sys_workflow_run WHERE sys_id = '" + run + "'"))
        .isEqualTo("error");
  }

  // ------------------------------------------------------------------ 도움

  private String runOf(String doc) {
    return text(
        "SELECT sys_id::text FROM sys_workflow_run WHERE document = '"
            + doc
            + "' AND parent_run IS NULL");
  }

  private static Job job(String type) {
    return new Job(
        UUID.randomUUID(),
        type,
        type,
        "{}",
        UUID.randomUUID(),
        1,
        1,
        null,
        "system",
        null,
        0,
        null);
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
