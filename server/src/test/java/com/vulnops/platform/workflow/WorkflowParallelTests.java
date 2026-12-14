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
 * P-13 M8.4d-2b 자식 실행: parallel(all·any, 출력·변수 합치기, 갈래 오류와 try, 남은 갈래 취소), subflow(입력·출력, 게시 전 검사),
 * 부모 취소 시 자식 취소, 모의 실행
 */
class WorkflowParallelTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-par-pw-1";
  private static final List<String> JOB_TYPES =
      List.of(WorkflowEngine.TYPE, WorkflowWake.TYPE, "event");

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired EventService events;
  @Autowired List<JobHandler> handlers;

  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_wfp_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow parallel test"));
    field("title", "string", Map.of());
    field("note", "string", Map.of());
    field("kind", "string", Map.of());
    field("due", "glide_date_time", Map.of());
  }

  // ------------------------------------------------------------------ parallel

  @Test
  void parallelAllMergesBranchOutputsAndChangedVariables() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=go"},
             "variables": [{"name": "left", "type": "string"}, {"name": "right", "type": "string"},
                           {"name": "keep", "type": "string"}],
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "init", "type": "action", "action": "set_variable",
                "inputs": {"values": {"keep": "parent"}}},
               {"id": "both", "type": "parallel", "mode": "all", "branches": [
                 {"steps": [
                   {"id": "l", "type": "action", "action": "set_variable",
                    "inputs": {"values": {"left": "L {{variables.keep}}"}}}]},
                 {"steps": [
                   {"id": "r", "type": "action", "action": "set_variable",
                    "inputs": {"values": {"right": "R"}}},
                   {"id": "rec", "type": "action", "action": "update_record",
                    "inputs": {"values": {"note": "from branch"}}}]}]},
               {"id": "after", "type": "action", "action": "update_record",
                "inputs": {"values": {"title": "{{variables.left}}/{{variables.right}}/{{variables.keep}}/{{steps.both.completed}}"}}}]}]}
            """
                .formatted(table));
    String doc = create(table, Map.of("title", "x", "kind", "go"));
    runJobs();
    assertThat(parentState(wf)).isEqualTo("completed");
    assertThat(childStates(wf)).containsExactly("completed", "completed");
    assertThat(value(doc, "title")).isEqualTo("L parent/R/parent/2");
    assertThat(value(doc, "note")).isEqualTo("from branch");
    // 진행 기록·진행 표시줄에는 부모 실행만 보인다
    MvcTestResult history =
        send("GET", "/api/v1/workflow/record/" + table + "/" + doc + "/history", null, admin);
    assertThat(status(history)).as(body(history)).isEqualTo(200);
    assertThat((List<?>) JsonPath.read(body(history), "$.result.runs")).hasSize(1);
  }

  @Test
  void parallelAnyCancelsTheOtherBranches() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=go"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "race", "type": "parallel", "mode": "any", "branches": [
                 {"steps": [
                   {"id": "slow", "type": "wait", "mode": "condition", "condition": "kind=never",
                    "timeout": 600}]},
                 {"steps": [
                   {"id": "fast", "type": "action", "action": "log",
                    "inputs": {"message": "fast"}}]}]},
               {"id": "after", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "first {{steps.race.first}}"}}}]}]}
            """
                .formatted(table));
    String doc = create(table, Map.of("title", "x", "kind", "go"));
    runJobs();
    assertThat(parentState(wf)).isEqualTo("completed");
    assertThat(childStates(wf)).containsExactlyInAnyOrder("cancelled", "completed");
    assertThat(value(doc, "note")).isEqualTo("first 1");
  }

  @Test
  void branchErrorCancelsOthersAndGoesToTry() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=go"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "guard", "type": "try",
                "steps": [
                  {"id": "par", "type": "parallel", "branches": [
                    {"steps": [
                      {"id": "slow", "type": "wait", "mode": "condition", "condition": "kind=never",
                       "timeout": 600}]},
                    {"steps": [
                      {"id": "boom", "type": "action", "action": "script",
                       "inputs": {"script": "throw new Error('boom');"}}]}]}],
                "catch": [
                  {"id": "handled", "type": "action", "action": "update_record",
                   "inputs": {"values": {"note": "caught {{steps.guard.failed_step}}"}}}]}]}]}
            """
                .formatted(table));
    String doc = create(table, Map.of("title", "x", "kind", "go"));
    runJobs();
    assertThat(parentState(wf)).isEqualTo("completed");
    assertThat(childStates(wf)).containsExactlyInAnyOrder("cancelled", "error");
    assertThat(value(doc, "note")).isEqualTo("caught par");
  }

  @Test
  void deletingTheRecordCancelsChildRuns() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=go"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "par", "type": "parallel", "branches": [
                 {"steps": [{"id": "a", "type": "wait", "mode": "duration", "seconds": 3600}]},
                 {"steps": [{"id": "b", "type": "wait", "mode": "duration", "seconds": 3600}]}]}]}]}
            """
                .formatted(table));
    String doc = create(table, Map.of("title", "x", "kind", "go"));
    runJobs(List.of(WorkflowEngine.TYPE));
    assertThat(parentState(wf)).isEqualTo("waiting");
    assertThat(childStates(wf)).containsExactly("waiting", "waiting");
    MvcTestResult r = send("DELETE", "/api/v1/table/" + table + "/" + doc, null, admin);
    assertThat(status(r)).as(body(r)).isEqualTo(204);
    assertThat(parentState(wf)).isEqualTo("cancelled");
    assertThat(childStates(wf)).containsExactly("cancelled", "cancelled");
    runJobs();
    assertThat(parentState(wf)).isEqualTo("cancelled");
  }

  @Test
  void stageMovesAndEndInsideBranchesAreRejected() {
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    MvcTestResult d = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    int mod = JsonPath.read(body(d), "$.result.mod_count");
    MvcTestResult s =
        saveDraft(
            wf,
            admin,
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "par", "type": "parallel", "branches": [
                 {"steps": [{"id": "go", "type": "go_to_stage", "stage": "t"}]},
                 {"steps": [{"id": "stop", "type": "end"}]}]}]},
               {"id": "t", "label": "T", "steps": []}]}
            """
                .formatted(table),
            mod);
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).as(body(p)).isEqualTo(400);
    assertThat(body(p))
        .contains("stages[0].steps[0].branches[1].steps[0]")
        .contains("A parallel branch cannot end the workflow")
        .contains("A step inside a parallel branch cannot move to another stage");
  }

  // ------------------------------------------------------------------ subflow

  @Test
  void subflowPassesInputsAndReturnsOutputs() {
    String sub = unique("sub");
    workflowWith(
        sub,
        """
        {"trigger": {"type": "subflow", "table": "%s", "outputs": ["answer"]},
         "variables": [{"name": "question", "type": "string", "mandatory": true},
                       {"name": "answer", "type": "string"}],
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "think", "type": "action", "action": "set_variable",
            "inputs": {"values": {"answer": "{{variables.question}}!"}}},
           {"id": "mark", "type": "action", "action": "update_record",
            "inputs": {"values": {"note": "sub ran"}}}]}]}
        """
            .formatted(table));
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=go"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "call", "type": "subflow", "workflow": "%s",
                "inputs": {"question": "{{record.title}}"}},
               {"id": "after", "type": "action", "action": "update_record",
                "inputs": {"values": {"title": "{{steps.call.answer}}"}}}]}]}
            """
                .formatted(table, sub));
    String doc = create(table, Map.of("title", "hello", "kind", "go"));
    runJobs();
    assertThat(parentState(wf)).isEqualTo("completed");
    assertThat(value(doc, "title")).isEqualTo("hello!");
    assertThat(value(doc, "note")).isEqualTo("sub ran");
    // subflow 트리거는 레코드 저장으로 시작하지 않는다
    assertThat(
            count(
                "sys_workflow_run r JOIN sys_workflow w ON w.sys_id = r.workflow WHERE w.name = '"
                    + sub
                    + "' AND r.parent_run IS NULL"))
        .isZero();

    // 없는 하위 워크플로우·없는 입력·빠진 필수 입력
    String bad = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    MvcTestResult d = send("GET", "/api/v1/workflow/" + bad + "/draft", null, admin);
    int mod = JsonPath.read(body(d), "$.result.mod_count");
    saveDraft(
        bad,
        admin,
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "a", "type": "subflow", "workflow": "no_such_flow"},
           {"id": "b", "type": "subflow", "workflow": "%s", "inputs": {"other": "x"}}]}]}
        """
            .formatted(table, sub),
        mod);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/" + bad + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).isEqualTo(400);
    assertThat(body(p))
        .contains("No published subflow named no_such_flow")
        .contains("stages[0].steps[1].inputs.question")
        .contains("stages[0].steps[1].inputs.other");
  }

  @Test
  void subflowErrorFailsTheParentStep() {
    String sub = unique("sub");
    workflowWith(
        sub,
        """
        {"trigger": {"type": "subflow"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "boom", "type": "action", "action": "script",
            "inputs": {"script": "throw new Error('inner');"}}]}]}
        """);
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=go"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "call", "type": "subflow", "workflow": "%s"}]}]}
            """
                .formatted(table, sub));
    create(table, Map.of("title", "x", "kind", "go"));
    runJobs();
    assertThat(parentState(wf)).isEqualTo("error");
    assertThat(
            text(
                "SELECT error FROM sys_workflow_run WHERE workflow = '"
                    + wf
                    + "' AND parent_run IS NULL"))
        .contains("The subflow ended as error")
        .contains("inner");
  }

  @Test
  void simulationRunsBranchesAndSubflows() {
    String sub = unique("sub");
    workflowWith(
        sub,
        """
        {"trigger": {"type": "subflow", "outputs": ["out"]},
         "variables": [{"name": "out", "type": "string"}],
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "set", "type": "action", "action": "set_variable",
            "inputs": {"values": {"out": "done"}}}]}]}
        """);
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    String definition =
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "par", "type": "parallel", "branches": [
             {"steps": [{"id": "a", "type": "action", "action": "log", "inputs": {"message": "a"}}]},
             {"steps": [{"id": "call", "type": "subflow", "workflow": "%s"}]}]},
           {"id": "after", "type": "action", "action": "log",
            "inputs": {"message": "got {{steps.call.out}}"}}]}]}
        """
            .formatted(table, sub);
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("definition", JSON.readTree(definition));
    req.put("values", Map.of("title", "sim"));
    MvcTestResult sim = send("POST", "/api/v1/workflow/" + wf + "/simulate", req, admin);
    assertThat(status(sim)).as(body(sim)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(sim), "$.result.status")).isEqualTo("completed");
    assertThat(body(sim)).contains("got done");
    assertThat(count("sys_workflow_run WHERE workflow = '" + wf + "'")).isZero();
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
    return text(
        "SELECT context::text FROM sys_workflow_run WHERE workflow = '"
            + wf
            + "' AND parent_run IS NULL");
  }

  /** 부모 실행 상태 */
  private String parentState(String wf) {
    return text(
        "SELECT status FROM sys_workflow_run WHERE workflow = '" + wf + "' AND parent_run IS NULL");
  }

  /** 자식 실행 상태 (시작 순서) */
  private List<String> childStates(String wf) {
    return list(
        "SELECT c.status FROM sys_workflow_run c JOIN sys_workflow_run p ON p.sys_id = c.parent_run"
            + " WHERE p.workflow = '"
            + wf
            + "' ORDER BY c.started_on, c.position");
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
