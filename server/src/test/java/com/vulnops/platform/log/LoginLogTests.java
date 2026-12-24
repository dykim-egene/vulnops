package com.vulnops.platform.log;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.RetentionJob;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-17 §A.4·§A.6: 로그인 기록. */
@ExtendWith(OutputCaptureExtension.class)
class LoginLogTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of("loginlog");
  private static final String PASSWORD = "user-password-123";
  private static final String TABLE_API = "/api/v1/table/sys_login_log";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired PlatformTenantRepository tenants;
  @Autowired TenantProvisioner provisioner;
  @Autowired RetentionJob retention;

  private String admin;

  @BeforeEach
  void setUp() {
    if (tenants.find(TENANT).isEmpty()) {
      provisioner.provision(TENANT, "Login log", ADMIN_PASSWORD);
    }
    admin = TestLogin.bearer(mvc, TENANT.value(), "admin", ADMIN_PASSWORD);
    sql("DELETE FROM sys_login_log");
  }

  @Test
  void loginsAreRecordedWithTheReason() {
    String name = user(Map.of());
    MvcTestResult ok = login(name, PASSWORD);
    assertThat(ok).hasStatusOk();
    assertThat(rows(name)).containsExactly("login|null|127.0.0.1|test-browser");
    // 응답의 요청 ID로 찾을 수 있다
    assertThat(count("request_id = '" + ok.getResponse().getHeader("X-Request-Id") + "'"))
        .isEqualTo(1);
    // 다른 테넌트에는 남지 않는다
    long elsewhere =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql("SELECT count(*) FROM sys_login_log WHERE request_id = ?")
                    .param(ok.getResponse().getHeader("X-Request-Id"))
                    .query(Long.class)
                    .single());
    assertThat(elsewhere).isZero();

    for (int i = 0; i < 5; i++) {
      assertThat(login(name, "wrong")).hasStatus(HttpStatus.UNAUTHORIZED);
    }
    assertThat(login(name, PASSWORD)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(count("reason = 'bad_password'")).isEqualTo(5);
    assertThat(count("reason = 'locked'")).isEqualTo(1);

    String inactive = user(Map.of("active", false));
    assertThat(login(inactive, PASSWORD)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(rows(inactive)).containsExactly("login_failed|inactive|127.0.0.1|test-browser");
  }

  @Test
  void theNameTypedForAnUnknownUserIsNotKept(CapturedOutput output) {
    String typed = "MyPassword-" + suffix();
    assertThat(login(typed, "x")).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(count("event = 'login_failed' AND reason = 'unknown_user' AND \"user\" IS NULL"))
        .isEqualTo(1);
    assertThat(count("sys_login_log::text LIKE '%" + typed + "%'")).isZero();
    assertThat(output.getAll()).contains("unknown user").doesNotContain(typed);
  }

  @Test
  void logoutAndTokenReuseAreRecordedOnce() {
    String name = user(Map.of());
    Cookie first = cookie(login(name, PASSWORD));
    assertThat(session("logout", first)).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(session("logout", first)).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(count("event = 'logout'")).isEqualTo(1);

    Cookie old = cookie(login(name, PASSWORD));
    assertThat(session("refresh", old)).hasStatusOk();
    for (int i = 0; i < 3; i++) {
      assertThat(session("refresh", old)).hasStatus(HttpStatus.UNAUTHORIZED);
    }
    assertThat(count("event = 'token_reuse' AND \"user\" IS NOT NULL")).isEqualTo(1);
  }

  @Test
  void loginWorksWhenTheLogCannotBeWritten() {
    sql("ALTER TABLE sys_login_log RENAME TO sys_login_log_off");
    try {
      assertThat(login("admin", ADMIN_PASSWORD)).hasStatusOk();
      assertThat(login("admin", "wrong")).hasStatus(HttpStatus.UNAUTHORIZED);
    } finally {
      sql("ALTER TABLE sys_login_log_off RENAME TO sys_login_log");
    }
  }

  @Test
  void onlyAdminReadsAndNobodyChangesTheLog() {
    String name = user(Map.of());
    String plain = TestLogin.bearer(mvc, TENANT.value(), name, PASSWORD);
    MvcTestResult list = send("GET", TABLE_API, admin, null);
    assertThat(list).as(body(list)).hasStatusOk();
    String id = JsonPath.read(body(list), "$.result[0].sys_id");
    MvcTestResult hidden = send("GET", TABLE_API, plain, null);
    if (hidden.getResponse().getStatus() == 200) {
      assertThat((List<?>) JsonPath.read(body(hidden), "$.result")).isEmpty();
    } else {
      assertThat(hidden).hasStatus(HttpStatus.FORBIDDEN);
    }
    assertThat(send("GET", TABLE_API + "/" + id, plain, null)).hasStatus(HttpStatus.NOT_FOUND);

    assertThat(send("POST", TABLE_API, admin, Map.of("event", "login")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(send("PATCH", TABLE_API + "/" + id, admin, Map.of("event", "logout")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(send("DELETE", TABLE_API + "/" + id, admin, null)).hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void expiredRowsAreRemovedUnlessRetentionIsZero() {
    for (int age : List.of(10, 200)) {
      sql(
          "INSERT INTO sys_login_log (sys_id, sys_created_by, sys_updated_by, event, sys_created_on)"
              + " VALUES (gen_random_uuid(), 'ret', 'ret', 'login', now() - interval '"
              + age
              + " days')");
    }
    property("0");
    retention.run(RecordContext.system(TENANT), null);
    assertThat(count("sys_created_by = 'ret'")).isEqualTo(2);
    property("180");
    retention.run(RecordContext.system(TENANT), null);
    assertThat(count("sys_created_by = 'ret'")).isEqualTo(1);
  }

  // ---------------------------------------------------------------- 도우미

  private String user(Map<String, Object> extra) {
    String name = "u_" + suffix();
    Map<String, Object> v = new java.util.HashMap<>(extra);
    v.putAll(Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    MvcTestResult r = send("POST", "/api/v1/table/sys_user", admin, v);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    return name;
  }

  private MvcTestResult login(String name, String password) {
    return mvc.post()
        .uri("/api/v1/auth/login")
        .header("User-Agent", "test-browser")
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            JSON.writeValueAsString(
                Map.of("tenant", TENANT.value(), "user_name", name, "password", password)))
        .exchange();
  }

  private static Cookie cookie(MvcTestResult r) {
    String header = r.getResponse().getHeader("Set-Cookie");
    int eq = header.indexOf('=');
    return new Cookie(header.substring(0, eq), header.substring(eq + 1, header.indexOf(';')));
  }

  private MvcTestResult session(String action, Cookie cookie) {
    return mvc.post()
        .uri("/api/v1/auth/" + action)
        .header("Origin", "http://localhost:5173")
        .cookie(cookie)
        .exchange();
  }

  private MvcTestResult send(String method, String uri, String token, Map<String, Object> body) {
    var req = mvc.method(HttpMethod.valueOf(method)).uri(uri).header("Authorization", token);
    if (body != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body));
    }
    return req.exchange();
  }

  private void property(String value) {
    MvcTestResult found =
        send(
            "GET",
            "/api/v1/table/sys_properties?query=name=vulnops.login_log.retention_days",
            admin,
            null);
    String id = JsonPath.read(body(found), "$.result[0].sys_id");
    assertThat(send("PATCH", "/api/v1/table/sys_properties/" + id, admin, Map.of("value", value)))
        .hasStatusOk();
  }

  private List<String> rows(String userName) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    """
                    SELECT l.event || '|' || coalesce(l.reason, 'null') || '|' || l.client_ip
                           || '|' || l.user_agent
                      FROM sys_login_log l JOIN sys_user u ON u.sys_id = l."user"
                     WHERE u.user_name = ?
                    """)
                .param(userName)
                .query(String.class)
                .list());
  }

  private long count(String where) {
    return tenantJdbc.inTenant(
        TENANT,
        j -> j.sql("SELECT count(*) FROM sys_login_log WHERE " + where).query(Long.class).single());
  }

  private void sql(String sql) {
    tenantJdbc.inTenant(TENANT, j -> j.sql(sql).update());
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private static String body(MvcTestResult r) {
    return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }
}
