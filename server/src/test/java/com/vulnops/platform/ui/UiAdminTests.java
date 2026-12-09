package com.vulnops.platform.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-08 §12 M5.3 인수 조건 (서버): 관리 메뉴·기본 폼 레코드(baseline-system 1.2.0), 관리자 흐름(테이블 → 필드 → 폼 → 메뉴 →
 * Update Set Export → 다른 테넌트 Import·Preview·Commit), Include 사용처 검색(§9.3).
 */
class UiAdminTests extends AbstractIntegrationTest {

  private static final String TARGET = "uiadmtgt";
  private static final String TARGET_PASSWORD = "ui-admin-target-pw-1";
  private static final String PASSWORD = "ui-admin-user-pw-1";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static boolean provisioned;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;

  private String admin;

  @BeforeEach
  void login() {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(TARGET), "UI admin target", TARGET_PASSWORD);
      provisioned = true;
    }
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
  }

  /** 다른 테스트가 complete 세트에 묶이지 않도록 현재 세트 선택을 지운다 (테스트 정리용 직접 SQL) */
  @AfterEach
  void clearCurrentSet() {
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql(
                    "DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%' OR name = 'vulnops.current_scope'")
                .update());
  }

  // ---------------------------------------------------------------- 관리 메뉴·기본 폼

  @Test
  void adminMenusFollowSpecRoles() {
    String forAdmin = body(get("/api/v1/ui/navigator", admin));
    List<String> apps = JsonPath.read(forAdmin, "$.result.applications[*].title");
    assertThat(apps)
        .contains(
            "System Definition", "System Security", "System UI", "Scripts", "System Update Sets");
    List<String> urls = JsonPath.read(forAdmin, "$.result.applications[*].modules[*].url");
    assertThat(urls).contains("/app/script-background", "/app/updateset-import");

    // script_admin: 스크립트 메뉴는 보이지만 백그라운드 스크립트(admin 전용)는 없다
    String scriptAdmin = userWithRole("script_admin");
    String forScriptAdmin = body(get("/api/v1/ui/navigator", scriptAdmin));
    List<String> scriptApps = JsonPath.read(forScriptAdmin, "$.result.applications[*].title");
    assertThat(scriptApps).contains("Scripts").doesNotContain("System UI", "System Definition");
    List<String> scriptTitles =
        JsonPath.read(forScriptAdmin, "$.result.applications[*].modules[*].title");
    assertThat(scriptTitles)
        .contains("Business Rule", "Script Include")
        .doesNotContain("Background Scripts");
  }

  @Test
  void baselineFormsProvideRelatedLists() {
    String me = sysIdOf("sys_user", "user_name=admin");
    String bundle = body(get("/api/v1/ui/form/sys_user?sys_id=" + me, admin));
    assertThat((String) JsonPath.read(bundle, "$.result.resolved_from"))
        .isEqualTo("sys_user/default");
    List<String> related = JsonPath.read(bundle, "$.result.related_lists[*].table");
    assertThat(related).containsExactly("sys_user_has_role", "sys_user_grmember");
    List<String> layoutFields =
        JsonPath.read(bundle, "$.result.layout.sections[*].elements[*].field");
    assertThat(layoutFields).contains("user_name").doesNotContain("password_hash");

    for (String table :
        List.of(
            "sys_user_group",
            "sys_security_acl",
            "sys_ui_policy",
            "sys_app_application",
            "sys_update_set",
            "sys_remote_update_set")) {
      String b = body(get("/api/v1/ui/form/" + table, admin));
      assertThat((String) JsonPath.read(b, "$.result.resolved_from")).isEqualTo(table + "/default");
      assertThat((List<?>) JsonPath.read(b, "$.result.related_lists")).isNotEmpty();
    }
  }

  @Test
  void blankRelatedListLabelFallsBackToTargetTableLabel() {
    String table = "c_rl_" + suffix();
    create(admin, "sys_db_object", Map.of("name", table, "label", "Related label"));
    Map<String, Object> parent = field(table, "c_parent");
    parent.put("internal_type", "reference");
    parent.put("reference", table);
    parent.remove("max_length");
    create(admin, "sys_dictionary", parent);
    Map<String, Object> rl = new LinkedHashMap<>();
    rl.put("table", table);
    rl.put("field", "c_parent");
    rl.put("label", "");
    rl.put("view", "");
    Map<String, Object> section = new LinkedHashMap<>();
    section.put("id", "main");
    section.put("title", null);
    section.put("columns", 1);
    section.put("elements", List.of(Map.of("field", "c_parent")));
    create(
        admin,
        "sys_ui_form",
        Map.of(
            "table",
            table,
            "view",
            sysIdOf("sys_ui_view", "name=default"),
            "layout",
            Map.of("version", 1, "sections", List.of(section), "related_lists", List.of(rl))));

    String bundle = body(get("/api/v1/ui/form/" + table, admin));
    // 라벨은 선택 입력이다. 비어 있으면 대상 테이블 라벨로 채워 탭 이름이 비지 않는다 (visibleLayout)
    List<String> labels = JsonPath.read(bundle, "$.result.related_lists[*].label");
    assertThat(labels).as(bundle).containsExactly("Related label");
  }

  // ---------------------------------------------------------------- 관리자 흐름 → 다른 테넌트

  @Test
  void tableFieldFormAndMenuMoveToAnotherTenantAndRender() {
    String sfx = suffix();
    String table = "c_adm_" + sfx;
    String set = create(admin, "sys_update_set", Map.of("name", "Admin flow " + sfx));
    assertThat(call(admin, "PUT", "/api/v1/updateset/current", Map.of("sysId", set))).hasStatusOk();

    create(admin, "sys_db_object", Map.of("name", table, "label", "Admin flow"));
    create(admin, "sys_dictionary", field(table, "c_title"));
    create(admin, "sys_dictionary", field(table, "c_note"));
    Map<String, Object> section = new LinkedHashMap<>();
    section.put("id", "main");
    section.put("title", null);
    section.put("columns", 1);
    section.put("elements", List.of(Map.of("field", "c_note"), Map.of("field", "c_title")));
    create(
        admin,
        "sys_ui_form",
        Map.of(
            "table",
            table,
            "view",
            sysIdOf("sys_ui_view", "name=default"),
            "layout",
            Map.of("version", 1, "sections", List.of(section))));
    String app =
        create(admin, "sys_app_application", Map.of("title", "Flow " + sfx, "roles", "admin"));
    create(
        admin,
        "sys_app_module",
        Map.of("title", "Flow list", "application", app, "link_type", "LIST", "name", table));

    assertThat(call(admin, "POST", "/api/v1/updateset/" + set + "/complete")).hasStatusOk();
    MvcTestResult export = call(admin, "GET", "/api/v1/updateset/" + set + "/export");
    assertThat(export).hasStatusOk();

    String tgt = TestLogin.bearer(mvc, TARGET, "admin", TARGET_PASSWORD);
    MvcTestResult imported =
        mvc.post()
            .uri("/api/v1/updateset/import")
            .header("Authorization", tgt)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(export))
            .exchange();
    assertThat(imported).hasStatus(HttpStatus.CREATED);
    String remote = JsonPath.read(body(imported), "$.result.sysId");
    MvcTestResult preview = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/preview");
    assertThat((List<?>) JsonPath.read(body(preview), "$.result.problems")).isEmpty();
    assertThat(call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/commit")).hasStatusOk();

    // 대상 테넌트: 같은 폼 레이아웃·메뉴, Table API로 레코드 저장
    String bundle = body(get("/api/v1/ui/form/" + table, tgt));
    assertThat((String) JsonPath.read(bundle, "$.result.resolved_from"))
        .isEqualTo(table + "/default");
    List<String> fields = JsonPath.read(bundle, "$.result.layout.sections[0].elements[*].field");
    assertThat(fields).containsExactly("c_note", "c_title");
    List<String> tables =
        JsonPath.read(
            body(get("/api/v1/ui/navigator", tgt)), "$.result.applications[*].modules[*].table");
    assertThat(tables).contains(table);
    create(tgt, table, Map.of("c_title", "hello"));
  }

  // ---------------------------------------------------------------- Include 사용처 (§9.3)

  @Test
  void scriptUsagesFindServerAndClientCallersByString() {
    String name = "AdmUtil" + suffix();
    String apiName = "global." + name;
    create(
        admin,
        "sys_script_include",
        Map.of("name", name, "script", "var " + name + " = {}; " + name, "client_callable", true));
    String br =
        create(
            admin,
            "sys_script",
            Map.of(
                "name",
                "uses " + name,
                "collection",
                "task",
                "when",
                "before",
                "action_insert",
                true,
                "script",
                "const u = include('" + name + "');"));
    String acl = aclWithScript("var x = include(\"" + apiName + "\"); answer = true;");
    String client =
        create(
            admin,
            "sys_client_script",
            Map.of(
                "name",
                "calls " + name,
                "table",
                "task",
                "type",
                "onLoad",
                "script",
                "function onLoad() { form.callInclude('" + apiName + "', 'm'); }"));
    create(
        admin,
        "sys_script",
        Map.of(
            "name",
            "other " + name,
            "collection",
            "task",
            "when",
            "before",
            "action_insert",
            true,
            "script",
            "// INCLUDE('" + name.toLowerCase() + "') include('" + name + "x')"));

    MvcTestResult r = get("/api/v1/script/usages?api_name=" + apiName, admin);
    assertThat(r).hasStatusOk();
    List<String> ids = JsonPath.read(body(r), "$.result.usages[*].sys_id");
    assertThat(ids).containsExactlyInAnyOrder(br, acl, client);
    assertThat((String) JsonPath.read(body(r), "$.result.usages[0].table")).isNotBlank();
    assertThat((Boolean) JsonPath.read(body(r), "$.result.truncated")).isFalse();

    assertThat(get("/api/v1/script/usages?api_name=a'b", admin)).hasStatus(HttpStatus.BAD_REQUEST);
    // api_name은 {scope}.{name}(최대 200자)라 이름이 100자 가까워도 조회된다
    assertThat(get("/api/v1/script/usages?api_name=x_vuln." + "a".repeat(98), admin)).hasStatusOk();
    assertThat(get("/api/v1/script/usages?api_name=" + "a".repeat(201), admin))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(get("/api/v1/script/usages?api_name=" + apiName, userWithRole("itil")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(get("/api/v1/script/usages?api_name=" + apiName, userWithRole("script_admin")))
        .hasStatusOk();
  }

  // ---------------------------------------------------------------- 도우미

  private String aclWithScript(String script) {
    String sec = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    assertThat(
            call(sec, "POST", "/api/v1/auth/elevate", Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    return create(
        sec,
        "sys_security_acl",
        Map.of(
            "name", "task",
            "type", "record",
            "operation", "read",
            "script", script,
            "active", false));
  }

  private String userWithRole(String role) {
    String name = "u_" + suffix();
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    create(
        admin,
        "sys_user_has_role",
        Map.of("user", id, "role", sysIdOf("sys_user_role", "name=" + role)));
    return TestLogin.bearer(mvc, DEMO, name, PASSWORD);
  }

  private static Map<String, Object> field(String table, String element) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", "string");
    v.put("max_length", 100);
    return v;
  }

  private String sysIdOf(String table, String query) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=" + query, admin)), "$.result[0].sys_id");
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = call(token, "POST", "/api/v1/table/" + table, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult call(String token, String method, String uri, Object payload) {
    var req =
        switch (method) {
          case "POST" -> mvc.post().uri(uri);
          case "PUT" -> mvc.put().uri(uri);
          case "GET" -> mvc.get().uri(uri);
          default -> throw new IllegalArgumentException(method);
        };
    req = req.header("Authorization", token);
    if (payload != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(payload));
    }
    return req.exchange();
  }

  private MvcTestResult call(String token, String method, String uri) {
    return call(token, method, uri, null);
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
