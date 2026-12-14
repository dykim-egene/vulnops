package com.vulnops.platform.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.event.EventService;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.ScheduleSource;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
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
 * P-13 M8.4d-3a 트리거: 예약(일정을 작업 큐에 알림, 레코드 없이·조건에 맞는 레코드마다, 상한, 실행 사용자 필수), 이벤트(레코드·조건·parm, 레코드
 * 없이), 게시 전 검사, 모의 실행
 */
class WorkflowTriggerTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-trg-pw-1";
  private static final List<String> JOB_TYPES = List.of(WorkflowEngine.TYPE, "event");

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
    table = "c_wft_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow trigger test"));
    field("title", "string", Map.of());
    field("note", "string", Map.of());
    field("kind", "string", Map.of());
    field("due", "glide_date_time", Map.of());
  }

  // ------------------------------------------------------------------ 예약

  @Test
  void scheduledWorkflowIsPlannedAndStartsForEachMatchingRecord() {
    UUID runAs = user("wftrun");
    String wf =
        workflowWith(
            unique("wf"),
            """
            {"trigger": {"type": "scheduled", "table": "%s", "condition": "kind=go",
                         "schedule": {"type": "weekly", "days_of_week": "1,3", "run_time": "09:30",
                                      "time_zone": "Asia/Seoul"}},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "mark", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "by {{record.title}}"}}}]}]}
            """
                .formatted(table),
            Map.of("run_as", runAs.toString()));
    // 실행 사용자는 admin으로 저장할 수 없다: 저장한 뒤에 테스트 테이블 권한을 준다
    grant(runAs, "admin");
    // 작업 큐에 알리는 일정
    ScheduleSource source = (ScheduleSource) handler(WorkflowSchedule.TYPE);
    ScheduleSource.Entry entry =
        source.schedules(TENANT, ZoneOffset.UTC).stream()
            .filter(e -> e.key().equals("workflow:" + wf))
            .findFirst()
            .orElseThrow();
    assertThat(entry.type()).isEqualTo(WorkflowSchedule.TYPE);
    assertThat(entry.schedule().fingerprint())
        .isEqualTo("weekly [MONDAY, WEDNESDAY] 09:30 Asia/Seoul");

    String a = create(table, Map.of("title", "a", "kind", "go"));
    String b = create(table, Map.of("title", "b", "kind", "go"));
    String c = create(table, Map.of("title", "c", "kind", "no"));
    runScheduled(wf);
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed", "completed");
    assertThat(value(a, "note")).isEqualTo("by a");
    assertThat(value(b, "note")).isEqualTo("by b");
    assertThat(value(c, "note")).isNull();
    assertThat(list("SELECT trigger_type FROM sys_workflow_run WHERE workflow = '" + wf + "'"))
        .containsOnly("scheduled");
    assertThat(list("SELECT run_as::text FROM sys_workflow_run WHERE workflow = '" + wf + "'"))
        .containsOnly(runAs.toString());
    assertThat(count("sys_workflow_run WHERE workflow = '" + wf + "' AND started_by IS NOT NULL"))
        .isZero();

    // 다음 회차: 진행 중일 때 설정(기본 건너뛰기)은 끝난 실행에 영향이 없다
    runScheduled(wf);
    runJobs();
    assertThat(runStates(wf)).hasSize(4);
  }

  @Test
  void scheduledWorkflowWithoutTableAndTheRecordLimit() {
    UUID runAs = user("wftrun");
    String wf =
        workflowWith(
            unique("wf"),
            """
            {"trigger": {"type": "scheduled", "schedule": {"type": "interval", "interval_minutes": 60}},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "say", "type": "action", "action": "log", "inputs": {"message": "tick"}}]}]}
            """,
            Map.of("run_as", runAs.toString()));
    runScheduled(wf);
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(
            text(
                "SELECT coalesce(document::text, 'none') FROM sys_workflow_run WHERE workflow = '"
                    + wf
                    + "'"))
        .isEqualTo("none");

    // 조건에 맞는 레코드가 상한을 넘으면 시작하지 않고 오류로 남긴다
    String many =
        workflowWith(
            unique("wf"),
            """
            {"trigger": {"type": "scheduled", "table": "%s", "condition": "kind=bulk",
                         "schedule": {"type": "daily", "run_time": "01:00"}},
             "stages": [{"id": "s", "label": "S", "steps": []}]}
            """
                .formatted(table),
            Map.of("run_as", runAs.toString()));
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "INSERT INTO "
                        + table
                        + " (sys_id, sys_created_on, sys_created_by, sys_updated_on, sys_updated_by,"
                        + " sys_mod_count, kind) SELECT gen_random_uuid(), now(), 'test', now(), 'test', 0,"
                        + " 'bulk' FROM generate_series(1, 1001)")
                .update());
    runScheduled(many);
    assertThat(count("sys_workflow_run WHERE workflow = '" + many + "'")).isZero();
    assertThat(
            text(
                "SELECT message FROM syslog WHERE source_sys_id = '"
                    + many
                    + "' ORDER BY sys_created_on DESC LIMIT 1"))
        .contains("1001 records match the condition. The limit is 1000");
  }

  @Test
  void scheduledWorkflowNeedsRunAsAndAValidSchedule() {
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    MvcTestResult d = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    int mod = JsonPath.read(body(d), "$.result.mod_count");
    MvcTestResult s =
        saveDraft(
            wf,
            admin,
            """
            {"trigger": {"type": "scheduled", "schedule": {"type": "weekly", "run_time": "25:00"}},
             "stages": [{"id": "s", "label": "S", "steps": []}]}
            """,
            mod);
    assertThat(status(s)).as(body(s)).isEqualTo(200);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).isEqualTo(400);
    assertThat(body(p))
        .contains("trigger.schedule.run_time")
        .contains("trigger.schedule.days_of_week")
        .contains("trigger.type")
        .contains("A scheduled workflow needs a Run as user");
  }

  // ------------------------------------------------------------------ 이벤트

  @Test
  void eventTriggerStartsForMatchingRecordsWithParms() {
    String event = "wf.trg_" + UUID.randomUUID().toString().substring(0, 8);
    create("sysevent_register", Map.of("name", event, "table_name", table));
    UUID runAs = user("wftrun");
    String wf =
        workflowWith(
            unique("wf"),
            """
            {"trigger": {"type": "event", "event": "%s", "table": "%s", "condition": "kind=go"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "mark", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "{{trigger.event.name}} {{trigger.event.parm1}}/{{trigger.event.parm2}}"}}}]}]}
            """
                .formatted(event, table),
            Map.of("run_as", runAs.toString()));
    String noRecord =
        workflowWith(
            unique("wf"),
            """
            {"trigger": {"type": "event", "event": "%s"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "say", "type": "action", "action": "log",
                "inputs": {"message": "{{trigger.event.parm1}}"}}]}]}
            """
                .formatted(event),
            Map.of("run_as", runAs.toString()));
    grant(runAs, "admin");
    String go = create(table, Map.of("title", "x", "kind", "go"));
    String no = create(table, Map.of("title", "y", "kind", "no"));
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          events.fire(SYSTEM, event, records.table(SYSTEM, table), UUID.fromString(go), "p1", "p2");
          events.fire(SYSTEM, event, records.table(SYSTEM, table), UUID.fromString(no), "q1", null);
          return null;
        });
    runJobs();
    assertThat(value(go, "note")).isEqualTo(event + " p1/p2");
    assertThat(value(no, "note")).isNull();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(runStates(noRecord)).containsExactly("completed", "completed");
    assertThat(list("SELECT trigger_type FROM sys_workflow_run WHERE workflow = '" + wf + "'"))
        .containsOnly("event");

    // 등록되지 않은 이벤트·trigger.event는 이벤트 트리거에서만
    String bad = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    MvcTestResult d = send("GET", "/api/v1/workflow/" + bad + "/draft", null, admin);
    int mod = JsonPath.read(body(d), "$.result.mod_count");
    saveDraft(
        bad,
        admin,
        """
        {"trigger": {"type": "event", "event": "no.such_event"},
         "stages": [{"id": "s", "label": "S", "steps": []}]}
        """,
        mod);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/" + bad + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).isEqualTo(400);
    assertThat(body(p)).contains("The event no.such_event is not registered");
    String manual = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    d = send("GET", "/api/v1/workflow/" + manual + "/draft", null, admin);
    saveDraft(
        manual,
        admin,
        """
        {"trigger": {"type": "api"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "say", "type": "action", "action": "log",
            "inputs": {"message": "{{trigger.event.parm1}}"}}]}]}
        """,
        JsonPath.read(body(d), "$.result.mod_count"));
    p = send("POST", "/api/v1/workflow/" + manual + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).isEqualTo(400);
    assertThat(body(p)).contains("trigger.event.parm1");
  }

  @Test
  void simulationPassesEventValues() {
    String event = "wf.trg_" + UUID.randomUUID().toString().substring(0, 8);
    create("sysevent_register", Map.of("name", event));
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    String definition =
        """
        {"trigger": {"type": "event", "event": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "say", "type": "action", "action": "log",
            "inputs": {"message": "got {{trigger.event.parm1}} {{trigger.event.name}}"}}]}]}
        """
            .formatted(event);
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("definition", JSON.readTree(definition));
    req.put("event", Map.of("parm1", "hello"));
    MvcTestResult sim = send("POST", "/api/v1/workflow/" + wf + "/simulate", req, admin);
    assertThat(status(sim)).as(body(sim)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(sim), "$.result.status")).isEqualTo("completed");
    assertThat(body(sim)).contains("got hello " + event);
  }

  // ------------------------------------------------------------------ 도움

  private String workflowWith(String definition) {
    return workflowWith(unique("wf"), definition);
  }

  private String workflowWith(String name, String definition) {
    return workflowWith(name, definition, Map.of());
  }

  private String workflowWith(String name, String definition, Map<String, Object> extra) {
    Map<String, Object> w = new LinkedHashMap<>(extra);
    w.put("name", name);
    w.put("table_name", table);
    String wf = create("sys_workflow", w);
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

  /** 예약 회차 하나를 실행한다 (작업 큐의 맞추기 대신) */
  private void runScheduled(String wf) {
    JobHandler h = handler(WorkflowSchedule.TYPE);
    Job job =
        new Job(
            UUID.randomUUID(),
            WorkflowSchedule.TYPE,
            WorkflowSchedule.TYPE,
            "{\"definition\": \"" + wf + "\"}",
            UUID.randomUUID(),
            1,
            1,
            null,
            "system:schedule",
            null,
            0,
            null);
    h.run(RecordContext.system(TENANT, "system:schedule"), job);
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
