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
 * P-13 M8.4d-3b 작업 기한(알림·담당자 다시 지정·단계 이동, 끝난 작업·바뀐 기한은 무시)과 하위 작업(모두·하나, 부모 참조, 지운 레코드), 게시 전 검사,
 * 모의 실행
 */
class WorkflowTaskTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-task-pw-1";
  private static final List<String> JOB_TYPES = List.of(WorkflowEngine.TYPE, WorkflowTaskDue.TYPE);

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
  private String sub;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_wfk_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow task test"));
    field("title", "string", Map.of());
    field("note", "string", Map.of());
    field("kind", "string", Map.of());
    field("due", "glide_date_time", Map.of());
    field("state", "string", Map.of());
    sub = "c_wfs_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", sub, "label", "Workflow sub task test"));
    subField("title", "string", Map.of());
    subField("state", "string", Map.of());
    subField("parent", "reference", Map.of("reference", table));
  }

  // ------------------------------------------------------------------ 기한

  @Test
  void overdueTaskNotifiesOrReassigns() {
    UUID u1 = user("due1");
    UUID u2 = user("due2");
    String group = group(u1, u2);
    String notification = unique("wf.overdue");
    create(
        "sysevent_email_action",
        Map.of(
            "name",
            notification,
            "send_when",
            "called",
            "variables",
            "[{\"name\":\"task\"},{\"name\":\"due_on\"}]",
            "subject",
            "Overdue ${var.task}",
            "body",
            "<p>${var.task}</p>"));
    workflowWith(
        """
        {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=notify"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "review", "type": "user_task", "label": "Review",
            "assignee": {"type": "user", "value": "%s", "fallback_group": "%s"},
            "outcomes": [{"id": "ok", "label": "OK"}],
            "due": {"after_hours": 4, "action": "notify", "notification": "%s"}}]}]}
        """
            .formatted(table, userName(u1), groupName(group), notification));
    workflowWith(
        """
        {"trigger": {"type": "record_created", "table": "%s", "condition": "kind=reassign"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "fix", "type": "user_task", "label": "Fix",
            "assignee": {"type": "user", "value": "%s", "fallback_group": "%s"},
            "outcomes": [{"id": "ok", "label": "OK"}],
            "due": {"field": "due", "action": "reassign",
                    "assignee": {"type": "user", "value": "%s", "fallback_group": "%s"}}}]}]}
        """
            .formatted(table, userName(u1), groupName(group), userName(u2), groupName(group)));
    String a = create(table, Map.of("title", "x", "kind", "notify"));
    String b =
        create(table, Map.of("title", "y", "kind", "reassign", "due", "2020-01-01T00:00:00Z"));
    runJobs(List.of(WorkflowEngine.TYPE));
    // 기한: 만든 뒤 4시간, 날짜 필드
    assertThat(
            text(
                "SELECT (due_on BETWEEN now() + interval '3 hours 50 minutes' AND now() + interval '4 hours 10 minutes')::text"
                    + " FROM sys_workflow_task WHERE document = '"
                    + a
                    + "'"))
        .isEqualTo("true");
    assertThat(
            text(
                "SELECT (due_on = TIMESTAMPTZ '2020-01-01 00:00:00+00')::text FROM sys_workflow_task"
                    + " WHERE document = '"
                    + b
                    + "'"))
        .isEqualTo("true");
    assertThat(count("sys_job WHERE state = 'ready' AND type = '" + WorkflowTaskDue.TYPE + "'"))
        .isEqualTo(2);
    String payload =
        text(
            "SELECT payload::text FROM sys_job WHERE state = 'ready' AND type = '"
                + WorkflowTaskDue.TYPE
                + "' AND payload::text LIKE '%"
                + text("SELECT sys_id::text FROM sys_workflow_task WHERE document = '" + a + "'")
                + "%'");
    runJobs();
    assertThat(task(a, "review", "overdue")).isEqualTo("true");
    assertThat(task(a, "review", "state")).isEqualTo("open");
    assertThat(count("sys_email WHERE subject = 'Overdue Review'")).isEqualTo(1);
    assertThat(task(b, "fix", "assigned_to")).isEqualTo(u2.toString());
    assertThat(task(b, "fix", "overdue")).isEqualTo("true");

    // 같은 기한 작업을 다시 실행해도 한 번만 처리한다
    Job again =
        new Job(
            UUID.randomUUID(),
            WorkflowTaskDue.TYPE,
            WorkflowTaskDue.TYPE,
            payload,
            UUID.randomUUID(),
            1,
            1,
            null,
            "admin",
            null,
            0,
            null);
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          handler(WorkflowTaskDue.TYPE).run(RecordContext.system(TENANT, "admin"), again);
          return null;
        });
    runJobs();
    assertThat(count("sys_email WHERE subject = 'Overdue Review'")).isEqualTo(1);
  }

  @Test
  void overdueTaskMovesToAnEarlierStageAndCompletedTasksAreIgnored() {
    UUID u1 = user("due3");
    String group = group(u1);
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [
               {"id": "fixing", "label": "Fixing", "enter_values": {"state": "open"}, "steps": [
                 {"id": "fix", "type": "user_task", "label": "Fix", "complete_when": "state=fixed",
                  "assignee": {"type": "group", "value": "%s", "fallback_group": "%s"},
                  "outcomes": [{"id": "ok", "label": "OK"}]}]},
               {"id": "review", "label": "Review", "steps": [
                 {"id": "check", "type": "user_task", "label": "Check",
                  "assignee": {"type": "group", "value": "%s", "fallback_group": "%s"},
                  "outcomes": [{"id": "ok", "label": "OK"}],
                  "due": {"after_hours": 1, "action": "go_to_stage", "stage": "fixing"}}]}]}
            """
                .formatted(
                    table, groupName(group), groupName(group), groupName(group), groupName(group)));
    String doc = create(table, Map.of("title", "x"));
    runJobs(List.of(WorkflowEngine.TYPE));
    patchRecord(table + "/" + doc, Map.of("state", "fixed"));
    runJobs(List.of(WorkflowEngine.TYPE));
    assertThat(task(doc, "check", "state")).isEqualTo("open");
    runJobs();
    assertThat(task(doc, "check", "state")).isEqualTo("completed");
    assertThat(task(doc, "check", "outcome")).isEqualTo("overdue");
    assertThat(task(doc, "check", "overdue")).isEqualTo("true");
    assertThat(text("SELECT stage FROM sys_workflow_run WHERE workflow = '" + wf + "'"))
        .isEqualTo("fixing");
    assertThat(value(doc, "state")).isEqualTo("open");
    assertThat(task(doc, "fix", "state")).isEqualTo("open");
  }

  // ------------------------------------------------------------------ 하위 작업

  @Test
  void subTasksWaitForAllOrAny() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s", "condition": "kindINall,any"},
             "stages": [{"id": "s", "label": "S", "steps": [
               {"id": "pick", "type": "switch", "value": "{{record.kind}}",
                "cases": [{"equals": "all", "steps": [
                  {"id": "every", "type": "sub_tasks", "table": "%s", "parent_field": "parent",
                   "complete_when": "state=done", "mode": "all",
                   "records": [{"values": {"title": "A {{record.title}}"}}, {"values": {"title": "B"}}]},
                  {"id": "note_all", "type": "action", "action": "update_record",
                   "inputs": {"values": {"note": "all {{steps.every.completed}}"}}}]}],
                "default": [
                  {"id": "first", "type": "sub_tasks", "table": "%s", "parent_field": "parent",
                   "complete_when": "state=done", "mode": "any",
                   "records": [{"values": {"title": "C"}}, {"values": {"title": "D"}}]},
                  {"id": "note_any", "type": "action", "action": "update_record",
                   "inputs": {"values": {"note": "any {{steps.first.completed}}"}}}]}]}]}
            """
                .formatted(table, sub, sub));
    String all = create(table, Map.of("title", "x", "kind", "all"));
    String any = create(table, Map.of("title", "y", "kind", "any"));
    runJobs();
    List<String> allSubs =
        list("SELECT sys_id::text FROM " + sub + " WHERE parent = '" + all + "' ORDER BY title");
    List<String> anySubs =
        list("SELECT sys_id::text FROM " + sub + " WHERE parent = '" + any + "' ORDER BY title");
    assertThat(list("SELECT title FROM " + sub + " WHERE parent = '" + all + "' ORDER BY title"))
        .containsExactly("A x", "B");
    assertThat(anySubs).hasSize(2);
    assertThat(runStates(wf)).containsExactly("waiting", "waiting");

    patchRecord(sub + "/" + allSubs.get(0), Map.of("state", "done"));
    patchRecord(sub + "/" + anySubs.get(1), Map.of("state", "done"));
    runJobs();
    assertThat(value(all, "note")).isNull();
    assertThat(value(any, "note")).isEqualTo("any 1");

    // 지운 하위 작업은 기다리지 않는다
    MvcTestResult r = send("DELETE", "/api/v1/table/" + sub + "/" + allSubs.get(1), null, admin);
    assertThat(status(r)).as(body(r)).isEqualTo(204);
    runJobs();
    assertThat(value(all, "note")).isEqualTo("all 1");
    assertThat(runStates(wf)).containsExactly("completed", "completed");
  }

  @Test
  void definitionsAreCheckedAndSimulationFinishesSubTasks() {
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    MvcTestResult d = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    int mod = JsonPath.read(body(d), "$.result.mod_count");
    saveDraft(
        wf,
        admin,
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "t", "type": "user_task", "label": "T",
            "assignee": {"type": "group", "value": "x", "fallback_group": "x"},
            "outcomes": [{"id": "overdue", "label": "Late"}],
            "due": {"action": "notify"}},
           {"id": "subs", "type": "sub_tasks", "table": "%s", "parent_field": "title",
            "records": [{"values": {"nope": "1"}}]}]}]}
        """
            .formatted(table, sub),
        mod);
    MvcTestResult p =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v1"), admin);
    assertThat(status(p)).isEqualTo(400);
    assertThat(body(p))
        .contains("stages[0].steps[0].outcomes[0].id")
        .contains("stages[0].steps[0].due.after_hours")
        .contains("stages[0].steps[0].due.notification")
        .contains("stages[0].steps[1].parent_field")
        .contains("stages[0].steps[1].records[0].values.nope")
        .contains("stages[0].steps[1].complete_when");

    String definition =
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "label": "S", "steps": [
           {"id": "subs", "type": "sub_tasks", "table": "%s", "parent_field": "parent",
            "complete_when": "state=done",
            "records": [{"values": {"title": "A"}}, {"values": {"title": "B"}}]},
           {"id": "say", "type": "action", "action": "log",
            "inputs": {"message": "done {{steps.subs.completed}}"}}]}]}
        """
            .formatted(table, sub);
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("definition", JSON.readTree(definition));
    req.put("values", Map.of("title", "sim"));
    MvcTestResult sim = send("POST", "/api/v1/workflow/" + wf + "/simulate", req, admin);
    assertThat(status(sim)).as(body(sim)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(sim), "$.result.status")).isEqualTo("completed");
    assertThat(body(sim)).contains("done 2");
    assertThat(count(sub + " WHERE title IN ('A', 'B')")).isZero();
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

  private void subField(String element, String type, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>(extra);
    v.put("name", sub);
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
