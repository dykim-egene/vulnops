package com.vulnops.platform.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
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
 * P-08 §12 M5.2 인수 조건 (서버): 폼 번들의 UI Policy·Client Script·UI Script, 저장 검사(400·422), Update Set 캡처.
 */
class UiDynamicFormTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "ui-dyn-user-pw-1";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;

  private String admin;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
  }

  @Test
  void bundleIncludesPoliciesScriptsInOrderWithInheritAndView() {
    String parent = uniqueName("c_dyp");
    create(
        admin, "sys_db_object", Map.of("name", parent, "label", "Parent", "is_extendable", true));
    addField(parent, "title", "string");
    addField(parent, "note", "string");
    String child = uniqueName("c_dyc");
    create(
        admin,
        "sys_db_object",
        Map.of(
            "name",
            child,
            "label",
            "Child",
            "super_class",
            sysIdOf("sys_db_object", "name=" + parent)));
    addField(child, "extra", "string");
    String otherView = uniqueName("v");
    String otherViewId = create(admin, "sys_ui_view", Map.of("name", otherView, "title", "o"));

    String late = policy(child, "late", "title=a", 200, Map.of());
    String early = policy(child, "early", "", 50, Map.of());
    policy(child, "other view", "", 10, Map.of("view", otherViewId));
    String inherited = policy(parent, "inherited", "note=x", 100, Map.of("inherit", true));
    policy(parent, "not inherited", "", 100, Map.of());
    create(
        admin,
        "sys_ui_policy_action",
        Map.of("ui_policy", late, "field", "note", "mandatory", "true", "visible", "leave"));
    create(
        admin,
        "sys_ui_policy",
        Map.of("table", child, "short_description", "inactive", "active", false));

    script(child, "second", "onLoad", null, 20, Map.of());
    script(child, "first", "onChange", "title", 10, Map.of());
    script(parent, "parent inherited", "onSubmit", null, 15, Map.of("inherit", true));
    script(parent, "parent only", "onLoad", null, 1, Map.of());
    script(child, "other view", "onLoad", null, 1, Map.of("view", otherViewId));
    String ui = uniqueName("aaa_util");
    create(
        admin, "sys_ui_script", Map.of("name", ui, "script", "function util() {}", "global", true));
    create(admin, "sys_ui_script", Map.of("name", uniqueName("aaa_local"), "script", "1;"));

    String bundle = body(get("/api/v1/ui/form/" + child, admin));
    List<String> policies = JsonPath.read(bundle, "$.result.ui_policies[*].sys_id");
    assertThat(policies).containsExactly(early, inherited, late);
    assertThat((String) JsonPath.read(bundle, "$.result.ui_policies[2].conditions"))
        .isEqualTo("title=a");
    assertThat((Boolean) JsonPath.read(bundle, "$.result.ui_policies[2].reverse_if_false"))
        .isTrue();
    assertThat((String) JsonPath.read(bundle, "$.result.ui_policies[2].actions[0].mandatory"))
        .isEqualTo("true");
    assertThat((String) JsonPath.read(bundle, "$.result.ui_policies[2].actions[0].read_only"))
        .isEqualTo("leave");
    List<String> scripts = JsonPath.read(bundle, "$.result.client_scripts[*].name");
    assertThat(scripts).containsExactly("first", "parent inherited", "second");
    assertThat((String) JsonPath.read(bundle, "$.result.client_scripts[0].field"))
        .isEqualTo("title");
    List<String> uiScripts = JsonPath.read(bundle, "$.result.ui_scripts[*].name");
    assertThat(uiScripts).contains(ui).noneMatch(n -> n.startsWith("aaa_local"));

    String viewBundle = body(get("/api/v1/ui/form/" + child + "?view=" + otherView, admin));
    List<String> viewScripts = JsonPath.read(viewBundle, "$.result.client_scripts[*].name");
    assertThat(viewScripts).containsExactly("other view", "first", "parent inherited", "second");
  }

  @Test
  void bundleShowsPoliciesAndScriptsToNonAdminUsers() {
    String table = uniqueName("c_dyu");
    create(admin, "sys_db_object", Map.of("name", table, "label", "U"));
    addField(table, "title", "string");
    publicRead(table);
    policy(table, "p", "title=a", 100, Map.of());
    script(table, "s", "onLoad", null, 100, Map.of());
    String user = plainUser();
    String bundle = body(get("/api/v1/ui/form/" + table, user));
    assertThat((List<?>) JsonPath.read(bundle, "$.result.ui_policies")).hasSize(1);
    assertThat((List<?>) JsonPath.read(bundle, "$.result.client_scripts")).hasSize(1);
    // 메타데이터 테이블 직접 조회는 admin만 (P-08 §3)
    assertThat(
            get("/api/v1/table/sys_client_script", user).getResponse().getHeader("X-Total-Count"))
        .isEqualTo("0");
  }

  @Test
  void invalidPolicyConditionsAndActionsAreRejected() {
    String table = uniqueName("c_dyv");
    create(admin, "sys_db_object", Map.of("name", table, "label", "V"));
    addField(table, "title", "string");
    Map<String, Object> ref = fieldValues(table, "owner", "reference");
    ref.put("reference", "sys_user");
    create(admin, "sys_dictionary", ref);

    assertFieldError(policyRequest(table, "owner.name=a"), "conditions");
    assertFieldError(policyRequest(table, "titleSAMEASowner.name"), "conditions");
    assertFieldError(policyRequest(table, "title=javascript:gs.getUser()"), "conditions");
    assertFieldError(policyRequest(table, "missing=1"), "conditions");
    assertFieldError(policyRequest(table, "title~~1"), "conditions");
    assertThat(policyRequest(table, "owner=javascript:gs.getUserID()^titleISNOTEMPTY"))
        .hasStatus(HttpStatus.CREATED);
    assertFieldError(
        post(
            "/api/v1/table/sys_ui_policy",
            admin,
            Map.of("table", "x_missing", "short_description", "m")),
        "table");

    String policy = policy(table, "ok", "", 100, Map.of());
    assertFieldError(
        post(
            "/api/v1/table/sys_ui_policy_action",
            admin,
            Map.of("ui_policy", policy, "field", "nope")),
        "field");
    create(admin, "sys_ui_policy_action", Map.of("ui_policy", policy, "field", "title"));
    // (ui_policy, field) unique
    assertThat(
            post(
                "/api/v1/table/sys_ui_policy_action",
                admin,
                Map.of("ui_policy", policy, "field", "title")))
        .hasStatus(HttpStatus.BAD_REQUEST);

    assertFieldError(
        post(
            "/api/v1/table/sys_client_script",
            admin,
            Map.of("name", "c", "table", table, "type", "onChange")),
        "field");
    assertFieldError(
        post(
            "/api/v1/table/sys_client_script",
            admin,
            Map.of("name", "c", "table", table, "type", "onChange", "field", "nope")),
        "field");
  }

  @Test
  void clientScriptSyntaxErrorIs422WithLineAndColumn() {
    String table = uniqueName("c_dys");
    create(admin, "sys_db_object", Map.of("name", table, "label", "S"));
    addField(table, "title", "string");
    MvcTestResult r =
        post(
            "/api/v1/table/sys_client_script",
            admin,
            Map.of(
                "name",
                "bad",
                "table",
                table,
                "type",
                "onLoad",
                "script",
                "function onLoad() {\n  form.setValue('title', ;\n}"));
    assertThat(r).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("SCRIPT_SYNTAX_ERROR");
    assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).isEqualTo("script");
    assertThat((String) JsonPath.read(body(r), "$.errors[0].message")).startsWith("line 2,");

    // async 함수·화살표 함수 등 브라우저 문법은 통과
    script(
        table,
        "async ok",
        "onSubmit",
        null,
        100,
        Map.of(
            "script",
            "async function onSubmit(a) { const x = await Promise.resolve(1); return x === 1; }"));
    assertThat(
            post(
                "/api/v1/table/sys_ui_script",
                admin,
                Map.of("name", uniqueName("bad_ui"), "script", "function (")))
        .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
  }

  @Test
  void dynamicFormMetadataIsCapturedInUpdateSet() {
    String table = uniqueName("c_dyw");
    create(admin, "sys_db_object", Map.of("name", table, "label", "W"));
    addField(table, "title", "string");
    long before = updateEntries();
    String policy = policy(table, "p", "", 100, Map.of());
    create(admin, "sys_ui_policy_action", Map.of("ui_policy", policy, "field", "title"));
    script(table, "s", "onLoad", null, 100, Map.of());
    create(admin, "sys_ui_script", Map.of("name", uniqueName("cap"), "script", "1;"));
    assertThat(updateEntries()).isEqualTo(before + 4);
  }

  // ---------------------------------------------------------------- helpers

  private String policy(
      String table, String desc, String conditions, int order, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("table", table);
    v.put("short_description", desc);
    v.put("conditions", conditions);
    v.put("order", order);
    v.putAll(extra);
    return create(admin, "sys_ui_policy", v);
  }

  private MvcTestResult policyRequest(String table, String conditions) {
    return post(
        "/api/v1/table/sys_ui_policy",
        admin,
        Map.of("table", table, "short_description", "x", "conditions", conditions));
  }

  private String script(
      String table, String name, String type, String field, int order, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", name);
    v.put("table", table);
    v.put("type", type);
    if (field != null) {
      v.put("field", field);
    }
    v.put("order", order);
    v.put("script", "function " + type + "() {}");
    v.putAll(extra);
    return create(admin, "sys_client_script", v);
  }

  private void assertFieldError(MvcTestResult r, String field) {
    assertThat(r).as(body(r)).hasStatus(HttpStatus.BAD_REQUEST);
    List<String> fields = JsonPath.read(body(r), "$.errors[*].field");
    assertThat(fields).contains(field);
  }

  /** 모든 로그인 사용자가 읽을 수 있게 (Role 없는 read ACL) */
  private void publicRead(String table) {
    String sec = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    assertThat(post("/api/v1/auth/elevate", sec, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    for (String name : List.of(table, table + ".*")) {
      create(
          sec,
          "sys_security_acl",
          Map.of(
              "name",
              name,
              "type",
              name.endsWith("*") ? "field" : "record",
              "operation",
              "read",
              "admin_overrides",
              true));
    }
  }

  private String plainUser() {
    String name = uniqueName("u");
    create(admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    return TestLogin.bearer(mvc, DEMO, name, PASSWORD);
  }

  private String sysIdOf(String table, String query) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=" + query, admin)), "$.result[0].sys_id");
  }

  private void addField(String table, String element, String type) {
    create(admin, "sys_dictionary", fieldValues(table, element, type));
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

  private long updateEntries() {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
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

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
