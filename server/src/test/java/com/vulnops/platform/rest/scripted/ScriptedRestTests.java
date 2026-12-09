package com.vulnops.platform.rest.scripted;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.net.URI;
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
 * P-10 §3 M7.1 Scripted REST: 디스패치(경로 변수·버전·구체성·404·405), 권한(roles·rest_endpoint ACL),
 * request·response API, 본문 제한, 저장 검사, include, 샌드박스, 테넌트 격리, Update Set 캡처.
 */
class ScriptedRestTests extends AbstractIntegrationTest {

  private static final String OTHER = "restiso";
  private static final String OTHER_PASSWORD = "rest-iso-admin-pw-1";
  private static final String PASSWORD = "scripted-rest-user-pw-1";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static boolean provisioned;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;

  private String admin;

  @BeforeEach
  void login() {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(OTHER), "Scripted REST isolation", OTHER_PASSWORD);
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

  // ---------------------------------------------------------------- 디스패치

  @Test
  void requestCarriesPathQueryHeadersUserAndIncludeWorks() {
    String inc = "RestUtil" + suffix().replace("-", "");
    create(
        admin,
        "sys_script_include",
        Map.of(
            "name",
            inc,
            "script",
            "class " + inc + " { static greet(n) { return 'hi ' + n; } }\n" + inc + ";"));
    String api = api("Echo");
    operation(
        api,
        "GET",
        "/items/{id}",
        "const U = include('"
            + inc
            + "');\n"
            + "response.setBody({ id: request.pathParams.id, q: request.queryParams.q,"
            + " greet: U.greet(request.user.userName), path: request.path, method: request.method,"
            + " auth: request.headers.authorization === undefined, trace: request.headers['x-trace'] });");

    MvcTestResult r =
        mvc.get()
            .uri(URI.create(url(api, "/items/a%20b?q=1&q=2")))
            .header("Authorization", admin)
            .header("X-Trace", "t-1")
            .exchange();
    assertThat(r).as(body(r)).hasStatusOk();
    String b = body(r);
    assertThat((String) JsonPath.read(b, "$.result.id")).isEqualTo("a b");
    assertThat((List<String>) JsonPath.read(b, "$.result.q")).containsExactly("1", "2");
    assertThat((String) JsonPath.read(b, "$.result.greet")).isEqualTo("hi admin");
    assertThat((String) JsonPath.read(b, "$.result.path")).isEqualTo("/items/a b");
    assertThat((String) JsonPath.read(b, "$.result.method")).isEqualTo("GET");
    assertThat((Boolean) JsonPath.read(b, "$.result.auth")).isTrue();
    assertThat((String) JsonPath.read(b, "$.result.trace")).isEqualTo("t-1");
  }

  @Test
  void literalPathsVersionsAndDefaultVersion() {
    String api = api("Routes");
    operation(api, "GET", "/items/{id}", "response.setBody('param ' + request.pathParams.id);");
    operation(api, "GET", "/items/special", "response.setBody('literal');");
    Map<String, Object> v2 = op(api, "GET", "/items/{id}", "response.setBody('v2');");
    v2.put("version", "v2");
    create(admin, "sys_ws_operation", v2);

    assertThat(result(get(url(api, "/items/special"), admin))).isEqualTo("literal");
    assertThat(result(get(url(api, "/items/x"), admin))).isEqualTo("param x");
    assertThat(result(get(url(api, "/v1/items/x"), admin))).isEqualTo("param x");
    assertThat(result(get(url(api, "/v2/items/x"), admin))).isEqualTo("v2");
  }

