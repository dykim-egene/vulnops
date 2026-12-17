package com.vulnops.platform.security.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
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
 * P-10 §5 M7.2 인수 조건: Client Credentials 토큰 발급·검증, 연계 사용자 권한 범위(ACL), 즉시 차단, allowed_ips, secret
 * 비노출, 허용 경로, rate limit, 호출 로그, Update Set 캡처 제외.
 */
class OAuthTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired ApiLogWriter apiLog;

  private String admin;
  private String secAdmin;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    secAdmin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    assertThat(post("/api/v1/auth/elevate", secAdmin, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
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

  // ---------------------------------------------------------------- 토큰 발급

  @Test
  void clientCredentialsTokenWithBasicOrPostAuthentication() {
    Client c = newClient(Map.of());

    MvcTestResult basic = tokenBasic(c.clientId(), c.secret());
    assertThat(basic).as(body(basic)).hasStatusOk();
    assertThat(basic.getResponse().getHeader("Cache-Control")).contains("no-store");
    assertThat((String) JsonPath.read(body(basic), "$.token_type")).isEqualTo("Bearer");
    assertThat((Integer) JsonPath.read(body(basic), "$.expires_in")).isEqualTo(1800);
    assertThat(body(basic)).doesNotContain("refresh_token");

    assertThat(token(c.clientId(), c.secret())).hasStatusOk();
  }

  @Test
  void tokenRequestErrorsFollowRfc6749() {
    Client c = newClient(Map.of());
    // 잘못된 secret·없는 client·없는 테넌트는 모두 같은 응답
    for (String[] cred :
        new String[][] {
          {c.clientId(), "wrong-secret"},
          {DEMO + ".doesnotexist", c.secret()},
          {"nosuchtenant.abc", c.secret()},
          {"no-dot", c.secret()}
        }) {
      MvcTestResult r = token(cred[0], cred[1]);
      assertThat(r).hasStatus(HttpStatus.UNAUTHORIZED);
      assertThat(body(r)).isEqualTo("{\"error\":\"invalid_client\"}");
    }
    MvcTestResult grant =
        mvc.post()
            .uri("/oauth/token")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("grant_type", "password")
            .param("client_id", c.clientId())
            .param("client_secret", c.secret())
            .exchange();
    assertThat(grant).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(grant)).contains("unsupported_grant_type");

    MvcTestResult both =
        mvc.post()
            .uri("/oauth/token")
            .header("Authorization", basicHeader(c.clientId(), c.secret()))
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("grant_type", "client_credentials")
            .param("client_id", c.clientId())
            .exchange();
    assertThat(both).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(both)).contains("invalid_request");
  }

  @Test
  void clientWithoutSecretOrOutsideAllowedIpsGetsInvalidClient() {
    String user = integrationUser();
    String id = create(admin, "sys_oauth_client", Map.of("name", "no-secret", "user", user));
    String clientId = clientIdOf(id);
    assertThat(token(clientId, "anything")).hasStatus(HttpStatus.UNAUTHORIZED);

    // MockMvc 요청 주소는 127.0.0.1
    Client restricted = newClient(Map.of("allowed_ips", "10.0.0.0/8, 2001:db8::/32"));
    assertThat(token(restricted.clientId(), restricted.secret()))
        .hasStatus(HttpStatus.UNAUTHORIZED);
    Client allowed = newClient(Map.of("allowed_ips", "10.0.0.0/8,127.0.0.1/32"));
    assertThat(token(allowed.clientId(), allowed.secret())).hasStatusOk();
  }

  // ---------------------------------------------------------------- 저장 규칙·secret

  @Test
  void clientRulesAndSecretIsNeverExposed() {
    String human =
        create(
            admin,
            "sys_user",
            Map.of("user_name", unique("h"), "name", "Human", "password_hash", "pw-123456789"));
    MvcTestResult notIntegration =
        post("/api/v1/table/sys_oauth_client", admin, Map.of("name", "x", "user", human));
    assertThat(notIntegration).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(notIntegration)).contains("\"field\":\"user\"");

    String user = integrationUser();
    Map<String, Object> bad = new LinkedHashMap<>();
    bad.put("name", "bad");
    bad.put("user", user);
    bad.put("token_ttl", 10);
    bad.put("allowed_ips", "10.0.0.0/33, example.com");
    bad.put("rate_limit_per_minute", 0);
    MvcTestResult invalid = post("/api/v1/table/sys_oauth_client", admin, bad);
    assertThat(invalid).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(invalid))
        .contains(
            "\"field\":\"token_ttl\"",
            "\"field\":\"allowed_ips\"",
            "\"field\":\"rate_limit_per_minute\"");

    // client_id는 서버가 정한다 (입력 무시 불가 → 읽기 전용 400)
    Map<String, Object> forged = new LinkedHashMap<>(Map.of("name", "f", "user", user));
    forged.put("client_id", "other.abc");
    assertThat(post("/api/v1/table/sys_oauth_client", admin, forged))
        .hasStatus(HttpStatus.BAD_REQUEST);

    Client c = newClient(Map.of());
    assertThat(c.clientId()).startsWith(DEMO + ".");
    MvcTestResult read = get("/api/v1/table/sys_oauth_client/" + c.sysId(), secAdmin);
    assertThat(read).hasStatusOk();
    assertThat(body(read)).doesNotContain("secret_hash").doesNotContain(c.secret());
    MvcTestResult list =
        get("/api/v1/table/sys_oauth_client?query=secret_hashISNOTEMPTY", secAdmin);
    assertThat(list).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(patch("sys_oauth_client/" + c.sysId(), secAdmin, Map.of("secret_hash", "mine")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    // 감사에는 값이 마스킹된다
    String audit =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql(
                        "SELECT coalesce(string_agg(coalesce(oldvalue,'') || '|' || coalesce(newvalue,''),"
                            + " ','), '')"
                            + " FROM sys_audit WHERE documentkey = ? AND fieldname = 'secret_hash'")
                    .param(UUID.fromString(c.sysId()))
                    .query(String.class)
                    .single());
    assertThat(audit).doesNotContain(c.secret()).doesNotContain("$argon2");

    // security_admin을 활성화하지 않은 admin은 발급 불가
    MvcTestResult noElevate =
        post("/api/v1/oauth/clients/" + c.sysId() + "/secret", admin, Map.of());
    assertThat(noElevate).hasStatus(HttpStatus.FORBIDDEN);

    // 재발급하면 이전 secret은 즉시 무효
    String rotated = issueSecret(c.sysId());
    assertThat(token(c.clientId(), c.secret())).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(token(c.clientId(), rotated)).hasStatusOk();
  }

  @Test
  void oauthClientsAreNotCapturedInUpdateSets() {
    long before = updateEntries();
    Client c = newClient(Map.of());
    patch("sys_oauth_client/" + c.sysId(), admin, Map.of("description", "changed"));
    assertThat(updateEntries()).isEqualTo(before);
  }

  // ---------------------------------------------------------------- 토큰 사용

  @Test
  void integrationTokenCrudWithinAclAndForbiddenOutside() {
    String table = unique("c_oauth");
    create(admin, "sys_db_object", Map.of("name", table, "label", "OAuth test"));
    create(
        admin,
        "sys_dictionary",
        Map.of(
            "name",
            table,
            "element",
            "title",
            "column_label",
            "Title",
            "internal_type",
            "string",
            "max_length",
            100));
    for (String op : List.of("create", "read", "write", "delete")) {
      String acl =
          create(
              secAdmin,
              "sys_security_acl",
              Map.of("name", table, "type", "record", "operation", op));
      create(
          secAdmin,
          "sys_security_acl_role",
          Map.of("acl", acl, "role", sysIdOf("sys_user_role", "name=itil")));
    }
    Client c = newClient(Map.of(), "itil");
    String bearer = bearer(c);

    MvcTestResult created = post("/api/v1/table/" + table, bearer, Map.of("title", "from oauth"));
    assertThat(created).as(body(created)).hasStatus(HttpStatus.CREATED);
    String id = JsonPath.read(body(created), "$.result.sys_id");
    assertThat((String) JsonPath.read(body(created), "$.result.sys_created_by"))
        .isEqualTo(c.userName());
    assertThat(get("/api/v1/table/" + table + "/" + id, bearer)).hasStatusOk();
    assertThat(patch(table + "/" + id, bearer, Map.of("title", "changed"))).hasStatusOk();
    assertThat(
            mvc.delete()
                .uri("/api/v1/table/" + table + "/" + id)
                .header("Authorization", bearer)
                .exchange())
        .hasStatus(HttpStatus.NO_CONTENT);

    // itil에 권한 없는 테이블 → 403
    assertThat(post("/api/v1/table/sys_user_role", bearer, Map.of("name", unique("r"))))
        .hasStatus(HttpStatus.FORBIDDEN);
    // 허용 경로 밖 (auth·elevate·메타데이터 API)
    for (String path :
        List.of(
            "/api/v1/auth/me",
            "/api/v1/updateset/current",
            "/api/v1/ui/page/any",
            "/api/v1/public/page/any")) {
      MvcTestResult r = get(path, bearer);
      assertThat(r).as(path).hasStatus(HttpStatus.FORBIDDEN);
      assertThat(body(r)).contains("\"code\":\"FORBIDDEN\"");
    }
    assertThat(post("/api/v1/auth/elevate", bearer, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.FORBIDDEN);
    // 운영자 API는 테넌트 토큰으로 불가
    assertThat(get("/api/platform/tenants", bearer)).hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void integrationTokenCallsScriptedRest() {
    String apiId = "t_" + UUID.randomUUID().toString().substring(0, 8);
    String def = create(admin, "sys_ws_definition", Map.of("name", "OAuth echo", "api_id", apiId));
    create(
        admin,
        "sys_ws_operation",
        Map.of(
            "web_service_definition",
            def,
            "name",
            "GET /who",
            "http_method",
            "GET",
            "relative_path",
            "/who",
            "script",
            "response.setBody({ user: request.user.userName });"));
    Client c = newClient(Map.of());
    MvcTestResult r = get("/api/v1/x/global/" + apiId + "/who", bearer(c));
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat((String) JsonPath.read(body(r), "$.result.user")).isEqualTo(c.userName());
  }

  @Test
  void deactivationAndIpChangeRejectExistingTokensImmediately() {
    Client c = newClient(Map.of());
    String bearer = bearer(c);
    assertThat(get("/api/v1/table/sys_user", bearer)).hasStatusOk();

    assertThat(patch("sys_oauth_client/" + c.sysId(), admin, Map.of("allowed_ips", "10.1.0.0/16")))
        .hasStatusOk();
    MvcTestResult ip = get("/api/v1/table/sys_user", bearer);
    assertThat(ip).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(body(ip)).contains("Client IP is not allowed");

    assertThat(
            patch(
                "sys_oauth_client/" + c.sysId(), admin, Map.of("allowed_ips", "", "active", false)))
        .hasStatusOk();
    assertThat(get("/api/v1/table/sys_user", bearer)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(token(c.clientId(), c.secret())).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void integrationUserSeesOnlyWhatAclAllows() {
    // sys_user read ACL: 본인 레코드만 (P-05 baseline)
    Client c = newClient(Map.of());
    MvcTestResult r = get("/api/v1/table/sys_user", bearer(c));
    assertThat(r).hasStatusOk();
    assertThat((List<String>) JsonPath.read(body(r), "$.result[*].user_name"))
        .containsExactly(c.userName());
  }

  @Test
  void rateLimitPerClientReturns429WithRetryAfter() {
    Client c = newClient(Map.of("rate_limit_per_minute", 2));
    String bearer = bearer(c);
    MvcTestResult first = get("/api/v1/table/sys_user", bearer);
    assertThat(first).hasStatusOk();
    assertThat(first.getResponse().getHeader("X-RateLimit-Limit")).isEqualTo("2");
    assertThat(first.getResponse().getHeader("X-RateLimit-Remaining")).isEqualTo("1");
    assertThat(first.getResponse().getHeader("X-RateLimit-Reset")).isNotBlank();
    assertThat(get("/api/v1/table/sys_user", bearer)).hasStatusOk();
    MvcTestResult limited = get("/api/v1/table/sys_user", bearer);
    assertThat(limited).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(limited.getResponse().getHeader("Retry-After")).isNotBlank();
    assertThat(body(limited)).contains("\"code\":\"RATE_LIMITED\"");

    // UI 사용자는 제한하지 않는다
    for (int i = 0; i < 3; i++) {
      assertThat(get("/api/v1/table/sys_user?limit=1", admin)).hasStatusOk();
    }
  }

  @Test
  void callsAreLoggedWithoutBodyOrQueryString() {
    Client c = newClient(Map.of());
    String bearer = bearer(c);
    MvcTestResult ok = get("/api/v1/table/sys_user?query=user_nameSTARTSWITHsecret_value", bearer);
    assertThat(ok).as(body(ok)).hasStatusOk();
    String requestId = ok.getResponse().getHeader("X-Request-Id");
    assertThat(get("/api/v1/auth/me", bearer)).hasStatus(HttpStatus.FORBIDDEN);
    token(c.clientId(), "wrong-secret");
    apiLog.flush();

    MvcTestResult logs =
        get(
            "/api/v1/table/sys_api_log?query=client="
                + c.sysId()
                + "^ORDERBYsys_created_on&limit=50",
            admin);
    assertThat(logs).hasStatusOk();
    String b = body(logs);
    List<String> types = JsonPath.read(b, "$.result[*].api_type");
    assertThat(types).contains("token", "table", "other");
    assertThat(b).doesNotContain("secret_value").doesNotContain("?");
    assertThat((List<String>) JsonPath.read(b, "$.result[?(@.api_type=='table')].path"))
        .containsExactly("/api/v1/table/sys_user");
    assertThat((List<String>) JsonPath.read(b, "$.result[?(@.api_type=='table')].request_id"))
        .containsExactly(requestId);
    assertThat(statuses(b, "token")).contains("200", "401");
    assertThat(statuses(b, "other")).containsExactly("403");
    // UI 사용자 호출은 기록하지 않는다
    long uiLogs =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql(
                        "SELECT count(*) FROM sys_api_log WHERE client IS NULL AND api_type NOT IN ('token', 'outbound')")
                    .query(Long.class)
                    .single());
    assertThat(uiLogs).isZero();
  }

  @Test
  void integrationUserCannotLogInToUi() {
    String name = unique("int");
    create(
        admin,
        "sys_user",
        Map.of(
            "user_name",
            name,
            "name",
            name,
            "user_type",
            "integration",
            "password_hash",
            "int-pw-123456"));
    MvcTestResult r =
        mvc.post()
            .uri("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                JSON.writeValueAsString(
                    Map.of("tenant", DEMO, "user_name", name, "password", "int-pw-123456")))
            .exchange();
    assertThat(r).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  // ---------------------------------------------------------------- helpers

  private static List<String> statuses(String body, String apiType) {
    List<Object> raw = JsonPath.read(body, "$.result[?(@.api_type=='" + apiType + "')].status");
    return raw.stream().map(String::valueOf).toList();
  }

  private record Client(String sysId, String clientId, String secret, String userName) {}

  private Client newClient(Map<String, Object> extra, String... roles) {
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
    Map<String, Object> v = new LinkedHashMap<>(extra);
    v.put("name", unique("client"));
    v.put("user", user);
    String id = create(admin, "sys_oauth_client", v);
    String secret = issueSecret(id);
    return new Client(id, clientIdOf(id), secret, userName);
  }

  private String integrationUser() {
    String name = unique("int");
    return create(
        admin, "sys_user", Map.of("user_name", name, "name", name, "user_type", "integration"));
  }

  private String issueSecret(String sysId) {
    MvcTestResult r = post("/api/v1/oauth/clients/" + sysId + "/secret", secAdmin, Map.of());
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
    return JsonPath.read(body(r), "$.result.client_secret");
  }

  private String clientIdOf(String sysId) {
    return JsonPath.read(
        body(get("/api/v1/table/sys_oauth_client/" + sysId, admin)), "$.result.client_id");
  }

  private String bearer(Client c) {
    MvcTestResult r = token(c.clientId(), c.secret());
    assertThat(r).as(body(r)).hasStatusOk();
    return "Bearer " + JsonPath.read(body(r), "$.access_token");
  }

  private MvcTestResult token(String clientId, String secret) {
    return mvc.post()
        .uri("/oauth/token")
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .param("grant_type", "client_credentials")
        .param("client_id", clientId)
        .param("client_secret", secret)
        .exchange();
  }

  private MvcTestResult tokenBasic(String clientId, String secret) {
    return mvc.post()
        .uri("/oauth/token")
        .header("Authorization", basicHeader(clientId, secret))
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .param("grant_type", "client_credentials")
        .exchange();
  }

  private static String basicHeader(String clientId, String secret) {
    return "Basic "
        + Base64.getEncoder()
            .encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
  }

  private long updateEntries() {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j -> j.sql("SELECT count(*) FROM sys_update_entry").query(Long.class).single());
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
