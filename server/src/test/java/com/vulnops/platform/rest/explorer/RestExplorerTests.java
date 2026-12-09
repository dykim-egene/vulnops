package com.vulnops.platform.rest.explorer;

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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-10 M7.4: ws_access, OpenAPI 자동 생성, REST API Explorer 실행기·테스트 컬렉션. Explorer는 서버가 자기 포트로 HTTP 요청을
 * 보내므로 실제 포트로 띄운다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@SuppressWarnings("unchecked")
class RestExplorerTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "rest-explorer-user-pw-1";

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;

  private String admin;
  private String secAdmin;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    secAdmin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    assertThat(post("/api/v1/auth/elevate", secAdmin, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
  }

  @AfterEach
  void clearCurrentSet() {
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql(
                    "DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%' OR name = 'vulnops.current_scope'")
                .update());
  }

  // ---------------------------------------------------------------- ws_access

  @Test
  void wsAccessFalseBlocksOnlyIntegrationTokens() {
    Client c = newClient("admin");
    String token = bearer(c);
    // baseline: 보안 테이블은 ws_access=false
    MvcTestResult denied = get("/api/v1/table/sys_api_log?limit=1", token);
    assertThat(denied).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(body(denied)).contains("WS_ACCESS_DENIED");
    assertThat(get("/api/v1/openapi/table/sys_credential", token)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(get("/api/v1/table/sys_api_log?limit=1", admin)).hasStatusOk();

    // 끄면 즉시(커밋 후 캐시 무효화) 막히고 다시 켜면 풀린다
    String table = sysIdOf("sys_db_object", "name=sys_rest_test_collection");
    assertThat(get("/api/v1/table/sys_rest_test_collection?limit=1", token)).hasStatusOk();
    assertThat(patch("sys_db_object/" + table, admin, Map.of("ws_access", false))).hasStatusOk();
    try {
      assertThat(get("/api/v1/table/sys_rest_test_collection?limit=1", token))
          .hasStatus(HttpStatus.FORBIDDEN);
      assertThat(get("/api/v1/table/SYS_REST_TEST_COLLECTION?limit=1", token))
          .hasStatus(HttpStatus.FORBIDDEN);
      assertThat(get("/api/v1/table/sys_rest_test_collection?limit=1", admin)).hasStatusOk();
    } finally {
      assertThat(patch("sys_db_object/" + table, admin, Map.of("ws_access", true))).hasStatusOk();
    }
    assertThat(get("/api/v1/table/sys_rest_test_collection?limit=1", token)).hasStatusOk();
  }

  // ---------------------------------------------------------------- OpenAPI

  @Test
  void openApiDocumentFromDictionary() {
    MvcTestResult r = get("/api/v1/openapi/table/sys_rest_test", admin);
    assertThat(r).as(body(r)).hasStatusOk();
    String doc = body(r);
    assertThat((String) JsonPath.read(doc, "$.openapi")).isEqualTo("3.1.0");
    assertThat((Map<String, Object>) JsonPath.read(doc, "$.paths['/api/v1/table/sys_rest_test']"))
        .containsKeys("get", "post");
    assertThat(
            (Map<String, Object>)
                JsonPath.read(doc, "$.paths['/api/v1/table/sys_rest_test/{sys_id}']"))
        .containsKeys("get", "patch", "put", "delete");
    String props = "$.components.schemas.sys_rest_test.properties";
    assertThat((List<String>) JsonPath.read(doc, props + ".http_method.enum"))
        .contains("GET", "POST", "DELETE");
    assertThat((String) JsonPath.read(doc, props + ".collection.x-reference"))
        .isEqualTo("sys_rest_test_collection");
    assertThat((String) JsonPath.read(doc, props + ".sys_id.format")).isEqualTo("uuid");
    assertThat((Boolean) JsonPath.read(doc, props + ".sys_created_on.readOnly")).isTrue();
    assertThat(
            (List<String>) JsonPath.read(doc, "$.components.schemas.sys_rest_test_input.required"))
        .contains("collection", "name", "path")
        .doesNotContain("sys_id", "order");
    assertThat(
            (Map<String, Object>)
                JsonPath.read(doc, "$.components.schemas.sys_rest_test_input.properties"))
        .doesNotContainKey("sys_created_on");

    // 비밀 필드는 스키마에 없다
    String user = body(get("/api/v1/openapi/table/sys_user", admin));
    assertThat(
            (Map<String, Object>) JsonPath.read(user, "$.components.schemas.sys_user.properties"))
        .containsKey("user_name")
        .doesNotContainKey("password_hash");
    assertThat(get("/api/v1/openapi/table/no_such_table", admin)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void openApiHidesTablesAndFieldsTheCallerCannotRead() {
    String explorer = userWithRole("rest_api_explorer");
    assertThat(get("/api/v1/openapi/table/sys_rest_test", explorer)).hasStatusOk();
    // 테이블 read 권한 없음 → 존재를 숨기는 404
    assertThat(get("/api/v1/openapi/table/sys_credential", explorer))
        .hasStatus(HttpStatus.NOT_FOUND);

    // 필드 read를 admin으로 좁히면 explorer 사용자 스키마에서 빠진다
    String acl =
        create(
            secAdmin,
            "sys_security_acl",
            Map.of(
                "name",
                "sys_rest_test.extract",
                "type",
                "field",
                "operation",
                "read",
                "active",
                true));
    create(
        secAdmin,
        "sys_security_acl_role",
        Map.of("acl", acl, "role", sysIdOf("sys_user_role", "name=admin")));
    try {
      String doc = body(get("/api/v1/openapi/table/sys_rest_test", explorer));
      assertThat(
              (Map<String, Object>)
                  JsonPath.read(doc, "$.components.schemas.sys_rest_test.properties"))
          .containsKey("name")
          .doesNotContainKey("extract");
      String adminDoc = body(get("/api/v1/openapi/table/sys_rest_test", admin));
      assertThat(
              (Map<String, Object>)
                  JsonPath.read(adminDoc, "$.components.schemas.sys_rest_test.properties"))
          .containsKey("extract");
    } finally {
      assertThat(delete("/api/v1/table/sys_security_acl/" + acl, secAdmin))
          .hasStatus(HttpStatus.NO_CONTENT);
    }
  }

  // ---------------------------------------------------------------- Explorer 실행

  @Test
  void explorerExecutesThroughTheRealHttpStackAsCurrentUser() {
    MvcTestResult r =
        post(
            "/api/v1/rest-explorer/execute",
            admin,
            Map.of(
                "method",
                "GET",
                "path",
                "/api/v1/table/sys_user",
                "query",
                Map.of("query", "user_name=admin", "fields", "user_name"),
                "headers",
                Map.of("X-Trace", "explorer")));
    assertThat(r).as(body(r)).hasStatusOk();
    String res = body(r);
    assertThat((Integer) JsonPath.read(res, "$.result.status")).isEqualTo(200);
    assertThat((String) JsonPath.read(res, "$.result.headers.x-total-count")).isEqualTo("1");
    assertThat((String) JsonPath.read(res, "$.result.runAs")).isEqualTo("admin");
    String inner = JsonPath.read(res, "$.result.body");
    assertThat((String) JsonPath.read(inner, "$.result[0].user_name")).isEqualTo("admin");

    // 대상 경로·헤더 제한
    assertThat(execute(admin, "GET", "/api/v1/auth/me", Map.of(), null))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(execute(admin, "GET", "/api/v1/table/../auth/me", Map.of(), null))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(
            execute(
                admin, "GET", "/api/v1/table/sys_user", Map.of("Authorization", "Bearer x"), null))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(execute(admin, "TRACE", "/api/v1/table/sys_user", Map.of(), null))
        .hasStatus(HttpStatus.BAD_REQUEST);

    // 역할 없는 사용자·연계 토큰은 Explorer를 쓸 수 없다
    assertThat(execute(userWithRole(null), "GET", "/api/v1/table/sys_user", Map.of(), null))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(execute(bearer(newClient("admin")), "GET", "/api/v1/table/sys_user", Map.of(), null))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void runAsOAuthClientNeedsElevatedSecurityAdminAndUsesThatUsersPermissions() {
    Client noRoles = newClient();
    Client explorerRole = newClient("rest_api_explorer");
    Map<String, Object> req =
        new LinkedHashMap<>(
            Map.of(
                "method",
                "GET",
                "path",
                "/api/v1/table/sys_rest_test_collection",
                "query",
                Map.of("limit", "1"),
                "runAs",
                "oauth_client:" + explorerRole.sysId()));
    assertThat(post("/api/v1/rest-explorer/execute", admin, req)).hasStatus(HttpStatus.FORBIDDEN);

    MvcTestResult ok = post("/api/v1/rest-explorer/execute", secAdmin, req);
    assertThat(ok).as(body(ok)).hasStatusOk();
    assertThat((Integer) JsonPath.read(body(ok), "$.result.status")).isEqualTo(200);
    assertThat((String) JsonPath.read(body(ok), "$.result.runAs"))
        .contains(explorerRole.clientId());

    req.put("runAs", "oauth_client:" + noRoles.sysId());
    MvcTestResult denied = post("/api/v1/rest-explorer/execute", secAdmin, req);
    assertThat(denied).hasStatusOk();
    int status = JsonPath.read(body(denied), "$.result.status");
    String inner = JsonPath.read(body(denied), "$.result.body");
    assertThat(status == 403 || ((List<?>) JsonPath.read(inner, "$.result")).isEmpty())
        .as(inner)
        .isTrue();

    // ws_access는 runAs 연계 사용자에게도 적용된다 (실제 필터를 타므로)
    req.put("runAs", "oauth_client:" + newClient("admin").sysId());
    req.put("path", "/api/v1/table/sys_api_log");
    MvcTestResult ws = post("/api/v1/rest-explorer/execute", secAdmin, req);
    assertThat((Integer) JsonPath.read(body(ws), "$.result.status")).isEqualTo(403);

    req.put("runAs", "oauth_client:" + UUID.randomUUID());
    assertThat(post("/api/v1/rest-explorer/execute", secAdmin, req))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  // ---------------------------------------------------------------- 테스트 컬렉션

  @Test
  void collectionRunChainsVariablesAndRecordsResultsWithoutBodies() {
    String col = create(admin, "sys_rest_test_collection", Map.of("name", unique("col")));
    String base = "/api/v1/table/sys_rest_test_collection";
    String name = unique("chained");
    test(
        col,
        10,
        "create",
        "POST",
        base,
        Map.of(
            "body",
            "{\"name\":\"" + name + "\"}",
            "expected_status",
            201,
            "extract",
            "{\"id\":\"$.result.sys_id\"}"));
    test(
        col,
        20,
        "read",
        "GET",
        base + "/${id}",
        Map.of(
            "expected_status",
            200,
            "assertions",
            "[{\"path\":\"$.result.name\",\"op\":\"equals\",\"value\":\""
                + name
                + "\"},"
                + "{\"path\":\"$.result.active\",\"op\":\"equals\",\"value\":true}]"));
    test(col, 30, "delete", "DELETE", base + "/${id}", Map.of("expected_status", 204));
    test(col, 40, "gone", "GET", base + "/${id}", Map.of("expected_status", 404));
    test(
        col,
        50,
        "failing",
        "GET",
        base,
        Map.of(
            "query", "{\"limit\":\"1\"}",
            "expected_status", 200,
            "assertions", "[{\"path\":\"$.result[0].no_such\",\"op\":\"exists\"}]"));
    test(col, 60, "inactive", "GET", base, Map.of("active", false, "expected_status", 500));

    MvcTestResult r = post("/api/v1/rest-explorer/collections/" + col + "/run", admin, Map.of());
    assertThat(r).as(body(r)).hasStatusOk();
    String run = body(r);
    assertThat((Integer) JsonPath.read(run, "$.result.passed")).as(run).isEqualTo(4);
    assertThat((Integer) JsonPath.read(run, "$.result.failed")).isEqualTo(1);
    assertThat((String) JsonPath.read(run, "$.result.results[4].message")).contains("no_such");
    String runId = JsonPath.read(run, "$.result.runId");

    String stored =
        body(
            get(
                "/api/v1/table/sys_rest_test_result?query=run_id="
                    + runId
                    + "^ORDERBYsys_created_on",
                admin));
    assertThat((List<?>) JsonPath.read(stored, "$.result")).hasSize(5);
    assertThat((List<Object>) JsonPath.read(stored, "$.result[*].status"))
        .extracting(String::valueOf)
        .containsExactly("201", "200", "204", "404", "200");
    assertThat(stored).doesNotContain(name); // 응답 본문은 저장하지 않는다
    assertThat(get(base + "?query=name=" + name, admin))
        .bodyJson()
        .extractingPath("$.result")
        .asArray()
        .isEmpty();

    // 결과는 이관 대상이 아니고, 케이스는 이관 대상이다
    assertThat(updateEntries("sys_rest_test_result")).isZero();
    assertThat(updateEntries("sys_rest_test")).isPositive();
  }

  // ---------------------------------------------------------------- 헬퍼

  private void test(
      String col, int order, String name, String method, String path, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>(extra);
    v.put("collection", col);
    v.put("name", name);
    v.put("order", order);
    v.put("http_method", method);
    v.put("path", path);
    create(admin, "sys_rest_test", v);
  }

  private record Client(String sysId, String clientId, String secret) {}

  private Client newClient(String... roles) {
    String userName = unique("int");
    String user =
        create(
            admin,
            "sys_user",
            Map.of("user_name", userName, "name", userName, "user_type", "integration"));
    for (String role : roles) {
      create(
          admin,
          "sys_user_has_role",
          Map.of("user", user, "role", sysIdOf("sys_user_role", "name=" + role)));
    }
    String id = create(admin, "sys_oauth_client", Map.of("name", unique("client"), "user", user));
    MvcTestResult s = post("/api/v1/oauth/clients/" + id + "/secret", secAdmin, Map.of());
    assertThat(s).as(body(s)).hasStatusOk();
    String clientId =
        JsonPath.read(
            body(get("/api/v1/table/sys_oauth_client/" + id, admin)), "$.result.client_id");
    return new Client(id, clientId, JsonPath.read(body(s), "$.result.client_secret"));
  }

  private String bearer(Client c) {
    MvcTestResult r =
        mvc.post()
            .uri("/oauth/token")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("grant_type", "client_credentials")
            .param("client_id", c.clientId())
            .param("client_secret", c.secret())
            .exchange();
    assertThat(r).as(body(r)).hasStatusOk();
    return "Bearer " + JsonPath.read(body(r), "$.access_token");
  }

  private String userWithRole(String role) {
    String name = unique("u");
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

  private long updateEntries(String table) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql("SELECT count(*) FROM sys_update_entry WHERE table_name = ?")
                .param(table)
                .query(Long.class)
                .single());
  }

  private MvcTestResult execute(
      String token, String method, String path, Map<String, String> headers, String bodyText) {
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("method", method);
    req.put("path", path);
    req.put("headers", headers);
    req.put("body", bodyText);
    return post("/api/v1/rest-explorer/execute", token, req);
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

  private static String unique(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult delete(String uri, String token) {
    return mvc.delete().uri(uri).header("Authorization", token).exchange();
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
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
