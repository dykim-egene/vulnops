package com.vulnops.platform.log;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** P-17 §A.1~§A.3: 요청 ID, syslog 최소 수준, 처리하지 못한 서버 오류. */
@ExtendWith(OutputCaptureExtension.class)
class SystemLogTests extends AbstractIntegrationTest {

  private static final String SECRET = "SELECT secret_value";
  private static final TenantKey OTHER = TenantKey.of("logother");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired PlatformTenantRepository tenants;
  @Autowired TenantProvisioner provisioner;

  private String admin;

  @TestConfiguration
  static class Failures {

    @RestController
    static class FailingController {

      @GetMapping("/api/v1/test-failure/{kind}/{id}")
      String fail(@PathVariable String kind, @PathVariable String id) throws Throwable {
        throw switch (kind) {
          case "denied" -> new AccessDeniedException("no");
          case "error" -> new StackOverflowError(SECRET);
          case "wrapped" -> new IllegalArgumentException(SECRET, new RuntimeException(SECRET));
          default -> new IllegalStateException(SECRET);
        };
      }
    }
  }

  @BeforeEach
  void setUp() {
    if (tenants.find(OTHER).isEmpty()) {
      provisioner.provision(OTHER, "Other", ADMIN_PASSWORD);
    }
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
  }

  @Test
  void everyApiResponseHasAServerMadeRequestId() {
    MvcTestResult ok =
        mvc.get()
            .uri("/api/v1/auth/me")
            .header("Authorization", admin)
            .header("X-Request-Id", "forged")
            .exchange();
    assertThat(ok).hasStatusOk();
    String id = requestId(ok);
    assertThat(UUID.fromString(id)).isNotNull();
    assertThat(requestId(get("/api/v1/auth/me", admin))).isNotEqualTo(id);
    // 인증에서 거부된 요청
    MvcTestResult denied = mvc.get().uri("/api/v1/auth/me").exchange();
    assertThat(denied).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(UUID.fromString(requestId(denied))).isNotNull();
  }

  @Test
  void scriptLogsAreFoundByTheRequestIdAndFilteredByLevel() {
    String name = "log-" + suffix();
    MvcTestResult rule =
        send(
            "POST",
            "/api/v1/table/sys_script",
            Map.of(
                "name",
                name,
                "collection",
                "sys_user_group",
                "when",
                "before",
                "action_insert",
                true,
                "condition",
                "nameSTARTSWITH" + name,
                "script",
                "gs.info('info-line'); gs.error('error-line');"));
    assertThat(rule).as(body(rule)).hasStatus(HttpStatus.CREATED);

    MvcTestResult first = send("POST", "/api/v1/table/sys_user_group", Map.of("name", name + "1"));
    assertThat(first).as(body(first)).hasStatus(HttpStatus.CREATED);
    assertThat(messages(DEMO, requestId(first)))
        .containsExactlyInAnyOrder("info-line", "error-line");

    property("vulnops.syslog.min_level", "warn");
    try {
      MvcTestResult second =
          send("POST", "/api/v1/table/sys_user_group", Map.of("name", name + "2"));
      assertThat(second).as(body(second)).hasStatus(HttpStatus.CREATED);
      assertThat(messages(DEMO, requestId(second))).containsExactly("error-line");
    } finally {
      property("vulnops.syslog.min_level", "debug");
    }
  }

  @Test
  void unhandledErrorsAreReportedWithoutDetails(CapturedOutput output) {
    for (String kind : List.of("state", "wrapped", "error")) {
      MvcTestResult r = get("/api/v1/test-failure/" + kind + "/1?q=query-value", admin);
      assertThat(r).as(body(r)).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
      String id = requestId(r);
      assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("INTERNAL_ERROR");
      assertThat((String) JsonPath.read(body(r), "$.request_id")).isEqualTo(id);
      assertThat(body(r)).doesNotContain("secret_value", "Exception", "com.vulnops");
      // 스택트레이스는 서버 로그에서 요청 ID로 찾는다
      assertThat(output.getAll()).contains("[" + id + "]");
      List<String> logged = messages(DEMO, id);
      assertThat(logged).hasSize(1);
      assertThat(logged.getFirst())
          .contains("GET /api/v1/test-failure/" + kind + "/1")
          .doesNotContain("secret_value", "query-value");
    }
  }

  @Test
  void repeatedErrorsAreLoggedOnceAndStayInTheirTenant() {
    String other = TestLogin.bearer(mvc, OTHER.value(), "admin", ADMIN_PASSWORD);
    // 다른 테스트가 같은 오류를 먼저 남기지 않은 테넌트
    MvcTestResult first = get("/api/v1/test-failure/state/a", other);
    MvcTestResult second = get("/api/v1/test-failure/state/b", other);
    assertThat(second).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(messages(OTHER.value(), requestId(first))).hasSize(1);
    assertThat(messages(OTHER.value(), requestId(second))).isEmpty();
    assertThat(messages(DEMO, requestId(first))).isEmpty();
  }

  /** 모든 예외를 잡는 처리기가 정해진 응답을 500으로 바꾸지 않는다 */
  @Test
  void knownErrorsKeepTheirStatus() {
    assertThat(get("/api/v1/test-failure/denied/1", admin)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(get("/api/v1/no-such-api", admin)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(get("/api/v1/table/no_such_table", admin)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(send("PATCH", "/api/v1/auth/login", Map.of()))
        .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    assertThat(
            mvc.post()
                .uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{broken"))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(mvc.post().uri("/api/v1/auth/login").contentType("text/csv").content("x"))
        .hasStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
  }

  // ---------------------------------------------------------------- 도우미

  private List<String> messages(String tenant, String requestId) {
    return tenantJdbc.inTenant(
        TenantKey.of(tenant),
        j ->
            j.sql("SELECT message FROM syslog WHERE request_id = ?")
                .param(requestId)
                .query(String.class)
                .list());
  }

  private void property(String name, String value) {
    MvcTestResult found = get("/api/v1/table/sys_properties?query=name=" + name, admin);
    String id = JsonPath.read(body(found), "$.result[0].sys_id");
    assertThat(send("PATCH", "/api/v1/table/sys_properties/" + id, Map.of("value", value)))
        .hasStatusOk();
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult send(String method, String uri, Map<String, Object> body) {
    return mvc.method(HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", admin)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(body))
        .exchange();
  }

  private static String requestId(MvcTestResult r) {
    return r.getResponse().getHeader("X-Request-Id");
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private static String body(MvcTestResult r) {
    return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }
}
