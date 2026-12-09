package com.vulnops.platform.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-12 §A.7 이벤트·스크립트 액션, §A.8 작업 다시 실행·취소 */
class EventTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "event-user-pw-1";
  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired ScheduleService schedules;

  private String admin;
  private String event;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    event = "test." + unique("e");
  }

  @Test
  void unregisteredEventsAndWrongRecordsAreErrors() {
    assertThat(background("gs.eventQueue('" + event + "', null);")).contains("not registered");
    register("sys_user_group");
    assertThat(background("gs.eventQueue('" + event + "', null);")).contains("sys_user_group");
    assertThat(background("gs.eventQueue('" + event + "', {});")).contains("must be a Record");
    assertThat(background("gs.eventQueue('" + event + "', null, 'x'.repeat(4001));"))
        .contains("4000");
    assertThat(events()).isZero();
  }

  @Test
  void everyActionRunsEvenIfOneFails() {
    register(null);
    action("first", 10, null, null, "gs.info('got ' + event.parm1 + ' ' + (current === null));");
    action("broken", 20, null, null, "throw new Error('broken action');");
    action("last", 30, null, null, "event.parm1 = 'x'; gs.info('last ' + event.parm1);");
    String off = action("off", 40, null, null, "gs.info('never');");
    patch("sysevent_script_action/" + off, Map.of("active", false));

    assertThat(background("gs.eventQueue('" + event + "', null, 'one', 2);")).isNull();
    await(() -> jobs().size() == 3 && jobs().stream().noneMatch(OPEN::contains));
    assertThat(jobs()).containsExactly("done", "failed", "done");
    assertThat(logs("first")).contains("got one true");
    assertThat(logs("last")).anyMatch(m -> m.contains("last one"));
    assertThat(count("sysevent WHERE name = '" + event + "' AND state = 'processed'")).isEqualTo(1);
  }

  @Test
  void recordEventsUseTheLatestRecordAndCondition() {
    register("sys_user_group");
    action(
        "match",
        10,
        "sys_user_group",
        "descriptionLIKEyes",
        "gs.info('group ' + current.getValue('name') + ' ' + current.changes());");
    action("nomatch", 20, "sys_user_group", "descriptionLIKEno", "gs.info('never');");
    action("othertable", 30, "sys_user", null, "gs.info('never');");
    String name = unique("g");
    assertThat(
            background(
                """
                const g = new Record('sys_user_group');
                g.setValue('name', '%s');
                g.setValue('description', 'yes');
                g.insert();
                gs.eventQueue('%s', g);
                """
                    .formatted(name, event)))
        .isNull();
    await(() -> jobs().size() == 3 && jobs().stream().allMatch("done"::equals));
    assertThat(logs("match")).containsExactly("group " + name + " false");
    assertThat(logs("nomatch")).isEmpty();
    assertThat(logs("othertable")).isEmpty();
  }

  @Test
  void rolledBackSaveLeavesNoEvent() {
    register(null);
    String name = unique("g");
    String rule =
        create(
            admin,
            "sys_script",
            Map.of(
                "name",
                unique("br"),
                "collection",
                "sys_user_group",
                "when",
                "after",
                "action_insert",
                true,
                "condition",
                "name=" + name,
                "script",
                "gs.eventQueue('" + event + "', current); throw new Error('rollback');"));
    try {
      assertThat(send("POST", "/api/v1/table/sys_user_group", admin, Map.of("name", name)))
          .hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    } finally {
      send("DELETE", "/api/v1/table/sys_script/" + rule, admin, null);
    }
    assertThat(events()).isZero();
  }

  @Test
  void selfFiringEventStopsAtTheDepthLimit() {
    register(null);
    action("loop", 10, null, null, "gs.eventQueue(event.name, null);");
    assertThat(background("gs.eventQueue('" + event + "', null);")).isNull();
    await(
        () -> jobs().size() == JobQueue.MAX_DEPTH + 1 && jobs().stream().allMatch("done"::equals));
    assertThat(events()).isEqualTo(JobQueue.MAX_DEPTH + 1);
  }

  @Test
  void scriptAdminEditsActionsButNotLogs() {
    String token = TestLogin.bearer(mvc, DEMO, user(), PASSWORD);
    assertThat(send("POST", "/api/v1/table/sysevent_register", token, Map.of("name", event)))
        .hasStatus(HttpStatus.CREATED);
    assertThat(send("POST", "/api/v1/table/sysevent", admin, Map.of("name", event)))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(send("POST", "/api/v1/jobs/" + UUID.randomUUID() + "/retry", token, null))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(send("POST", "/api/v1/jobs/" + UUID.randomUUID() + "/retry", admin, null))
        .hasStatus(HttpStatus.NOT_FOUND);
    MvcTestResult bad =
        send("POST", "/api/v1/table/sysevent_register", admin, Map.of("name", "Bad^name"));
    assertThat(bad.getResponse().getStatus()).isBetween(400, 422);
    // 정의는 캡처되고 발생 기록은 캡처되지 않는다
    assertThat(count("sys_update_entry WHERE name LIKE 'sysevent_register_%'")).isPositive();
    assertThat(
            count(
                "sys_update_entry WHERE name LIKE 'sysevent\\_%' AND name NOT LIKE"
                    + " 'sysevent\\_register%' AND name NOT LIKE 'sysevent\\_script\\_action%'"))
        .isZero();
  }

  @Test
  void failedJobCanBeRunAgain() {
    register(null);
    String id = action("fix", 10, null, null, "throw new Error('broken');");
    background("gs.eventQueue('" + event + "', null);");
    await(() -> jobs().equals(List.of("failed")));
    patch("sysevent_script_action/" + id, Map.of("script", "gs.info('fixed');"));
    String job = jobId();
    assertThat(send("POST", "/api/v1/jobs/" + job + "/cancel", admin, null))
        .hasStatus(HttpStatus.CONFLICT);
    assertThat(send("POST", "/api/v1/jobs/" + job + "/retry", admin, null))
        .hasStatus(HttpStatus.NO_CONTENT);
    await(() -> jobs().equals(List.of("done")));
    assertThat(logs("fix")).contains("fixed");
    assertThat(send("POST", "/api/v1/jobs/" + job + "/retry", admin, null))
        .hasStatus(HttpStatus.CONFLICT);
    assertThat(count("sys_audit WHERE tablename = 'sys_job' AND documentkey = '" + job + "'"))
        .isEqualTo(1);
  }

  @Test
  void cancellingAScheduledRoundSkipsOnlyThatRound() {
    String id =
        create(
            admin,
            "sysauto_script",
            Map.of(
                "name", unique("s"),
                "schedule", "daily",
                "run_time", "03:00",
                "time_zone", "UTC",
                "run_as", "admin",
                "script", "gs.info('x');"));
    String group = "group_key = 'schedule:" + id + "'";
    try {
      await(() -> count("sys_job WHERE " + group) == 1);
      String job = text("SELECT sys_id::text FROM sys_job WHERE " + group);
      assertThat(send("POST", "/api/v1/jobs/" + job + "/cancel", admin, null))
          .hasStatus(HttpStatus.NO_CONTENT);
      await(() -> count("sys_job WHERE " + group) == 2);
      schedules.reconcile(TENANT);
      assertThat(
              text(
                  "SELECT (max(run_at) - min(run_at))::text || ' ' || count(*) FROM sys_job WHERE "
                      + group))
          .isEqualTo("1 day 2");
    } finally {
      send("DELETE", "/api/v1/table/sysauto_script/" + id, admin, null);
    }
  }

  // ---------------------------------------------------------------- 도우미

  private static final List<String> OPEN = List.of("ready", "running");

  private void register(String table) {
    Map<String, Object> v = new HashMap<>(Map.of("name", event));
    if (table != null) {
      v.put("table_name", table);
    }
    create(admin, "sysevent_register", v);
  }

  private String action(String name, int order, String table, String condition, String script) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", name + " " + event);
    v.put("event_name", event);
    v.put("order", order);
    v.put("script", script);
    if (table != null) {
      v.put("table_name", table);
    }
    if (condition != null) {
      v.put("condition", condition);
    }
    return create(admin, "sysevent_script_action", v);
  }

  /** 오류 메시지 (성공이면 null) */
  private String background(String script) {
    MvcTestResult r = send("POST", "/api/v1/script/background", admin, Map.of("script", script));
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result.error");
  }

  /** 이 이벤트의 스크립트 액션 작업 상태 (등록 순서) */
  private List<String> jobs() {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "SELECT state FROM sys_job WHERE type = 'script_action' AND name LIKE ? ORDER BY"
                        + " sequence")
                .param("% " + event)
                .query(String.class)
                .list());
  }

  private String jobId() {
    return text(
        "SELECT sys_id::text FROM sys_job WHERE type = 'script_action' AND name LIKE '% "
            + event
            + "'");
  }

  private List<String> logs(String action) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT message FROM syslog WHERE source = ? ORDER BY sys_created_on")
                .param("sysevent_script_action:" + action + " " + event)
                .query(String.class)
                .list());
  }

  private long events() {
    return count("sysevent WHERE name = '" + event + "'");
  }

  private long count(String from) {
    return tenantJdbc.inTenant(
        TENANT, j -> j.sql("SELECT count(*) FROM " + from).query(Long.class).single());
  }

  private String text(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).single());
  }

  private String user() {
    String name = unique("u");
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    create(
        admin,
        "sys_user_has_role",
        Map.of(
            "user",
            id,
            "role",
            text("SELECT sys_id::text FROM sys_user_role WHERE name = 'script_admin'")));
    return name;
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/" + table, token, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String path, Map<String, Object> values) {
    MvcTestResult r = send("PATCH", "/api/v1/table/" + path, admin, values);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private MvcTestResult send(String method, String uri, String token, Object payload) {
    return mvc.method(HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(payload == null ? "" : JSON.writeValueAsString(payload))
        .exchange();
  }

  private static String unique(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static void await(BooleanSupplier condition) {
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("timed out").isLessThan(end);
      try {
        Thread.sleep(30);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
