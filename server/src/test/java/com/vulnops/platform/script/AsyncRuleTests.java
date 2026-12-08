package com.vulnops.platform.script;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-12 §A.4 async Business Rule: 커밋 후 실행, 실행 사용자 권한, 최신 값, 깊이 제한, 이관 제외, sys_job 보호. */
class AsyncRuleTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "async-user-pw-1";
  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;

  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = unique("c_async");
    create(admin, "sys_db_object", Map.of("name", table, "label", "Async test"));
    for (String f : List.of("title", "note")) {
      create(
          admin,
          "sys_dictionary",
          Map.of(
              "name", table,
              "element", f,
              "column_label", f,
              "internal_type", "string",
              "max_length", 200));
    }
  }

  @Test
  void runsAfterCommitWithoutDelayingTheSave() {
    String rule =
        rule(
            "insert",
            "title=go",
            """
            const end = Date.now() + 1500;
            while (Date.now() < end) {}
            current.setValue('note', action + ':' + gs.getUserName() + ':' + (previous === null));
            current.update();
            """);
    long start = System.nanoTime();
    String id = create(admin, table, Map.of("title", "go"));
    String skipped = create(admin, table, Map.of("title", "other"));
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(1400));

    await(() -> "insert:admin:true".equals(field(id, "note")));
    assertThat(field(skipped, "note")).isNull();
    await(() -> states(rule).equals(List.of("done")));
  }

  @Test
  void seesLatestRecordAndSavedPreviousValue() {
    String id = create(admin, table, Map.of("title", "one"));
    String rule =
        rule(
            "update",
            "title=two",
            """
            if (current.changes('title')) {
              gs.info('async-prev ' + previous.getValue('title') + '>' + current.getValue('title'));
            }
            current.setAbortAction(true);
            """);
    assertThat(patch(table + "/" + id, admin, Map.of("title", "two"))).hasStatusOk();
    await(() -> states(rule).equals(List.of("done")));
    assertThat(syslog("async-prev one>two", rule)).isEqualTo(1);
    assertThat(syslog("setAbortAction has no effect", rule)).isEqualTo(1);
  }

  @Test
  void deleteRuleGetsACopyOfTheRecord() {
    String rule = rule("delete", null, "gs.info('async-deleted ' + current.getValue('title'));");
    String id = create(admin, table, Map.of("title", "bye"));
    assertThat(delete(table + "/" + id)).hasStatus(HttpStatus.NO_CONTENT);
    await(() -> states(rule).equals(List.of("done")));
    assertThat(syslog("async-deleted bye", rule)).isEqualTo(1);
  }

  @Test
  void failedSaveQueuesNothing() {
    String async = rule("insert", null, "gs.info('never');");
    create(
        admin,
        "sys_script",
        ruleValues("after", "insert", null, "throw new Error('after rule fails');"));
    assertThat(post("/api/v1/table/" + table, admin, Map.of("title", "x")))
        .hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(states(async)).isEmpty();
  }

  @Test
  void runsWithThePermissionsOfTheUserWhoSaved() {
    String user = unique("u");
    create(admin, "sys_user", Map.of("user_name", user, "name", user, "password_hash", PASSWORD));
    UUID userId =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                j.sql("SELECT sys_id FROM sys_user WHERE user_name = ?")
                    .param(user)
                    .query(UUID.class)
                    .single());
    String rule =
        rule(
            "insert",
            null,
            """
            const p = new Record('sys_properties');
            p.setValue('name', 'async.escalation.' + current.getValue('title'));
            p.setValue('value', '1');
            gs.info('async-user ' + gs.getUserName() + ' ' + gs.hasRole('admin'));
            p.insert();
            """);
    // 저장은 system 권한(사용자 유지)으로 하지만 async BR은 그 사용자의 Role로만 실행된다
    RecordContext elevated =
        new RecordContext(
                TENANT,
                userId,
                user,
                java.util.Set.of(),
                false,
                CaptureMode.CURRENT,
                false,
                "admin",
                null,
                null)
            .elevated();
    String mark = unique("m");
    records.insert(elevated, table, Map.of("title", mark));
    await(() -> states(rule).equals(List.of("failed")));
    assertThat(syslog("async-user " + user + " false", rule)).isEqualTo(1);
    long created =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                j.sql("SELECT count(*) FROM sys_properties WHERE name = ?")
                    .param("async.escalation." + mark)
                    .query(Long.class)
                    .single());
    assertThat(created).isZero();
    assertThat(jobColumn(rule, "impersonator")).isEqualTo("admin");
  }

  @Test
  void selfTriggeringRuleStopsAtTheDepthLimit() {
    String rule =
        rule(
            "update",
            null,
            "current.setValue('note', String(Number(current.getValue('note') || 0) + 1));"
                + " current.update();");
    String id = create(admin, table, Map.of("title", "loop"));
    assertThat(patch(table + "/" + id, admin, Map.of("title", "start"))).hasStatusOk();
    int jobs = JobQueue.MAX_DEPTH + 1;
    await(() -> states(rule).size() == jobs && states(rule).stream().allMatch("done"::equals));
    assertThat(field(id, "note")).isEqualTo(String.valueOf(jobs));
    long logged =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                j.sql(
                        "SELECT count(*) FROM syslog WHERE source = 'job:business_rule' AND message LIKE ?")
                    .param("%" + ruleName(rule))
                    .query(Long.class)
                    .single());
    assertThat(logged).isEqualTo(1);
  }

  @Test
  void updateSetCommitDoesNotQueueRules() {
    String rule = rule("insert", null, "gs.info('never');");
    RecordContext commit = RecordContext.system(TENANT).withCaptureMode(CaptureMode.NONE);
    records.insert(commit, table, Map.of("title", "moved"));
    assertThat(states(rule)).isEmpty();
  }

  @Test
  void queueIsReadOnlyAndHidesPayload() {
    String rule = rule("insert", null, "gs.info('x');");
    create(admin, table, Map.of("title", "secret-title"));
    await(() -> states(rule).equals(List.of("done")));
    MvcTestResult list = get("/api/v1/table/sys_job?query=name=" + ruleName(rule), admin);
    assertThat(list).hasStatusOk();
    String id = JsonPath.read(body(list), "$.result[0].sys_id");
    assertThat(body(list)).doesNotContain("payload").doesNotContain("lease_token");
    assertThat(get("/api/v1/table/sys_job?query=payloadLIKEsecret", admin))
        .hasStatus(HttpStatus.BAD_REQUEST);

    assertThat(patch("sys_job/" + id, admin, Map.of("state", "ready")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(delete("sys_job/" + id)).hasStatus(HttpStatus.FORBIDDEN);
    // system 컨텍스트의 스크립트도 실행 사용자를 바꿀 수 없다
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
            records.update(
                RecordContext.system(TENANT),
                "sys_job",
                UUID.fromString(id),
                Map.of("state", "ready"),
                null,
                false))
        .isInstanceOf(com.vulnops.common.ApiException.class);

    String user = unique("u");
    create(admin, "sys_user", Map.of("user_name", user, "name", user, "password_hash", PASSWORD));
    String token = TestLogin.bearer(mvc, DEMO, user, PASSWORD);
    MvcTestResult denied = get("/api/v1/table/sys_job/" + id, token);
    assertThat(denied.getResponse().getStatus()).isIn(403, 404);
  }

  // ---------------------------------------------------------------- 도우미

  private Map<String, Object> ruleValues(
      String when, String action, String condition, String script) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", unique("br"));
    v.put("collection", table);
    v.put("when", when);
    v.put("action_" + action, true);
    v.put("script", script);
    if (condition != null) {
      v.put("condition", condition);
    }
    return v;
  }

  private String rule(String action, String condition, String script) {
    return create(admin, "sys_script", ruleValues("async", action, condition, script));
  }

  private String ruleName(String rule) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT name FROM sys_script WHERE sys_id = ?")
                .param(UUID.fromString(rule))
                .query(String.class)
                .single());
  }

  private List<String> states(String rule) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT state FROM sys_job WHERE payload ->> 'rule' = ? ORDER BY sequence")
                .param(rule)
                .query(String.class)
                .list());
  }

  private String jobColumn(String rule, String column) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT " + column + " FROM sys_job WHERE payload ->> 'rule' = ?")
                .param(rule)
                .query(String.class)
                .single());
  }

  private long syslog(String fragment, String rule) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT count(*) FROM syslog WHERE source_sys_id = ? AND message LIKE ?")
                .params(UUID.fromString(rule), "%" + fragment + "%")
                .query(Long.class)
                .single());
  }

  private String field(String id, String element) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT \"" + element + "\" AS v FROM \"" + table + "\" WHERE sys_id = ?")
                .param(UUID.fromString(id))
                .query((rs, i) -> java.util.Optional.ofNullable(rs.getString("v")))
                .single()
                .orElse(null));
  }

  private String create(String token, String target, Map<String, Object> values) {
    MvcTestResult r = post("/api/v1/table/" + target, token, values);
    assertThat(r).as(target + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult post(String uri, String token, Object payload) {
    return mvc.post()
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private MvcTestResult patch(String path, String token, Object payload) {
    return mvc.patch()
        .uri("/api/v1/table/" + path)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private MvcTestResult delete(String path) {
    return mvc.delete().uri("/api/v1/table/" + path).header("Authorization", admin).exchange();
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String unique(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private static void await(BooleanSupplier condition) {
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("timed out").isLessThan(end);
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
