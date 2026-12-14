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
import java.util.stream.Collectors;
import java.util.stream.IntStream;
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
 * P-13 M8.4d-2a 흐름 제어: switch, for_each(500건), until(100회), wait(시간·날짜 필드·레코드 조건·이벤트, 최대 시간), 반복 안의
 * 단계 이동 금지, try가 반복을 정리, 모의 실행
 */
class WorkflowFlowTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-flow-pw-1";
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
    table = "c_wff_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow flow test"));
    field("title", "string", Map.of());
    field("note", "string", Map.of());
    field("kind", "string", Map.of());
    field("due", "glide_date_time", Map.of());
  }

  // ------------------------------------------------------------------ switch·반복

  @Test
  void switchForEachAndUntil() {
    String a = create(table, Map.of("title", "x", "kind", "batch"));
    String b = create(table, Map.of("title", "x", "kind", "batch"));
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=go"},
             "variables": [{"name": "rounds", "type": "string"}],
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "pick", "type": "switch", "value": "{{record.title}}",
                "cases": [{"equals": "A", "steps": [
                            {"id": "note_a", "type": "action", "action": "update_record",
                             "inputs": {"values": {"note": "case A"}}}]},
                          {"equals": "B", "steps": [
                            {"id": "note_b", "type": "action", "action": "update_record",
                             "inputs": {"values": {"note": "case B"}}}]}],
                "default": [
                  {"id": "note_x", "type": "action", "action": "update_record",
                   "inputs": {"values": {"note": "other"}}}]},
               {"id": "batch", "type": "action", "action": "lookup_records",
                "inputs": {"table": "%s", "query": "kind=batch", "limit": 10}},
               {"id": "each", "type": "for_each", "items": "{{steps.batch.sys_ids}}", "steps": [
                 {"id": "mark", "type": "action", "action": "update_record",
                  "inputs": {"table": "%s", "sys_id": "{{steps.each.item}}",
                             "values": {"note": "seen {{steps.each.index}}"}}}]},
               {"id": "again", "type": "until",
                "conditions": [{"value": "{{steps.again.count}}", "operator": ">=", "compare": "3"}],
                "steps": [
                  {"id": "count", "type": "action", "action": "set_variable",
                   "inputs": {"values": {"rounds": "{{variables.rounds}}+"}}}]}]}]}
            """
                .formatted(table, table, table));
    String doc = create(table, Map.of("title", "B", "kind", "go"));
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "note")).isEqualTo("case B");
    assertThat(List.of(value(a, "note"), value(b, "note")))
        .containsExactlyInAnyOrder("seen 0", "seen 1");
    String context = runContext(wf);
    assertThat((Integer) JsonPath.read(context, "$.steps.each.count")).isEqualTo(2);
    assertThat((Integer) JsonPath.read(context, "$.steps.again.count")).isEqualTo(3);
    assertThat((String) JsonPath.read(context, "$.variables.rounds")).isEqualTo("+++");
    assertThat(runContext(wf)).doesNotContain("\"loops\":{\"");
  }

  @Test
  void loopLimitsAreCaughtByTryAndStageMovesInsideLoopsAreRejected() {
    String list =
        IntStream.rangeClosed(1, 501).mapToObj(String::valueOf).collect(Collectors.joining(","));
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "variables": [{"name": "list", "type": "string"}, {"name": "hit", "type": "string"}],
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "fill", "type": "action", "action": "set_variable",
                "inputs": {"values": {"list": "%s"}}},
               {"id": "guard", "type": "try", "steps": [
                  {"id": "each", "type": "for_each", "items": "{{variables.list}}", "steps": [
                    {"id": "never", "type": "action", "action": "set_variable",
                     "inputs": {"values": {"hit": "yes"}}}]}],
                "catch": [
                  {"id": "spin", "type": "until",
                   "conditions": [{"value": "x", "operator": "=", "compare": "y"}],
                   "steps": [{"id": "noop", "type": "action", "action": "set_variable",
                              "inputs": {"values": {"hit": "spin"}}}]}]}]}]}
            """
                .formatted(table, list));
    create(table, Map.of("title", "x"));
    runJobs();
    assertThat(runStates(wf)).containsExactly("error");
    String error = text("SELECT error FROM sys_workflow_run WHERE workflow = '" + wf + "'");
    assertThat(error).contains("100 rounds");
    assertThat((String) JsonPath.read(runContext(wf), "$.steps.guard.error")).contains("501 items");
    assertThat((String) JsonPath.read(runContext(wf), "$.variables.hit")).isEqualTo("spin");

    String other = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    MvcTestResult check =
        send(
            "POST",
            "/api/v1/workflow/" + other + "/validate",
            Map.of(
                "definition",
                JSON.readTree(
                    """
                    {"trigger": {"type": "record_created", "table": "%s"},
                     "stages": [{"id": "s", "label": "S", "steps": [
                       {"id": "each", "type": "until",
                        "conditions": [{"value": "a", "operator": "=", "compare": "a"}],
                        "steps": [{"id": "back", "type": "go_to_stage", "stage": "s"}]}]}]}
                    """
                        .formatted(table))),
            admin);
    assertThat(body(check)).contains("LOOP_STAGE");
  }

  // ------------------------------------------------------------------ wait

  @Test
  void waitForTimeAndDateField() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "pause", "type": "wait", "mode": "duration", "seconds": 600},
               {"id": "until_due", "type": "wait", "mode": "field", "field": "due"},
               {"id": "done", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "waited {{steps.pause.timed_out}}"}}}]}]}
            """
                .formatted(table));
    String doc = create(table, Map.of("title", "x", "due", "2020-01-01T00:00:00Z"));
    runJobs(List.of(WorkflowEngine.TYPE));
    assertThat(runStates(wf)).containsExactly("waiting");
    assertThat(
            text(
                "SELECT (run_at > now() + interval '9 minutes')::text FROM sys_job"
                    + " WHERE state = 'ready' AND type = '"
                    + WorkflowWake.TYPE
                    + "'"))
        .isEqualTo("true");
    // 시간이 되어 깨우면 다음 wait는 날짜가 지났으므로 바로 지나간다
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "note")).isEqualTo("waited false");
  }

  @Test
  void waitForConditionWakesOnSaveOrTimesOut() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "ready", "type": "wait", "mode": "condition", "condition": "kind=ready",
                "timeout": 3600},
               {"id": "done", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "timed out {{steps.ready.timed_out}}"}}}]}]}
            """
                .formatted(table));
    String first = create(table, Map.of("title", "x"));
    String second = create(table, Map.of("title", "y"));
    runJobs(List.of(WorkflowEngine.TYPE));
    assertThat(runStates(wf)).containsExactly("waiting", "waiting");

    // 조건에 맞게 저장하면 깨운다
    patchRecord(table + "/" + first, Map.of("kind", "ready"));
    // 다른 레코드는 최대 시간이 지나 깨운다
    runJobs();
    assertThat(value(first, "note")).isEqualTo("timed out false");
    assertThat(value(second, "note")).isEqualTo("timed out true");
    assertThat(runStates(wf)).containsExactly("completed", "completed");
  }

  @Test
  void waitForEventOnTheSameRecord() {
    String event = "wf.flow_" + UUID.randomUUID().toString().substring(0, 8);
    create("sysevent_register", Map.of("name", event, "table_name", table));
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "signal", "type": "wait", "mode": "event", "event": "%s", "timeout": 3600},
               {"id": "done", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "event {{steps.signal.timed_out}}"}}}]}]}
            """
                .formatted(table, event));
    String doc = create(table, Map.of("title", "x"));
    String other = create(table, Map.of("title", "y"));
    runJobs(List.of(WorkflowEngine.TYPE));
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          events.fire(
              SYSTEM, event, records.table(SYSTEM, table), UUID.fromString(doc), null, null);
          return null;
        });
    runJobs(List.of(WorkflowEngine.TYPE, "event"));
    assertThat(value(doc, "note")).isEqualTo("event false");
    assertThat(value(other, "note")).isNull();
    assertThat(
            list(
                "SELECT status FROM sys_workflow_run WHERE workflow = '"
                    + wf
                    + "' AND document = '"
                    + other
                    + "'"))
        .containsExactly("waiting");
  }

  @Test
  void simulationPassesWaitsAndCanChooseTimeout() {
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    String definition =
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "pause", "type": "wait", "mode": "duration", "seconds": 86400},
           {"id": "ready", "type": "wait", "mode": "condition", "condition": "kind=ready",
            "timeout": 600},
           {"id": "check", "type": "if", "branches": [
             {"conditions": [{"value": "{{steps.ready.timed_out}}", "operator": "=", "compare": "true"}],
              "steps": [{"id": "late", "type": "action", "action": "log",
                         "inputs": {"message": "late"}}]}]}]}]}
        """
            .formatted(table);
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("definition", JSON.readTree(definition));
    req.put("values", Map.of("title", "sim"));
    req.put("waits", Map.of("ready", "timed_out"));
    MvcTestResult sim = send("POST", "/api/v1/workflow/" + wf + "/simulate", req, admin);
    assertThat(status(sim)).as(body(sim)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(sim), "$.result.status")).isEqualTo("completed");
    assertThat(body(sim)).contains("\"late\"");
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
