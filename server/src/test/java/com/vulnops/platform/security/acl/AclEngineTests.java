package com.vulnops.platform.security.acl;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-05 §8 인수 조건: Table API 경로에서 record/field/condition ACL, 상속, admin_overrides, security_admin, 캐시
 * 무효화, 테넌트 격리. 규칙 레코드는 elevate한 admin이 Table API로 만든다.
 */
class AclEngineTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "acl-user-pw-1";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;

  /** 테넌트 → admin 토큰 (security_admin 미활성) */
  private final Map<String, String> admins = new HashMap<>();

  /** 테넌트 → security_admin을 활성화한 admin 토큰 */
  private final Map<String, String> secAdmins = new HashMap<>();

  private final Map<String, String> userIds = new HashMap<>();
  private String tenant = DEMO;

  @BeforeEach
  void login() {
    admins.put(DEMO, TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD));
  }

  @Test
  void tableWithoutRulesIsAdminOnly() {
    String table = newTable("c_acl_none");
    String id = create(admin(), table, Map.of("title", "a"));
    String itil = itilUser();

    assertThat(post("/api/v1/table/" + table, itil, Map.of("title", "x")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(get("/api/v1/table/" + table + "/" + id, itil)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(total(get("/api/v1/table/" + table, itil))).isZero();
    assertThat(patch(table + "/" + id, itil, Map.of("title", "y"))).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(delete(table + "/" + id, itil)).hasStatus(HttpStatus.FORBIDDEN);

    assertThat(patch(table + "/" + id, admin(), Map.of("title", "y"))).hasStatusOk();
    assertThat(total(get("/api/v1/table/" + table, admin()))).isEqualTo(1);
    assertThat(delete(table + "/" + id, admin())).hasStatus(HttpStatus.NO_CONTENT);
  }

  @Test
  void specificReadRuleOverridesWildcard() {
    String table = newTable("c_acl_read");
    create(admin(), table, Map.of("title", "a"));
    create(admin(), table, Map.of("title", "b"));
    String itil = itilUser();
    assertThat(total(get("/api/v1/table/" + table, itil))).isZero();

    acl(table, "record", "read", List.of("itil"), null);
    assertThat(total(get("/api/v1/table/" + table, itil))).isEqualTo(2);
    // 구체 규칙이 생기면 '*'(admin)는 평가하지 않지만 admin_overrides로 admin도 통과
    assertThat(total(get("/api/v1/table/" + table, admin()))).isEqualTo(2);
  }

  @Test
  void conditionRuleFiltersListWithAccurateTotalsAndPaging() {
    String table = newTable("c_acl_own");
    String u1 = itilUser();
    String u2 = itilUser();
    String u1Id = userIds.get(u1);
    String u2Id = userIds.get(u2);
    for (int i = 0; i < 3; i++) {
      create(admin(), table, Map.of("title", "u1-" + i, "assigned_to", u1Id));
    }
    String other = create(admin(), table, Map.of("title", "u2-0", "assigned_to", u2Id));
    create(admin(), table, Map.of("title", "none"));
    acl(table, "record", "read", List.of(), "assigned_to=javascript:gs.getUserID()");

    MvcTestResult page1 = get("/api/v1/table/" + table + "?limit=2&query=ORDERBYtitle", u1);
    assertThat(total(page1)).isEqualTo(3);
    assertThat((List<String>) JsonPath.read(body(page1), "$.result[*].title"))
        .containsExactly("u1-0", "u1-1");
    MvcTestResult page2 =
        get("/api/v1/table/" + table + "?limit=2&offset=2&query=ORDERBYtitle", u1);
    assertThat((List<String>) JsonPath.read(body(page2), "$.result[*].title"))
        .containsExactly("u1-2");
    // 사용자 조건과 AND
    assertThat(total(get("/api/v1/table/" + table + "?query=titleENDSWITH1", u1))).isEqualTo(1);

    assertThat(get("/api/v1/table/" + table + "/" + other, u1)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(get("/api/v1/table/" + table + "/" + other, u2)).hasStatusOk();
    assertThat(total(get("/api/v1/table/" + table, admin()))).isEqualTo(5);
  }

  @Test
  void deniedWriteIsRolledBackAndNotCaptured() {
    String table = newTable("c_acl_write");
    String u1 = itilUser();
    String u2Id = userIds.get(itilUser());
    String own = create(admin(), table, Map.of("title", "mine", "assigned_to", userIds.get(u1)));
    String theirs = create(admin(), table, Map.of("title", "theirs", "assigned_to", u2Id));
    acl(table, "record", "read", List.of("itil"), null);
    acl(table, "record", "write", List.of("itil"), "assigned_to=javascript:gs.getUserID()");

    assertThat(patch(table + "/" + theirs, u1, Map.of("title", "hacked")))
        .hasStatus(HttpStatus.FORBIDDEN);
    MvcTestResult after = get("/api/v1/table/" + table + "/" + theirs, admin());
    assertThat((String) JsonPath.read(body(after), "$.result.title")).isEqualTo("theirs");
    assertThat((Integer) JsonPath.read(body(after), "$.result.sys_mod_count")).isZero();
    assertThat(patch(table + "/" + own, u1, Map.of("title", "updated"))).hasStatusOk();

    // 메타데이터 쓰기가 ACL에서 거부되면 Update Set에도 남지 않는다
    long entries = updateEntries();
    assertThat(post("/api/v1/table/sys_properties", u1, Map.of("name", "x.acl", "value", "1")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(updateEntries()).isEqualTo(entries);
  }

  @Test
  void deniedReadFieldsAreRemovedAndCannotBeQueried() {
    String table = newTable("c_acl_fread");
    String id = create(admin(), table, Map.of("title", "t", "secret_note", "classified"));
    String itil = itilUser();
    acl(table, "record", "read", List.of("itil"), null);
    acl(table + ".secret_note", "field", "read", List.of("admin"), null);

    String single = body(get("/api/v1/table/" + table + "/" + id, itil));
    assertThat(single).contains("\"title\"").doesNotContain("secret_note", "classified");
    String list = body(get("/api/v1/table/" + table, itil));
    assertThat(list).contains("\"title\"").doesNotContain("secret_note");
    assertThat(body(get("/api/v1/table/" + table + "?query=secret_noteSTARTSWITHc", itil)))
        .contains("INVALID_QUERY");
    assertThat(get("/api/v1/table/" + table + "?query=ORDERBYsecret_note", itil))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(get("/api/v1/table/" + table + "?query=titleSAMEASsecret_note", itil))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(get("/api/v1/table/" + table + "/" + id, admin()))).contains("classified");
  }

  @Test
  void deniedWriteFieldsReturn403WithFieldErrors() {
    String table = newTable("c_acl_fwrite");
    String id = create(admin(), table, Map.of("title", "t"));
    String itil = itilUser();
    for (String op : List.of("read", "write", "create")) {
      acl(table, "record", op, List.of("itil"), null);
    }
    acl(table + ".secret_note", "field", "write", List.of("admin"), null);

    MvcTestResult denied = patch(table + "/" + id, itil, Map.of("title", "ok", "secret_note", "x"));
    assertThat(denied).hasStatus(HttpStatus.FORBIDDEN);
    assertThat((List<String>) JsonPath.read(body(denied), "$.errors[*].field"))
        .containsExactly("secret_note");
    assertThat(
            (String)
                JsonPath.read(
                    body(get("/api/v1/table/" + table + "/" + id, admin())), "$.result.title"))
        .isEqualTo("t");
    assertThat(patch(table + "/" + id, itil, Map.of("title", "ok"))).hasStatusOk();
    // create 규칙이 없으면 field write로 대체
    assertThat(post("/api/v1/table/" + table, itil, Map.of("title", "n", "secret_note", "x")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(post("/api/v1/table/" + table, itil, Map.of("title", "n")))
        .hasStatus(HttpStatus.CREATED);
  }

  @Test
  void parentRulesApplyToChildUntilChildHasItsOwn() {
    String parent = uniqueName("c_acl_par");
    create(admin(), "sys_db_object", Map.of("name", parent, "label", "P", "is_extendable", true));
    addField(parent, "title", "string");
    String child = uniqueName("c_acl_chd");
    create(
        admin(),
        "sys_db_object",
        Map.of(
            "name",
            child,
            "label",
            "C",
            "super_class",
            sysIdOf("sys_db_object", "name=" + parent)));
    create(admin(), child, Map.of("title", "c"));
    String itil = itilUser();

    acl(parent, "record", "read", List.of("itil"), null);
    assertThat(total(get("/api/v1/table/" + child, itil))).isEqualTo(1);
    acl(child, "record", "read", List.of("import_admin"), null);
    assertThat(total(get("/api/v1/table/" + child, itil))).isZero();
    assertThat(total(get("/api/v1/table/" + parent, itil))).isEqualTo(1);
  }

  @Test
  void adminOverridesFalseRequiresAdminToMeetCondition() {
    String table = newTable("c_acl_ovr");
    create(admin(), table, Map.of("title", "visible"));
    String hidden = create(admin(), table, Map.of("title", "hidden"));
    acl(table, "record", "read", List.of(), "title=visible", false, null);

    assertThat(total(get("/api/v1/table/" + table, admin()))).isEqualTo(1);
    assertThat(get("/api/v1/table/" + table + "/" + hidden, admin()))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void aclTablesRequireActivatedSecurityAdmin() {
    long entries = updateEntries();
    Map<String, Object> rule = Map.of("name", "task", "type", "record", "operation", "read");
    assertThat(post("/api/v1/table/sys_security_acl", admin(), rule))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(updateEntries()).isEqualTo(entries);
    // admin은 ACL 레코드를 읽을 수는 있다
    assertThat(total(get("/api/v1/table/sys_security_acl?query=name=*", admin()))).isPositive();

    String id =
        create(
            secAdmin(),
            "sys_security_acl",
            Map.of("name", "task", "type", "record", "operation", "read", "active", false));
    assertThat(updateEntries()).isGreaterThan(entries);
    assertThat(delete("sys_security_acl/" + id, secAdmin())).hasStatus(HttpStatus.NO_CONTENT);
  }

  @Test
  void ruleChangesApplyOnNextRequestAndStayInTheirTenant() {
    String suffix = UUID.randomUUID().toString().substring(0, 6).replace("-", "");
    String a = "acla_" + suffix;
    String b = "aclb_" + suffix;
    provisioner.provision(TenantKey.of(a), "ACL A", "acl-a-admin-pw-1");
    provisioner.provision(TenantKey.of(b), "ACL B", "acl-b-admin-pw-1");
    admins.put(a, TestLogin.bearer(mvc, a, "admin", "acl-a-admin-pw-1"));
    admins.put(b, TestLogin.bearer(mvc, b, "admin", "acl-b-admin-pw-1"));

    tenant = b;
    create(admin(), "task", Map.of("short_description", "b task"));
    String itilB = itilUser();
    tenant = a;
    create(admin(), "task", Map.of("short_description", "a task"));
    String itilA = itilUser();

    String rule = acl("task", "record", "read", List.of("itil"), null);
    assertThat(total(get("/api/v1/table/task", itilA))).isEqualTo(1);
    assertThat(total(get("/api/v1/table/task", itilB))).isZero();

    assertThat(patch("sys_security_acl/" + rule, secAdmin(), Map.of("active", false)))
        .hasStatusOk();
    assertThat(total(get("/api/v1/table/task", itilA))).isZero();
  }

  @Test
  void scriptRulesAreEvaluatedPerRow() {
    String table = newTable("c_acl_scr");
    String a = create(admin(), table, Map.of("title", "a"));
    String b = create(admin(), table, Map.of("title", "b"));
    String itil = itilUser();
    acl(
        table,
        "record",
        "read",
        List.of("itil"),
        null,
        true,
        "answer = current.getValue('title') === 'a' && gs.hasRole('itil');");

    // script 규칙은 SQL로 못 내리므로 행 단위로 빼고, 뺀 수를 헤더로 알린다 (P-05 §3.5)
    MvcTestResult list = get("/api/v1/table/" + table, itil);
    assertThat((List<String>) JsonPath.read(body(list), "$.result[*].title")).containsExactly("a");
    assertThat(list.getResponse().getHeader("X-Rows-Removed-By-Security")).isEqualTo("1");
    assertThat(get("/api/v1/table/" + table + "/" + a, itil)).hasStatusOk();
    assertThat(get("/api/v1/table/" + table + "/" + b, itil)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void failingScriptRuleDenies() {
    String table = newTable("c_acl_scrx");
    String id = create(admin(), table, Map.of("title", "a"));
    String itil = itilUser();
    acl(table, "record", "read", List.of("itil"), null, true, "throw new Error('boom');");
    assertThat(get("/api/v1/table/" + table + "/" + id, itil)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void dynamicConditionValuesAreEvaluated() {
    String table = newTable("c_acl_dyn");
    create(admin(), table, Map.of("title", "x-a"));
    create(admin(), table, Map.of("title", "y-b"));
    String itil = itilUser();
    acl(table, "record", "read", List.of("itil"), "titleSTARTSWITHjavascript:'x' + '-'");
    MvcTestResult list = get("/api/v1/table/" + table, itil);
    assertThat(total(list)).isEqualTo(1);
    assertThat((List<String>) JsonPath.read(body(list), "$.result[*].title"))
        .containsExactly("x-a");
  }

  @Test
  void conditionIsValidatedOnSave() {
    String table = newTable("c_acl_val");
    for (String bad : List.of("nosuch=1", "titleBOGUSx")) {
      MvcTestResult r =
          post(
              "/api/v1/table/sys_security_acl",
              secAdmin(),
              Map.of("name", table, "type", "record", "operation", "read", "condition", bad));
      assertThat(r).as(bad).hasStatus(HttpStatus.BAD_REQUEST);
      assertThat((List<String>) JsonPath.read(body(r), "$.errors[*].field")).contains("condition");
    }
    // javascript: 표현식 구문 오류는 422 (P-06)
    MvcTestResult r =
        post(
            "/api/v1/table/sys_security_acl",
            secAdmin(),
            Map.of(
                "name",
                table,
                "type",
                "record",
                "operation",
                "read",
                "condition",
                "assigned_to=javascript:gs.getUserID("));
    assertThat(r).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat((List<String>) JsonPath.read(body(r), "$.errors[*].field")).contains("condition");
  }

  @Test
  void usersReadOnlyTheirOwnUserRecord() {
    String itil = itilUser();
    String other = userIds.get(itilUser());
    MvcTestResult list = get("/api/v1/table/sys_user", itil);
    assertThat(total(list)).isEqualTo(1);
    assertThat((String) JsonPath.read(body(list), "$.result[0].sys_id"))
        .isEqualTo(userIds.get(itil));
    assertThat(get("/api/v1/table/sys_user/" + other, itil)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(patch("sys_user/" + userIds.get(itil), itil, Map.of("name", "x")))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void debugApiIsDisabledByDefault() {
    assertThat(get("/api/v1/acl/debug?table=task&operation=read", admin()))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  // ---------------------------------------------------------------- helpers

  private String admin() {
    return admins.get(tenant);
  }

  private String secAdmin() {
    return secAdmins.computeIfAbsent(
        tenant,
        t -> {
          String password = DEMO.equals(t) ? ADMIN_PASSWORD : passwordOf(t);
          String token = TestLogin.bearer(mvc, t, "admin", password);
          assertThat(
                  post("/api/v1/auth/elevate", token, Map.of("roles", List.of("security_admin"))))
              .hasStatus(HttpStatus.NO_CONTENT);
          return token;
        });
  }

  private static String passwordOf(String tenantKey) {
    return tenantKey.startsWith("acla_") ? "acl-a-admin-pw-1" : "acl-b-admin-pw-1";
  }

  /** 규칙 + Role 연결. 반환: 규칙 sys_id */
  private String acl(String name, String type, String op, List<String> roles, String condition) {
    return acl(name, type, op, roles, condition, true, null);
  }

  private String acl(
      String name,
      String type,
      String op,
      List<String> roles,
      String condition,
      boolean adminOverrides,
      String script) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", name);
    v.put("type", type);
    v.put("operation", op);
    v.put("admin_overrides", adminOverrides);
    if (condition != null) {
      v.put("condition", condition);
    }
    if (script != null) {
      v.put("script", script);
    }
    String id = create(secAdmin(), "sys_security_acl", v);
    for (String role : roles) {
      create(
          secAdmin(),
          "sys_security_acl_role",
          Map.of("acl", id, "role", sysIdOf("sys_user_role", "name=" + role)));
    }
    return id;
  }

  /** 필드 title, secret_note, assigned_to(sys_user)를 가진 테이블 */
  private String newTable(String prefix) {
    String table = uniqueName(prefix);
    create(admin(), "sys_db_object", Map.of("name", table, "label", "ACL test"));
    addField(table, "title", "string");
    addField(table, "secret_note", "string");
    Map<String, Object> ref = new LinkedHashMap<>(fieldValues(table, "assigned_to", "reference"));
    ref.put("reference", "sys_user");
    create(admin(), "sys_dictionary", ref);
    return table;
  }

  private void addField(String table, String element, String type) {
    create(admin(), "sys_dictionary", fieldValues(table, element, type));
  }

  private static Map<String, Object> fieldValues(String table, String element, String type) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    if ("string".equals(type)) {
      v.put("max_length", 100);
    }
    return v;
  }

  /** itil Role 사용자를 만들고 로그인한 토큰 */
  private String itilUser() {
    String name = uniqueName("u");
    String id =
        create(
            admin(),
            "sys_user",
            Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    create(
        admin(),
        "sys_user_has_role",
        Map.of("user", id, "role", sysIdOf("sys_user_role", "name=itil")));
    String token = TestLogin.bearer(mvc, tenant, name, PASSWORD);
    userIds.put(token, id);
    return token;
  }

  private String sysIdOf(String table, String query) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=" + query, admin())), "$.result[0].sys_id");
  }

  private long updateEntries() {
    return tenantJdbc.inTenant(
        TenantKey.of(tenant),
        j -> j.sql("SELECT count(*) FROM sys_update_entry").query(Long.class).single());
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = post("/api/v1/table/" + table, token, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private static String uniqueName(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private static long total(MvcTestResult r) {
    assertThat(r).hasStatusOk();
    return Long.parseLong(r.getResponse().getHeader("X-Total-Count"));
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult delete(String path, String token) {
    return mvc.delete().uri("/api/v1/table/" + path).header("Authorization", token).exchange();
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
