package com.vulnops.platform.script;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-06 §7 인수 조건: Table API 경로의 Business Rule, include(), 샌드박스, 시간 제한·롤백, ACL 적용, /ajax, 구문 검사,
 * 백그라운드 스크립트, Update Set 캡처, 테넌트 격리.
 */
class ScriptEngineTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "script-user-pw-1";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static final String VULN_UTILS =
      """
      class VulnUtils {
        static severityFromCvss(score) {
          if (score == null) return null;
          if (score >= 9.0) return 'CRITICAL';
          if (score >= 7.0) return 'HIGH';
          if (score >= 4.0) return 'MEDIUM';
          if (score > 0) return 'LOW';
          return 'INFO';
        }
      }
      VulnUtils;
      """;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;
  @Autowired ScriptRunner runner;

  private String admin;
  private String secAdmin;
  private String tenant = DEMO;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
  }

  // ---------------------------------------------------------------- BR + include

  @Test
  void beforeRuleSetsSeverityFromCvssViaInclude() {
    String table = vulnTable("c_vuln");
    String utils = uniqueName("VulnUtils");
    String include = include(utils, VULN_UTILS.replace("VulnUtils", utils), null, "public", false);
    String rule =
        rule(
            table,
            "before",
            "insert,update",
            100,
            null,
            "const U = include('"
                + utils
                + "');\n"
                + "current.setValue('severity', U.severityFromCvss(current.getValue('cvss_score')));");

    String id = create(admin, table, Map.of("title", "x", "cvss_score", 9.8));
    assertThat(field(table, id, "severity")).isEqualTo("CRITICAL");
    assertThat(patch(table + "/" + id, admin, Map.of("cvss_score", 5.0))).hasStatusOk();
    assertThat(field(table, id, "severity")).isEqualTo("MEDIUM");

    // api_name은 {scope}.{name}으로 자동 설정되고, 스크립트 레코드는 Update Set에 캡처된다
    assertThat(field("sys_script_include", include, "api_name")).isEqualTo("global." + utils);
    assertThat(captured("sys_script_" + rule)).isPositive();
    assertThat(captured("sys_script_include_" + include)).isPositive();
  }

  @Test
  void rulesRunInOrderWithConditionAndInheritedTable() {
    String table = vulnTable("c_order");
    rule(
        table,
        "before",
        "insert",
        200,
        null,
        "current.setValue('title', current.getValue('title') + 'B');");
    rule(
        table,
        "before",
        "insert",
        100,
        null,
        "current.setValue('title', current.getValue('title') + 'A');");
    rule(
        table,
        "before",
        "insert",
        300,
        "titleSTARTSWITHx",
        "current.setValue('title', current.getValue('title') + 'C');");
    String x = create(admin, table, Map.of("title", "x"));
    String y = create(admin, table, Map.of("title", "y"));
    assertThat(field(table, x, "title")).isEqualTo("xABC");
    assertThat(field(table, y, "title")).isEqualTo("yAB");
  }

  @Test
  void parentTableRulesRunForChildTable() {
    String child = uniqueName("c_task");
    create(
        admin,
        "sys_db_object",
        Map.of(
            "name", child, "label", "Child", "super_class", sysIdOf("sys_db_object", "name=task")));
    String marker = uniqueName("m");
    rule(
        "task",
        "before",
        "insert",
        100,
        "short_descriptionSTARTSWITH" + marker,
        "current.setValue('description', 'from task rule');");
    String id = create(admin, child, Map.of("short_description", marker + " child"));
    assertThat(field(child, id, "description")).isEqualTo("from task rule");
  }

  @Test
  void abortActionReturns409AndSavesNothing() {
    String table = vulnTable("c_abort");
    rule(
        table,
        "before",
        "insert",
        100,
        null,
        "if (current.getValue('cvss_score') > 10) { gs.addErrorMessage('CVSS는 10 이하입니다');"
            + " current.setAbortAction(true); }");
    MvcTestResult r = post("/api/v1/table/" + table, admin, Map.of("title", "x", "cvss_score", 11));
    assertThat(r).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("RECORD_ABORTED");
    assertThat((String) JsonPath.read(body(r), "$.detail")).isEqualTo("CVSS는 10 이하입니다");
    assertThat(count(table)).isZero();
  }

  @Test
  void runtimeErrorsRollBackBeforeAndAfter() {
    String table = vulnTable("c_err");
    rule(table, "after", "insert", 100, "title=after", "null.boom();");
    rule(table, "before", "insert", 100, "title=before", "throw new Error('secret detail');");
    for (String title : List.of("before", "after")) {
      MvcTestResult r = post("/api/v1/table/" + table, admin, Map.of("title", title));
      assertThat(r).as(title).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
      assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("SCRIPT_ERROR");
      // 상세는 응답에 없고 syslog에만
      assertThat(body(r)).doesNotContain("secret detail").doesNotContain("boom");
    }
    assertThat(count(table)).isZero();
    assertThat(syslog("secret detail")).isPositive();
  }

  @Test
  void infiniteLoopIsStoppedWithinTimeoutAndRolledBack() {
    String table = vulnTable("c_loop");
    rule(table, "before", "insert", 100, null, "while (true) {}");
    long start = System.nanoTime();
    MvcTestResult r = post("/api/v1/table/" + table, admin, Map.of("title", "x"));
    long ms = (System.nanoTime() - start) / 1_000_000;
    assertThat(r).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("SCRIPT_TIMEOUT");
    assertThat(ms).isLessThan(8_000);
    assertThat(count(table)).isZero();
  }

  @Test
  void recursiveRulesStopAtDepthLimit() {
    String table = vulnTable("c_rec");
    rule(
        table,
        "after",
        "insert",
        100,
        null,
        "const r = new Record('" + table + "'); r.setValue('title', 'again'); r.insert();");
    MvcTestResult r = post("/api/v1/table/" + table, admin, Map.of("title", "x"));
    assertThat(r).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(count(table)).isZero();
    assertThat(syslog("nesting depth")).isPositive();
  }

  @Test
  void queryRuleFiltersListAndGet() {
    String table = vulnTable("c_query");
    create(admin, table, Map.of("title", "visible"));
    String hidden = create(admin, table, Map.of("title", "hidden"));
    rule(table, "query", "", 100, null, "current.addQuery('title', '!=', 'hidden');");
    MvcTestResult list = get("/api/v1/table/" + table, admin);
    assertThat((List<String>) JsonPath.read(body(list), "$.result[*].title"))
        .containsExactly("visible");
    assertThat(get("/api/v1/table/" + table + "/" + hidden, admin)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void displayRuleFillsScratchpad() {
    String table = vulnTable("c_disp");
    String id = create(admin, table, Map.of("title", "x", "cvss_score", 7.5));
    rule(
        table,
        "display",
        "",
        100,
        null,
        "g_scratchpad.score = current.getValue('cvss_score') * 2;");
    ScriptBusinessRuleRunner brs = brRunner;
    var ctx = RecordContext.system(TenantKey.of(DEMO));
    var records = runner.records();
    var meta = records.table(ctx, table);
    var row =
        records
            .get(ctx, table, UUID.fromString(id), com.vulnops.platform.record.DisplayMode.FALSE)
            .orElseThrow();
    Map<String, Object> pad = brs.display(ctx, meta, row);
    assertThat(((Number) pad.get("score")).doubleValue()).isEqualTo(15.0);
  }

  // ---------------------------------------------------------------- include 규칙

  @Test
  void packagePrivateIncludeIsOnlyAvailableInItsScope() {
    String scope = uniqueName("x_s").replace("-", "");
    String scopeId = create(admin, "sys_scope", Map.of("scope", scope, "name", scope));
    include("Hidden", "({ answer: () => 'secret' })", scopeId, "package_private", false);

    // 같은 스코프 BR은 이름만으로 사용 가능
    String same = vulnTable("c_pp_same");
    rule(
        same,
        "before",
        "insert",
        100,
        null,
        "current.setValue('severity', include('Hidden').answer());",
        scopeId);
    String ok = create(admin, same, Map.of("title", "x"));
    assertThat(field(same, ok, "severity")).isEqualTo("secret");

    // 다른 스코프(global)에서는 거부
    String other = vulnTable("c_pp_other");
    rule(other, "before", "insert", 100, null, "include('" + scope + ".Hidden');");
    assertThat(post("/api/v1/table/" + other, admin, Map.of("title", "x")))
        .hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(count(other)).isZero();
    assertThat(syslog("cannot include a package_private Script Include: " + scope + ".Hidden"))
        .isPositive();
  }

  @Test
  void circularIncludeFailsWithClearMessage() {
    String a = uniqueName("CycA");
    String b = uniqueName("CycB");
    include(a, "include('" + b + "'); 1;", null, "public", false);
    include(b, "include('" + a + "'); 2;", null, "public", false);
    Map<String, Object> result = background("include('" + a + "');");
    assertThat((String) result.get("error"))
        .contains("Circular include: global." + a + " → global." + b + " → global." + a);
  }

  @Test
  void missingIncludeFails() {
    assertThat((String) background("include('NoSuchInclude_x1');").get("error"))
        .contains("Script Include not found");
  }

  // ---------------------------------------------------------------- 샌드박스

  @Test
  void hostAccessIsBlocked() {
    List<String> escapes =
        List.of(
            "Java.type('java.lang.Runtime').getRuntime().exec('id')",
            "Packages.java.lang.System.exit(0)",
            "java.lang.System.getenv()",
            "load('/etc/passwd')",
            "print('x')",
            "Polyglot.eval('js', '1')",
            "require('fs')",
            "const r = new Record('task'); const h = r[Object.getOwnPropertySymbols(r)[0]];"
                + " h.getClass().forName('java.lang.Runtime')",
            "const r = new Record('task'); const h = r[Object.getOwnPropertySymbols(r)[0]];"
                + " h.host.records()",
            "gs.constructor.constructor('return Java.type(\"java.lang.Runtime\")')()");
    for (String script : escapes) {
      Map<String, Object> result = background(script);
      assertThat(result.get("error")).as(script).isNotNull();
    }
    // 같은 시도를 BR에서 해도 실패 + 롤백
    String table = vulnTable("c_escape");
    rule(table, "before", "insert", 100, null, "Java.type('java.lang.Runtime');");
    assertThat(post("/api/v1/table/" + table, admin, Map.of("title", "x")))
        .hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(count(table)).isZero();
  }

  @Test
  void hostObjectReturnsOnlyPlainValues() {
    String table = vulnTable("c_plain");
    String id = create(admin, table, Map.of("title", "x", "cvss_score", 1.5));
    Map<String, Object> result =
        background(
            "const r = Record.get('"
                + table
                + "', '"
                + id
                + "'); [typeof r.getValue('title'), typeof r.getValue('cvss_score'),"
                + " typeof r.getValue('sys_created_on')].join(',')");
    assertThat(result.get("result")).isEqualTo("string,number,string");
  }

  @Test
  void runsOnVirtualThreads() throws Exception {
    AtomicReference<ScriptRunner.BackgroundResult> out = new AtomicReference<>();
    Thread t =
        Thread.ofVirtual()
            .start(
                () -> out.set(runner.background(RecordContext.system(TenantKey.of(DEMO)), "6*7")));
    t.join(10_000);
    assertThat(out.get().result()).isEqualTo("42");
  }

  // ---------------------------------------------------------------- ACL

  @Test
  void scriptReadsAreLimitedByCallerAcl() {
    // 규칙 없는 테이블 = admin 전용 (P-05)
    String table = vulnTable("c_aclread");
    String id = create(admin, table, Map.of("title", "x"));
    String name = uniqueName("Counter");
    include(
        name,
        "class C { static count(p) { const r = new Record(p.table); r.query(); return r.getRowCount(); }"
            + " static fetch(p) { return Record.get(p.table, p.id) === null ? 'none' : 'found'; } } C;",
        null,
        "public",
        true);
    String itil = itilUser();
    executeAcl("global." + name, "itil");

    Map<String, Object> params = Map.of("table", table, "id", id);
    assertThat(ajaxResult(itil, "global." + name, "count", params)).isEqualTo(0);
    assertThat(ajaxResult(itil, "global." + name, "fetch", params)).isEqualTo("none");
    assertThat(ajaxResult(admin, "global." + name, "count", params)).isEqualTo(1);
    assertThat(ajaxResult(admin, "global." + name, "fetch", params)).isEqualTo("found");

    // 쓰기도 실행 사용자 ACL: itil은 이 테이블에 insert할 수 없다
    include(
        name + "W",
        "({ add: (p) => { const r = new Record(p.table); r.setValue('title', 'w'); return r.insert(); } })",
        null,
        "public",
        true);
    executeAcl("global." + name + "W", "itil");
    assertThat(ajax(itil, "global." + name + "W", "add", params)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(count(table)).isEqualTo(1);
  }

  @Test
  void ajaxRequiresClientCallableAndExecuteAcl() {
    String name = uniqueName("Ajax");
    include(name, "({ hello: (p) => 'hi ' + p.who })", null, "public", false);
    assertThat(ajax(admin, "global." + name, "hello", Map.of("who", "a")))
        .hasStatus(HttpStatus.FORBIDDEN);

    String callable = uniqueName("AjaxOk");
    include(callable, "({ hello: (p) => 'hi ' + p.who })", null, "public", true);
    // admin은 기본 '*' execute 규칙으로 허용, itil은 Include별 규칙이 있어야 한다
    assertThat(ajaxResult(admin, "global." + callable, "hello", Map.of("who", "a")))
        .isEqualTo("hi a");
    String itil = itilUser();
    assertThat(ajax(itil, "global." + callable, "hello", Map.of("who", "a")))
        .hasStatus(HttpStatus.FORBIDDEN);
    executeAcl("global." + callable, "itil");
    assertThat(ajaxResult(itil, "global." + callable, "hello", Map.of("who", "b")))
        .isEqualTo("hi b");
    assertThat(ajax(itil, "global." + callable, "constructor", Map.of()))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(ajax(itil, "global." + callable, "nope", Map.of())).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void scriptTablesAreForScriptAdminsOnly() {
    String itil = itilUser();
    assertThat(get("/api/v1/table/sys_script", itil).getResponse().getHeader("X-Total-Count"))
        .isEqualTo("0");
    assertThat(
            post(
                "/api/v1/table/sys_script",
                itil,
                Map.of("name", "x", "collection", "task", "when", "before", "script", "1")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(post("/api/v1/script/validate", itil, Map.of("script", "1")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(post("/api/v1/script/background", itil, Map.of("script", "1")))
        .hasStatus(HttpStatus.FORBIDDEN);
    // syslog는 엔진 경로로 쓸 수 없다
    assertThat(post("/api/v1/table/syslog", admin, Map.of("level", "info", "source", "x")))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  // ---------------------------------------------------------------- 구문 검사·백그라운드

  @Test
  void syntaxErrorsAreRejectedOnSaveWithLocation() {
    MvcTestResult r =
        post(
            "/api/v1/table/sys_script",
            admin,
            Map.of(
                "name",
                "bad",
                "collection",
                "task",
                "when",
                "before",
                "action_insert",
                true,
                "script",
                "var ok = 1;\nvar a = ;"));
    assertThat(r).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("SCRIPT_SYNTAX_ERROR");
    assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).isEqualTo("script");
    assertThat((String) JsonPath.read(body(r), "$.errors[0].message")).startsWith("line 2,");

    MvcTestResult inc =
        post(
            "/api/v1/table/sys_script_include",
            admin,
            Map.of("name", uniqueName("Bad"), "script", "class {"));
    assertThat(inc).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
  }

  @Test
  void validateApiReportsProblems() {
    MvcTestResult ok = post("/api/v1/script/validate", admin, Map.of("script", "return 1;"));
    assertThat((Boolean) JsonPath.read(body(ok), "$.result.valid")).isTrue();
    MvcTestResult bad =
        post("/api/v1/script/validate", admin, Map.of("script", "x = (", "type", "script_include"));
    assertThat((Boolean) JsonPath.read(body(bad), "$.result.valid")).isFalse();
    assertThat((Integer) JsonPath.read(body(bad), "$.result.errors[0].line")).isEqualTo(1);
  }

  @Test
  void backgroundScriptReturnsResultLogsAndIsAudited() {
    String marker = uniqueName("bg");
    Map<String, Object> result =
        background(
            "gs.info('"
                + marker
                + "', gs.getUserName()); gs.getProperty('vulnops.ui.session_timeout')"
                + " + '|' + gs.getProperty('no.such', 'd') + '|' + gs.hasRole('admin')");
    assertThat(result.get("error")).isNull();
    assertThat(result.get("result")).isEqualTo("30|d|true");
    List<Map<String, Object>> logs = (List<Map<String, Object>>) result.get("logs");
    assertThat(logs)
        .anySatisfy(l -> assertThat((String) l.get("message")).isEqualTo(marker + " admin"));
    assertThat(syslog(marker)).isEqualTo(1);
    long audited =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql(
                        "SELECT count(*) FROM sys_audit WHERE tablename = 'sys_script_background' AND newvalue LIKE ?")
                    .param("%" + marker + "%")
                    .query(Long.class)
                    .single());
    assertThat(audited).isEqualTo(1);
  }

  @Test
  void recordApiCrudGoesThroughEngine() {
    String table = vulnTable("c_crud");
    Map<String, Object> result =
        background(
            "const r = new Record('"
                + table
                + "'); r.setValue('title', 'a'); r.setValue('cvss_score', 3);"
                + " const id = r.insert();"
                + " const g = Record.get('"
                + table
                + "', id); g.setValue('title', 'b'); g.update();"
                + " const q = new Record('"
                + table
                + "'); q.addQuery('title', 'b'); q.addOrCondition('title', 'zz');"
                + " q.orderByDesc('sys_created_on'); q.query(); let n = 0; while (q.next()) { n++; }"
                + " const d = Record.get('"
                + table
                + "', id); d.deleteRecord();"
                + " n + ':' + (Record.get('"
                + table
                + "', id) === null)");
    assertThat(result.get("error")).isNull();
    assertThat(result.get("result")).isEqualTo("1:true");
    // 감사도 같은 경로로 남는다
    long audited =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql("SELECT count(*) FROM sys_audit WHERE tablename = ?")
                    .param(table)
                    .query(Long.class)
                    .single());
    assertThat(audited).isPositive();
  }

  // ---------------------------------------------------------------- 테넌트 격리

  @Test
  void includesAreIsolatedPerTenant() {
    String name = uniqueName("Iso");
    include(name, "'demo-only';", null, "public", false);
    assertThat(background("include('" + name + "')").get("result")).isEqualTo("demo-only");

    String other = "scr" + UUID.randomUUID().toString().substring(0, 6);
    provisioner.provision(TenantKey.of(other), "Script B", "script-b-admin-pw-1");
    ScriptRunner.BackgroundResult r =
        runner.background(RecordContext.system(TenantKey.of(other)), "include('" + name + "')");
    assertThat(r.error()).contains("Script Include not found");
  }

  // ---------------------------------------------------------------- helpers

  @Autowired ScriptBusinessRuleRunner brRunner;

  private String secAdmin() {
    if (secAdmin == null) {
      String token = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
      assertThat(post("/api/v1/auth/elevate", token, Map.of("roles", List.of("security_admin"))))
          .hasStatus(HttpStatus.NO_CONTENT);
      secAdmin = token;
    }
    return secAdmin;
  }

  /** title(string), severity(string), cvss_score(decimal) */
  private String vulnTable(String prefix) {
    String table = uniqueName(prefix);
    create(admin, "sys_db_object", Map.of("name", table, "label", "Script test"));
    addField(table, "title", "string");
    addField(table, "severity", "string");
    addField(table, "cvss_score", "decimal");
    return table;
  }

  private void addField(String table, String element, String type) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    if ("string".equals(type)) {
      v.put("max_length", 100);
    }
    create(admin, "sys_dictionary", v);
  }

  private String rule(
      String table, String when, String actions, int order, String condition, String script) {
    return rule(table, when, actions, order, condition, script, null);
  }

  private String rule(
      String table,
      String when,
      String actions,
      int order,
      String condition,
      String script,
      String scopeId) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", uniqueName("br"));
    v.put("collection", table);
    v.put("when", when);
    v.put("order", order);
    v.put("action_insert", actions.contains("insert"));
    v.put("action_update", actions.contains("update"));
    v.put("action_delete", actions.contains("delete"));
    v.put("script", script);
    if (condition != null) {
      v.put("condition", condition);
    }
    String id = create(admin, "sys_script", v);
    if (scopeId != null) {
      moveToScope("sys_script", id, scopeId);
    }
    return id;
  }

  private String include(
      String name, String script, String scopeId, String access, boolean clientCallable) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", name);
    v.put("script", script);
    v.put("access", access);
    v.put("client_callable", clientCallable);
    String id = create(admin, "sys_script_include", v);
    if (scopeId != null) {
      moveToScope("sys_script_include", id, scopeId);
    }
    return id;
  }

  /**
   * sys_scope는 read_only (앱 스코프 지정은 P-07)라 테스트에서는 SQL로 옮긴 뒤, 엔진 경로로 한 번 수정해 캐시 무효화·api_name 재계산을
   * 일으킨다.
   */
  private void moveToScope(String table, String id, String scopeId) {
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql("UPDATE \"" + table + "\" SET sys_scope = ? WHERE sys_id = ?")
                .params(UUID.fromString(scopeId), UUID.fromString(id))
                .update());
    // 현재 스코프의 레코드만 바꿀 수 있다 (P-07 §2): 그 스코프로 바꿔 수정한 뒤 global로 돌아온다
    switchScope(scopeId);
    try {
      assertThat(patch(table + "/" + id, admin, Map.of("description", "scoped"))).hasStatusOk();
    } finally {
      switchScope(
          tenantJdbc.inTenant(
              TenantKey.of(DEMO),
              j ->
                  j.sql("SELECT sys_id::text FROM sys_scope WHERE scope = 'global'")
                      .query(String.class)
                      .single()));
    }
  }

  private void switchScope(String scopeId) {
    assertThat(
            mvc.put()
                .uri("/api/v1/updateset/scope")
                .header("Authorization", admin)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"sysId\":\"" + scopeId + "\"}")
                .exchange())
        .hasStatusOk();
  }

  private void executeAcl(String apiName, String role) {
    String id =
        create(
            secAdmin(),
            "sys_security_acl",
            Map.of("name", apiName, "type", "script_include", "operation", "execute"));
    create(
        secAdmin(),
        "sys_security_acl_role",
        Map.of("acl", id, "role", sysIdOf("sys_user_role", "name=" + role)));
  }

  private String itilUser() {
    String name = uniqueName("u");
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    create(
        admin,
        "sys_user_has_role",
        Map.of("user", id, "role", sysIdOf("sys_user_role", "name=itil")));
    return TestLogin.bearer(mvc, tenant, name, PASSWORD);
  }

  private Map<String, Object> background(String script) {
    MvcTestResult r = post("/api/v1/script/background", admin, Map.of("script", script));
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result");
  }

  private MvcTestResult ajax(String token, String apiName, String method, Object params) {
    return post("/api/v1/ajax/" + apiName + "/" + method, token, params);
  }

  private Object ajaxResult(String token, String apiName, String method, Object params) {
    MvcTestResult r = ajax(token, apiName, method, params);
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result");
  }

  private Object field(String table, String id, String element) {
    MvcTestResult r = get("/api/v1/table/" + table + "/" + id, admin);
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result." + element);
  }

  private long count(String table) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j -> j.sql("SELECT count(*) FROM \"" + table + "\"").query(Long.class).single());
  }

  private long captured(String updateName) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql("SELECT count(*) FROM sys_update_entry WHERE name = ?")
                .param(updateName)
                .query(Long.class)
                .single());
  }

  private long syslog(String fragment) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql("SELECT count(*) FROM syslog WHERE message LIKE ?")
                .param("%" + fragment + "%")
                .query(Long.class)
                .single());
  }

  private String sysIdOf(String table, String query) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=" + query, admin)), "$.result[0].sys_id");
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = post("/api/v1/table/" + table, token, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private static String uniqueName(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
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

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
