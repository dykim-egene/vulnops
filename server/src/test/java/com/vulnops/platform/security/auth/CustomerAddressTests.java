package com.vulnops.platform.security.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-04 §11 인수 조건: 주소와 테넌트가 다른 요청 거부. Explorer가 자기 포트를 호출하므로 실제 포트로 띄운다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = "vulnops.site.base-domain=vulnops.test")
class CustomerAddressTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String OTHER = "acmehost";
  private static final String OTHER_PASSWORD = "acme-host-admin-pw-1";
  private static final String DEMO_HOST = DEMO + ".vulnops.test";
  private static final String OTHER_HOST = OTHER + ".vulnops.test";

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;
  @Autowired PlatformTenantRepository tenants;
  @Autowired TenantJdbc tenantJdbc;

  @BeforeEach
  void otherTenant() {
    if (tenants.find(TenantKey.of(OTHER)).isEmpty()) {
      provisioner.provision(TenantKey.of(OTHER), "Customer address", OTHER_PASSWORD);
    }
  }

  @Test
  void siteReturnsTheCustomerWithoutCheckingThatItExists() {
    assertThat(site(DEMO_HOST)).isEqualTo(DEMO);
    assertThat(site("nosuchtenant.vulnops.test")).isEqualTo("nosuchtenant");
  }

  @Test
  void hostsThatAreNotCustomerAddressesAreNotFound() {
    String token = bearer(login(DEMO_HOST, DEMO, ADMIN_PASSWORD));
    for (String host :
        List.of("vulnops.test", "demo.dev.vulnops.test", "ops.vulnops.test", "127.0.0.1")) {
      for (String path : List.of("/api/v1/auth/site", "/api/v1/auth/me", "/%61pi/v1/auth/me")) {
        MvcTestResult r = call(host, HttpMethod.GET, path, token, null);
        assertThat(r).as(host + path).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(body(r)).contains("UNKNOWN_HOST");
      }
      assertThat(token(host, DEMO + ".x", "y")).hasStatus(HttpStatus.NOT_FOUND);
      assertThat(call(host, HttpMethod.GET, "/actuator/health", null, null)).hasStatusOk();
    }
  }

  @Test
  void loginAtAnotherCustomersAddressFailsWithoutCountingAttempts() {
    for (String password : List.of(ADMIN_PASSWORD, "wrong-password")) {
      MvcTestResult r = login(OTHER_HOST, DEMO, password);
      assertThat(r).hasStatus(HttpStatus.UNAUTHORIZED);
      assertThat(body(r)).contains("INVALID_CREDENTIALS");
      assertThat(r.getResponse().getHeader("Set-Cookie")).isNull();
    }
    Integer failed =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql("SELECT failed_attempts FROM sys_user WHERE user_name = 'admin'")
                    .query(Integer.class)
                    .single());
    assertThat(failed).isZero();
    assertThat(login(DEMO_HOST, DEMO, ADMIN_PASSWORD)).hasStatusOk();
  }

  @Test
  void refreshAndLogoutAtAnotherAddressLeaveTheSessionUsable() {
    Cookie cookie =
        login(DEMO_HOST, DEMO, ADMIN_PASSWORD)
            .getResponse()
            .getCookie(AuthController.REFRESH_COOKIE);
    assertThat(session(OTHER_HOST, "refresh", cookie)).hasStatus(HttpStatus.UNAUTHORIZED);
    MvcTestResult logout = session(OTHER_HOST, "logout", cookie);
    assertThat(logout).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(logout.getResponse().getCookie(AuthController.REFRESH_COOKIE).getMaxAge()).isZero();

    assertThat(session(DEMO_HOST, "refresh", cookie)).hasStatusOk();
  }

  @Test
  void accessTokenWorksOnlyAtItsOwnAddressAndDecidesTheTenant() {
    String token = bearer(login(DEMO_HOST, DEMO, ADMIN_PASSWORD));
    assertThat(call(OTHER_HOST, HttpMethod.GET, "/api/v1/auth/me", token, null))
        .hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(me(DEMO_HOST, token, OTHER_HOST)).hasStatusOk();
    assertThat((String) JsonPath.read(body(me(DEMO_HOST, token, OTHER_HOST)), "$.result.tenant"))
        .isEqualTo(DEMO);
    assertThat(me(OTHER_HOST, token, DEMO_HOST)).hasStatus(HttpStatus.UNAUTHORIZED);

    String other = bearer(login(OTHER_HOST, OTHER, OTHER_PASSWORD));
    assertThat((String) JsonPath.read(body(me(OTHER_HOST, other, DEMO_HOST)), "$.result.tenant"))
        .isEqualTo(OTHER);
  }

  @Test
  void oauthClientWorksOnlyAtItsOwnAddressAndExplorerStillRuns() {
    String admin = bearer(login(DEMO_HOST, DEMO, ADMIN_PASSWORD));
    assertThat(
            call(
                DEMO_HOST,
                HttpMethod.POST,
                "/api/v1/auth/elevate",
                admin,
                Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    String name = "host" + UUID.randomUUID().toString().substring(0, 8);
    String user =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "user_type", "integration"));
    String client = create(admin, "sys_oauth_client", Map.of("name", name, "user", user));
    String secret =
        JsonPath.read(
            body(
                call(
                    DEMO_HOST,
                    HttpMethod.POST,
                    "/api/v1/oauth/clients/" + client + "/secret",
                    admin,
                    Map.of())),
            "$.result.client_secret");
    String clientId =
        JsonPath.read(
            body(
                call(
                    DEMO_HOST,
                    HttpMethod.GET,
                    "/api/v1/table/sys_oauth_client/" + client,
                    admin,
                    null)),
            "$.result.client_id");

    MvcTestResult denied = token(OTHER_HOST, clientId, secret);
    assertThat(denied).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(body(denied)).isEqualTo("{\"error\":\"invalid_client\"}");
    MvcTestResult issued = token(DEMO_HOST, clientId, secret);
    assertThat(issued).as(body(issued)).hasStatusOk();
    String oauth = "Bearer " + JsonPath.read(body(issued), "$.access_token");
    String path = "/api/v1/table/sys_choice?limit=1";
    assertThat(call(OTHER_HOST, HttpMethod.GET, path, oauth, null))
        .hasStatus(HttpStatus.UNAUTHORIZED);
    int direct = call(DEMO_HOST, HttpMethod.GET, path, oauth, null).getResponse().getStatus();
    assertThat(direct).isNotIn(401, 404);

    // Explorer는 127.0.0.1로 연결하지만 고객 주소의 검사를 그대로 통과한다 (§11.4)
    Map<String, Object> request =
        Map.of("method", "GET", "path", "/api/v1/table/sys_choice", "query", Map.of("limit", "1"));
    assertThat(explorer(admin, request)).isEqualTo(200);
    Map<String, Object> runAs = new java.util.LinkedHashMap<>(request);
    runAs.put("runAs", "oauth_client:" + client);
    assertThat(explorer(admin, runAs)).isEqualTo(direct);

    String collection = create(admin, "sys_rest_test_collection", Map.of("name", name));
    create(
        admin,
        "sys_rest_test",
        Map.of(
            "collection", collection,
            "name", "read",
            "http_method", "GET",
            "path", "/api/v1/table/sys_choice",
            "expected_status", 200));
    MvcTestResult run =
        call(
            DEMO_HOST,
            HttpMethod.POST,
            "/api/v1/rest-explorer/collections/" + collection + "/run",
            admin,
            Map.of());
    assertThat((Integer) JsonPath.read(body(run), "$.result.passed")).as(body(run)).isEqualTo(1);
  }

  // ---------------------------------------------------------------- 헬퍼

  private int explorer(String token, Map<String, Object> request) {
    MvcTestResult r =
        call(DEMO_HOST, HttpMethod.POST, "/api/v1/rest-explorer/execute", token, request);
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result.status");
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = call(DEMO_HOST, HttpMethod.POST, "/api/v1/table/" + table, token, values);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private String site(String host) {
    MvcTestResult r = call(host, HttpMethod.GET, "/api/v1/auth/site", null, null);
    assertThat(r).hasStatusOk();
    return JsonPath.read(body(r), "$.result.tenant");
  }

  private MvcTestResult login(String host, String tenant, String password) {
    return call(
        host,
        HttpMethod.POST,
        "/api/v1/auth/login",
        null,
        Map.of("tenant", tenant, "user_name", "admin", "password", password));
  }

  private static String bearer(MvcTestResult login) {
    assertThat(login).as(body(login)).hasStatusOk();
    return "Bearer " + JsonPath.read(body(login), "$.result.access_token");
  }

  private MvcTestResult session(String host, String action, Cookie cookie) {
    return mvc.post().uri(uri(host, "/api/v1/auth/" + action)).cookie(cookie).exchange();
  }

  private MvcTestResult me(String host, String token, String forwardedHost) {
    return mvc.get()
        .uri(uri(host, "/api/v1/auth/me"))
        .header("Authorization", token)
        .header("X-Forwarded-Host", forwardedHost)
        .header("Forwarded", "host=" + forwardedHost)
        .exchange();
  }

  private MvcTestResult token(String host, String clientId, String secret) {
    return mvc.post()
        .uri(uri(host, "/oauth/token"))
        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
        .param("grant_type", "client_credentials")
        .param("client_id", clientId)
        .param("client_secret", secret)
        .exchange();
  }

  private MvcTestResult call(
      String host, HttpMethod method, String path, String token, Map<String, ?> json) {
    var request = mvc.method(method).uri(uri(host, path));
    if (token != null) {
      request.header("Authorization", token);
    }
    if (json != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(json));
    }
    return request.exchange();
  }

  private static URI uri(String host, String path) {
    return URI.create("http://" + host + path);
  }

  private static String body(MvcTestResult r) {
    return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }
}
