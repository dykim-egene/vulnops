package com.vulnops.platform.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-12 §A.5 예약 작업, §A.6 보존 기간 정리. 실행기는 테스트가 직접 켜고 큐 맞추기도 직접 부른다. */
@TestPropertySource(properties = "vulnops.jobs.enabled=false")
class ScheduledJobTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "sched-user-pw-1";
  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final TenantKey OTHER = TenantKey.of("schedother");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired SyslogWriter syslog;
  @Autowired ScheduleService schedules;
  @Autowired RetentionJob retention;
  @Autowired JobStore store;
  @Autowired JobUserResolver users;
  @Autowired PlatformTenantRepository tenants;
  @Autowired TenantProvisioner provisioner;
  @Autowired ObjectProvider<JobHandler> handlers;
  @Autowired ObjectProvider<ScheduleService> schedulesProvider;

  private String admin;
  private JobWorker worker;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    sql("DELETE FROM sys_job");
    sql("DELETE FROM sysauto_run");
    sql("DELETE FROM sysauto_script");
  }

  @AfterEach
  void stop() {
    if (worker != null) {
      worker.stop();
    }
    sql("DELETE FROM sysauto_script");
  }

  @Test
  void queueFollowsTheDefinition() {
    String id = create(daily("03:00"));
    Instant now = Instant.parse("2030-01-01T00:00:00Z");
    schedules.reconcile(TENANT, now);
    schedules.reconcile(TENANT, now);
    assertThat(jobs(id)).containsExactly("ready 2030-01-01T18:00:00Z");

    patch(id, Map.of("run_time", "04:30"));
    schedules.reconcile(TENANT, now);
    assertThat(jobs(id))
        .containsExactly("cancelled 2030-01-01T18:00:00Z", "ready 2030-01-01T19:30:00Z");

    // 일정과 무관한 수정은 회차를 바꾸지 않는다
    patch(id, Map.of("description", "x"));
    schedules.reconcile(TENANT, now);
    assertThat(jobs(id)).hasSize(2);

    patch(id, Map.of("active", false));
    schedules.reconcile(TENANT, now);
    assertThat(jobs(id)).noneMatch(j -> j.startsWith("ready"));
  }

  @Test
  void missedRoundRunsOnceThenContinues() {
    String id = create(daily("03:00"));
    schedules.reconcile(TENANT);
    // 서버가 사흘 꺼져 있었다
    sql("UPDATE sys_job SET run_at = now() - interval '3 days' WHERE " + ofJob(id));
    startWorker();
    await(() -> jobs(id).size() == 2);
    assertThat(jobs(id).get(0)).startsWith("done");
    assertThat(jobs(id).get(1)).startsWith("ready");
    assertThat(Instant.parse(jobs(id).get(1).substring(6))).isAfter(Instant.now());

    Map<String, Object> run = runs(id).getFirst();
    assertThat(runs(id)).hasSize(1);
    assertThat(run)
        .containsEntry("state", "success")
        .containsEntry("run_as", "admin")
        .containsEntry("requested_by", null);
    assertThat((String) run.get("log")).contains("info: ran as admin");
  }

  @Test
  void runningRoundBlocksTheNextOne() {
    String id = create(daily("03:00"));
    schedules.reconcile(TENANT);
    sql("UPDATE sys_job SET state = 'running' WHERE " + ofJob(id));
    schedules.reconcile(TENANT);
    assertThat(jobs(id)).hasSize(1);
    assertThat(runNow(admin, id)).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void onceRunsASingleTime() {
    Map<String, Object> v = daily(null);
    v.put("schedule", "once");
    v.put("run_at", OffsetDateTime.now().plusSeconds(2).toString());
    String id = create(v);
    startWorker();
    await(() -> jobs(id).stream().anyMatch(j -> j.startsWith("done")));
    schedules.reconcile(TENANT);
    schedules.reconcile(TENANT, Instant.now().plus(Duration.ofDays(40)));
    assertThat(jobs(id)).hasSize(1);

    // 지난 시각으로 만들면 실행하지 않는다
    v.put("name", "past");
    v.put("run_at", "2020-01-01T00:00:00Z");
    String past = create(v);
    schedules.reconcile(TENANT);
    assertThat(jobs(past)).isEmpty();
  }

  @Test
  void runNowKeepsTheNextRound() {
    String id = create(daily("03:00"));
    schedules.reconcile(TENANT);
    String planned = jobs(id).getFirst();
    assertThat(runNow(admin, id)).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(runNow(admin, id)).hasStatus(HttpStatus.CONFLICT);
    // 큐를 맞춰도 앞당긴 실행은 취소되지 않는다
    schedules.reconcile(TENANT);
    startWorker();
    await(() -> jobs(id).size() == 2);
    assertThat(jobs(id).get(1)).isEqualTo(planned);
    assertThat(runs(id).getFirst()).containsEntry("requested_by", "admin");
    assertThat(
            count(
                "sys_audit WHERE tablename = 'sysauto_script' AND fieldname = 'run_now'"
                    + " AND documentkey = '"
                    + id
                    + "'"))
        .isEqualTo(1);

    // 꺼진 작업도 시험할 수 있고, 예약은 생기지 않는다
    Map<String, Object> v = daily("03:00");
    v.put("active", false);
    String off = create(v);
    assertThat(runNow(admin, off)).hasStatus(HttpStatus.NO_CONTENT);
    await(() -> runs(off).size() == 1 && jobs(off).getFirst().startsWith("done"));
    schedules.reconcile(TENANT);
    assertThat(jobs(off)).hasSize(1);
  }

  @Test
  void runsOnlyWithThePermissionsOfRunAs() {
    String user = user(null);
    Map<String, Object> v = daily("03:00");
    v.put("run_as", user);
    v.put(
        "script",
        """
        gs.info('ran as ' + gs.getUserName() + ' ' + gs.hasRole('admin'));
        const p = new Record('sys_properties');
        p.setValue('name', 'sched.escalation');
        p.insert();
        """);
    String id = create(v);
    startWorker();
    assertThat(runNow(admin, id)).hasStatus(HttpStatus.NO_CONTENT);
    await(() -> runs(id).size() == 1 && "error".equals(runs(id).getFirst().get("state")));
    assertThat((String) runs(id).getFirst().get("log")).contains("ran as " + user + " false");
    assertThat(count("sys_properties WHERE name = 'sched.escalation'")).isZero();

    // 이관한 환경에 사용자가 없는 경우: system으로 대신 실행하지 않는다
    Map<String, Object> ghost = daily("03:00");
    String g = create(ghost);
    sql("UPDATE sysauto_script SET run_as = 'no-such-user' WHERE sys_id = '" + g + "'");
    assertThat(runNow(admin, g)).hasStatus(HttpStatus.NO_CONTENT);
    await(() -> runs(g).size() == 1 && "error".equals(runs(g).getFirst().get("state")));
    assertThat((String) runs(g).getFirst().get("error")).contains("missing or inactive");
    assertThat(runs(g).getFirst().get("log")).isNull();
    await(() -> jobs(g).getFirst().startsWith("failed"));
  }

  @Test
  void onlyAdminManagesScheduledJobs() {
    String id = create(daily("03:00"));
    String token = TestLogin.bearer(mvc, DEMO, user("script_admin"), PASSWORD);
    assertThat(send("POST", "/api/v1/table/sysauto_script", token, daily("03:00")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(
            send("PATCH", "/api/v1/table/sysauto_script/" + id, token, Map.of("run_as", "admin"))
                .getResponse()
                .getStatus())
        .isIn(403, 404);
    assertThat(runNow(token, id)).hasStatus(HttpStatus.FORBIDDEN);
    // 실행 기록은 admin도 고칠 수 없다
    assertThat(send("POST", "/api/v1/table/sysauto_run", admin, Map.of("name", "x")))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void invalidSchedulesAreRejected() {
    invalid("run_time", Map.of("run_time", "25:00"));
    invalid("time_zone", Map.of("time_zone", "Mars/Base"));
    invalid("days_of_week", Map.of("schedule", "weekly", "days_of_week", "0,8"));
    invalid("day_of_month", Map.of("schedule", "monthly", "day_of_month", 32));
    invalid("interval_minutes", Map.of("schedule", "interval", "interval_minutes", 4));
    invalid("run_at", Map.of("schedule", "once"));
    invalid("timeout_seconds", Map.of("timeout_seconds", 301));
    invalid("run_as", Map.of("run_as", "no-such-user"));
  }

  @Test
  void definitionsAreCapturedButRunsAreNot() {
    String id = create(daily("03:00"));
    startWorker();
    assertThat(runNow(admin, id)).hasStatus(HttpStatus.NO_CONTENT);
    await(() -> runs(id).size() == 1 && "success".equals(runs(id).getFirst().get("state")));
    assertThat(count("sys_update_entry WHERE name = 'sysauto_script_" + id + "'")).isEqualTo(1);
    assertThat(count("sys_update_entry WHERE name LIKE 'sysauto_run%' OR name LIKE 'sys_job%'"))
        .isZero();
  }

  @Test
  void interruptedRunsAreClosed() {
    String id = create(daily("03:00"));
    sql(
        "INSERT INTO sysauto_run (sys_id, sys_created_by, sys_updated_by, scheduled_job, name, job,"
            + " planned_at, started_at, run_as) VALUES (gen_random_uuid(), 't', 't', '"
            + id
            + "', 'n', gen_random_uuid(), now(), now(), 'admin')");
    schedules.reconcile(TENANT);
    assertThat(runs(id).getFirst()).containsEntry("state", "interrupted");
  }

  @Test
  void otherTenantsAreSeparate() {
    if (tenants.find(OTHER).isEmpty()) {
      provisioner.provision(OTHER, "Other", ADMIN_PASSWORD);
    }
    String id = create(daily("03:00"));
    schedules.reconcile(TENANT);
    schedules.reconcile(OTHER);
    String other = TestLogin.bearer(mvc, OTHER.value(), "admin", ADMIN_PASSWORD);
    assertThat(runNow(other, id)).hasStatus(HttpStatus.NOT_FOUND);
    List<String> types =
        tenantJdbc.inTenant(
            OTHER, j -> j.sql("SELECT type FROM sys_job").query(String.class).list());
    // 시스템 예약 작업만 있고 다른 테넌트의 예약 작업은 없다
    assertThat(types)
        .containsOnly(RetentionJob.TYPE, com.vulnops.platform.approval.ApprovalDueJob.TYPE);
  }

  @Test
  void retentionRemovesOnlyExpiredRows() {
    String std = "sys_id, sys_created_by, sys_updated_by, sys_created_on";
    for (int age : List.of(10, 60, 100)) {
      String base = "gen_random_uuid(), 'ret', 'ret', now() - interval '" + age + " days'";
      sql(
          "INSERT INTO syslog ("
              + std
              + ", level, source, message) VALUES ("
              + base
              + ", 'info', 'ret', 'm')");
      sql(
          "INSERT INTO sys_audit ("
              + std
              + ", tablename, documentkey, fieldname, \"user\", record_checkpoint, operation) VALUES ("
              + base
              + ", 'ret', gen_random_uuid(), 'f', 'ret', 0, 'update')");
      for (String state : List.of("done", "failed")) {
        sql(
            "INSERT INTO sys_job ("
                + std
                + ", type, name, payload, run_at, state, finished_at)"
                + " VALUES ("
                + base
                + ", 'ret', 'ret', '{}', now(), '"
                + state
                + "', now() - interval '"
                + age
                + " days')");
      }
    }
    cleanup();
    assertThat(count("syslog WHERE source = 'ret'")).isEqualTo(2); // 90일
    assertThat(count("sys_job WHERE type = 'ret' AND state = 'done'")).isEqualTo(1); // 30일
    assertThat(count("sys_job WHERE type = 'ret' AND state = 'failed'")).isEqualTo(2); // 90일
    assertThat(count("sys_audit WHERE tablename = 'ret'")).isEqualTo(3); // 기본: 지우지 않음

    property("vulnops.audit.retention_days", "not-a-number");
    cleanup();
    assertThat(count("sys_audit WHERE tablename = 'ret'")).isEqualTo(3);
    property("vulnops.audit.retention_days", "50");
    try {
      cleanup();
      assertThat(count("sys_audit WHERE tablename = 'ret'")).isEqualTo(1);
    } finally {
      property("vulnops.audit.retention_days", "0");
    }
  }

  // ---------------------------------------------------------------- 도우미

  private void cleanup() {
    retention.run(RecordContext.system(TENANT), null);
  }

  private void property(String name, String value) {
    String id =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                j.sql("SELECT sys_id::text FROM sys_properties WHERE name = ?")
                    .param(name)
                    .query(String.class)
                    .single());
    assertThat(send("PATCH", "/api/v1/table/sys_properties/" + id, admin, Map.of("value", value)))
        .hasStatusOk();
  }

  private void startWorker() {
    worker =
        new JobWorker(
            new JobProperties(true, 4, 2, Duration.ofMillis(100), Duration.ofSeconds(10)),
            store,
            users,
            tenantJdbc,
            tenants,
            handlers,
            schedulesProvider,
            syslog);
    worker.start();
  }

  private static Map<String, Object> daily(String time) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", "nightly");
    v.put("schedule", "daily");
    v.put("run_time", time);
    v.put("time_zone", "Asia/Seoul");
    v.put("run_as", "admin");
    v.put("script", "gs.info('ran as ' + gs.getUserName());");
    return v;
  }

  private String create(Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/sysauto_script", admin, values);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String id, Map<String, Object> values) {
    MvcTestResult r = send("PATCH", "/api/v1/table/sysauto_script/" + id, admin, values);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private void invalid(String field, Map<String, Object> change) {
    Map<String, Object> v = daily("03:00");
    v.putAll(change);
    MvcTestResult r = send("POST", "/api/v1/table/sysauto_script", admin, v);
    assertThat(r.getResponse().getStatus()).as(field + body(r)).isBetween(400, 422);
    assertThat(body(r)).contains("\"" + field + "\"");
  }

  private String user(String role) {
    String name = "u_" + UUID.randomUUID().toString().substring(0, 8);
    MvcTestResult r =
        send(
            "POST",
            "/api/v1/table/sys_user",
            admin,
            Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    assertThat(r).hasStatus(HttpStatus.CREATED);
    if (role != null) {
      String roleId =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql("SELECT sys_id::text FROM sys_user_role WHERE name = ?")
                      .param(role)
                      .query(String.class)
                      .single());
      String id = JsonPath.read(body(r), "$.result.sys_id");
      assertThat(
              send(
                  "POST",
                  "/api/v1/table/sys_user_has_role",
                  admin,
                  Map.of("user", id, "role", roleId)))
          .hasStatus(HttpStatus.CREATED);
    }
    return name;
  }

  private MvcTestResult runNow(String token, String id) {
    return send("POST", "/api/v1/jobs/scheduled/" + id + "/run", token, Map.of());
  }

  private MvcTestResult send(String method, String uri, String token, Object payload) {
    return mvc.method(org.springframework.http.HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private static String ofJob(String id) {
    return "group_key = '" + ScheduleService.GROUP_PREFIX + id + "'";
  }

  /** "상태 예정시각" (등록 순서) */
  private List<String> jobs(String id) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT state, run_at FROM sys_job WHERE " + ofJob(id) + " ORDER BY sequence")
                .query((rs, i) ->
                    rs.getString(1) + " " + rs.getObject(2, OffsetDateTime.class).toInstant())
                .list());
  }

  private List<Map<String, Object>> runs(String id) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT * FROM sysauto_run WHERE scheduled_job = '" + id + "'")
                .query()
                .listOfRows());
  }

  private long count(String from) {
    return tenantJdbc.inTenant(
        TENANT, j -> j.sql("SELECT count(*) FROM " + from).query(Long.class).single());
  }

  private void sql(String sql) {
    tenantJdbc.inTenant(TENANT, j -> j.sql(sql).update());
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
        Thread.sleep(20);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