  @Test
  void unknownPathsAre404AndWrongMethodIs405() {
    String api = api("Methods");
    operation(api, "GET", "/things", "response.setBody(1);");
    String inactive = operation(api, "GET", "/off", "response.setBody(1);");
    patch(admin, "sys_ws_operation", inactive, Map.of("active", false));

    MvcTestResult post = call(admin, "POST", url(api, "/things"), Map.of());
    assertThat(post).hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    assertThat(post.getResponse().getHeader("Allow")).isEqualTo("GET");
    assertThat(get(url(api, "/nothing"), admin)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(get(url(api, "/off"), admin)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(get("/api/v1/x/global/no_such_api/things", admin)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(get("/api/v1/x/x_none/" + api + "/things", admin)).hasStatus(HttpStatus.NOT_FOUND);
  }

  // ---------------------------------------------------------------- 권한

  @Test
  void operationRolesAndRestEndpointAclAreEnforced() {
    String api = api("Secure");
    Map<String, Object> o = op(api, "GET", "/ping", "response.setBody('pong');");
    o.put("roles", "itil");
    create(admin, "sys_ws_operation", o);
    operation(api, "GET", "/open", "response.setBody('open');");

    String plain = userWithRole(null);
    String itil = userWithRole("itil");
    assertThat(get(url(api, "/ping"), plain)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(result(get(url(api, "/ping"), itil))).isEqualTo("pong");
    assertThat(result(get(url(api, "/open"), plain))).isEqualTo("open");
    assertThat(mvc.get().uri(url(api, "/open")).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);

    // API별 rest_endpoint ACL ({scope}.{api_id})이 * 기본 규칙보다 우선
    String sec = securityAdmin();
    String acl =
        create(
            sec,
            "sys_security_acl",
            Map.of("name", "global." + api, "type", "rest_endpoint", "operation", "execute"));
    create(
        sec,
        "sys_security_acl_role",
        Map.of("acl", acl, "role", sysIdOf("sys_user_role", "name=admin")));
    assertThat(get(url(api, "/open"), plain)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(get(url(api, "/ping"), itil)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(result(get(url(api, "/open"), admin))).isEqualTo("open");
  }

  @Test
  void recordAccessInScriptUsesCallerAcl() {
    String api = api("Acl");
    operation(
        api,
        "GET",
        "/roles",
        "const r = new Record('sys_user_role'); r.query();"
            + " response.setBody(r.getRowCount());");
    assertThat((Integer) JsonPath.read(body(get(url(api, "/roles"), admin)), "$.result"))
        .isPositive();
    // 일반 사용자는 sys_user_role read ACL(admin)이 없어 0건
    assertThat(
            (Integer) JsonPath.read(body(get(url(api, "/roles"), userWithRole(null))), "$.result"))
        .isZero();
  }

  // ---------------------------------------------------------------- response

  @Test
  void responseStatusHeadersErrorsAndBodies() {
    String api = api("Resp");
    operation(
        api,
        "POST",
        "/echo",
        "response.setStatus(201); response.setHeader('X-Trace', 't1');"
            + " response.setHeader('Location', '/x/1'); response.setBody({ got: request.body });");
    operation(api, "GET", "/empty", "");
    operation(api, "GET", "/fail", "response.setError(422, '검증 실패: name');");
    operation(api, "GET", "/cookie", "response.setHeader('Set-Cookie', 'a=b');");
    operation(api, "GET", "/boom", "throw new Error('secret detail');");

    MvcTestResult echo = call(admin, "POST", url(api, "/echo"), Map.of("a", List.of(1, 2)));
    assertThat(echo).hasStatus(HttpStatus.CREATED);
    assertThat(echo.getResponse().getHeader("X-Trace")).isEqualTo("t1");
    assertThat(echo.getResponse().getHeader("Location")).isEqualTo("/x/1");
    assertThat((List<Integer>) JsonPath.read(body(echo), "$.result.got.a")).containsExactly(1, 2);

    assertThat(get(url(api, "/empty"), admin)).hasStatus(HttpStatus.NO_CONTENT);

    MvcTestResult fail = get(url(api, "/fail"), admin);
    assertThat(fail).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat((String) JsonPath.read(body(fail), "$.code")).isEqualTo("SCRIPTED_REST_ERROR");
    assertThat((String) JsonPath.read(body(fail), "$.detail")).isEqualTo("검증 실패: name");

    MvcTestResult cookie = get(url(api, "/cookie"), admin);
    assertThat(cookie).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(cookie.getResponse().getHeader("Set-Cookie")).isNull();

    MvcTestResult boom = get(url(api, "/boom"), admin);
    assertThat(boom).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(body(boom)).doesNotContain("secret detail");
  }

  @Test
  void invalidAndOversizedBodiesAreRejectedBeforeScript() {
    String api = api("Body");
    operation(api, "POST", "/in", "response.setBody('ran');");

    MvcTestResult bad =
        mvc.post()
            .uri(url(api, "/in"))
            .header("Authorization", admin)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{not json")
            .exchange();
    assertThat(bad).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(bad), "$.code")).isEqualTo("INVALID_JSON");

    String big = "\"" + "x".repeat(1024 * 1024 + 10) + "\"";
    MvcTestResult tooLarge =
        mvc.post()
            .uri(url(api, "/in"))
            .header("Authorization", admin)
            .contentType(MediaType.APPLICATION_JSON)
            .content(big)
            .exchange();
    assertThat(tooLarge).hasStatus(HttpStatus.CONTENT_TOO_LARGE);
  }

  // ---------------------------------------------------------------- 샌드박스

  @Test
  void scriptSeesOnlyPlainRequestAndResponseFunctions() {
    String api = api("Sandbox");
    operation(
        api,
        "GET",
        "/probe/{id}",
        "let mutated;\n"
            + "try { request.pathParams.id = 'z'; } catch (e) {}\n"
            + "let host;\n"
            + "try { host = typeof Java !== 'undefined' ? 'java' : 'none'; } catch (e) { host = 'err'; }\n"
            + "response.setBody({ keys: Object.keys(response).sort(), id: request.pathParams.id,"
            + " frozen: Object.isFrozen(request), host: host,"
            + " proto: Object.getPrototypeOf(response.setBody) === Function.prototype });");
    String b = body(get(url(api, "/probe/a"), admin));
    assertThat((List<String>) JsonPath.read(b, "$.result.keys"))
        .containsExactly("setBody", "setError", "setHeader", "setStatus");
    assertThat((String) JsonPath.read(b, "$.result.id")).isEqualTo("a");
    assertThat((Boolean) JsonPath.read(b, "$.result.frozen")).isTrue();
    assertThat((String) JsonPath.read(b, "$.result.host")).isEqualTo("none");
    assertThat((Boolean) JsonPath.read(b, "$.result.proto")).isTrue();

    operation(
        api,
        "GET",
        "/escape",
        "response.setBody(Java.type('java.lang.Runtime').getRuntime().availableProcessors());");
    assertThat(get(url(api, "/escape"), admin)).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
  }

  // ---------------------------------------------------------------- 저장 검사·캡처·격리

  @Test
  void definitionsAndOperationsAreValidatedOnSave() {
    MvcTestResult badApi =
        call(
            admin,
            "POST",
            "/api/v1/table/sys_ws_definition",
            Map.of("name", "x", "api_id", "Bad Id"));
    assertThat(badApi).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((List<String>) JsonPath.read(body(badApi), "$.errors[*].field")).contains("api_id");

    String api = api("Valid");
    String def = sysIdOf("sys_ws_definition", "api_id=" + api);
    MvcTestResult badPath =
        call(admin, "POST", "/api/v1/table/sys_ws_operation", op(api, "GET", "no-slash", ""));
    assertThat(badPath).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((List<String>) JsonPath.read(body(badPath), "$.errors[*].field"))
        .contains("relative_path");

    Map<String, Object> syntax = op(api, "GET", "/s", "response.setBody(;");
    MvcTestResult bad = call(admin, "POST", "/api/v1/table/sys_ws_operation", syntax);
    assertThat(bad).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);

    // 경로·메서드·버전이 같은 operation은 중복 불가
    operation(api, "GET", "/dup", "");
    MvcTestResult dup =
        call(admin, "POST", "/api/v1/table/sys_ws_operation", op(api, "GET", "/dup", ""));
    assertThat(dup.getResponse().getStatus()).isBetween(400, 499);
    assertThat(def).isNotNull();
  }

  @Test
  void definitionsAreCapturedInUpdateSet() {
    String set = create(admin, "sys_update_set", Map.of("name", "REST " + suffix()));
    assertThat(call(admin, "PUT", "/api/v1/updateset/current", Map.of("sysId", set))).hasStatusOk();
    String api = api("Captured");
    operation(api, "GET", "/c", "response.setBody(1);");
    List<String> tables =
        JsonPath.read(
            body(get("/api/v1/table/sys_update_entry?query=update_set=" + set, admin)),
            "$.result[*].table_name");
    assertThat(tables).contains("sys_ws_definition", "sys_ws_operation");
  }

  @Test
  void apisAreTenantScoped() {
    String api = api("Tenant");
    operation(api, "GET", "/t", "response.setBody(1);");
    String other = TestLogin.bearer(mvc, OTHER, "admin", OTHER_PASSWORD);
    assertThat(get(url(api, "/t"), admin)).hasStatusOk();
    assertThat(get(url(api, "/t"), other)).hasStatus(HttpStatus.NOT_FOUND);
  }

  // ---------------------------------------------------------------- helpers

  private String api(String name) {
    String apiId = "t_" + suffix();
    create(admin, "sys_ws_definition", Map.of("name", name, "api_id", apiId));
    return apiId;
  }

  private Map<String, Object> op(String apiId, String method, String path, String script) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("web_service_definition", sysIdOf("sys_ws_definition", "api_id=" + apiId));
    v.put("name", method + " " + path);
    v.put("http_method", method);
    v.put("relative_path", path);
    v.put("script", script);
    return v;
  }

  private String operation(String apiId, String method, String path, String script) {
    return create(admin, "sys_ws_operation", op(apiId, method, path, script));
  }

  private static String url(String apiId, String rest) {
    return "/api/v1/x/global/" + apiId + rest;
  }

  private static Object result(MvcTestResult r) {
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result");
  }

  private String securityAdmin() {
    String sec = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    assertThat(
            call(sec, "POST", "/api/v1/auth/elevate", Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    return sec;
  }

  private String userWithRole(String role) {
    String name = "u_" + suffix();
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    if (role != null) {
      create(
          admin,
          "sys_user_has_role",
          Map.of("user", id, "role", sysIdOf("sys_user_role", "name=" + role)));
    }
    return TestLogin.bearer(mvc, DEMO, name, PASSWORD);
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

  private void patch(String token, String table, String id, Map<String, Object> values) {
    MvcTestResult r = call(token, "PATCH", "/api/v1/table/" + table + "/" + id, values);
    assertThat(r).as(body(r)).hasStatusOk();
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
          case "PATCH" -> mvc.patch().uri(uri);
          default -> throw new IllegalArgumentException(method);
        };
    req = req.header("Authorization", token);
    if (payload != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(payload));
    }
    return req.exchange();
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
