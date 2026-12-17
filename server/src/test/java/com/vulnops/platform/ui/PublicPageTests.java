package com.vulnops.platform.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-20 4단계: 로그인하지 않고 고객 주소로 읽는 공개 페이지 (ADR-009) */
@TestPropertySource(properties = "vulnops.site.base-domain=vulnops.test")
class PublicPageTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String OTHER = "pubother";
  private static final String PASSWORD = "public-page-password-1";
  private static int nextIp = 1;

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;
  @Autowired PlatformTenantRepository tenants;
  @Autowired JdbcClient jdbc;

  private String admin;
  private String ip;

  @BeforeEach
  void setUp() {
    if (tenants.find(TenantKey.of(OTHER)).isEmpty()) {
      provisioner.provision(TenantKey.of(OTHER), "Public page", PASSWORD);
    }
    // 속도 제한은 IP별이므로 시험마다 다른 주소를 쓴다
    ip = "10.9.0." + nextIp++;
    admin = elevated(DEMO, ADMIN_PASSWORD);
  }

  @Test
  void publicPageOpensWithoutSignInAtItsCustomersAddressOnly() {
    String id = pageId();
    create(DEMO, admin, page(id, "public"));

    MvcTestResult r = open(DEMO, id);
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    Map<String, Object> result = JsonPath.read(body(r), "$.result");
    assertThat(result)
        .containsOnlyKeys(
            "page_id", "title", "access", "show_shell", "html", "css", "script", "messages")
        .containsEntry("html", "<p>hi</p>")
        .containsEntry("show_shell", false);
    assertThat((Map<?, ?>) result.get("messages")).hasToString("{page.none=page.none}");

    notFound(OTHER, id);
    // 로그인한 사용자가 남의 주소로 물어도 주소의 테넌트만 본다
    String own = pageId();
    create(OTHER, elevated(OTHER, PASSWORD), page(own, "public"));
    assertThat(open(OTHER, own)).hasStatusOk();
    notFound(DEMO, own);
  }

  @Test
  void everythingElseLooksLikeAMissingPage() {
    String signIn = pageId();
    create(DEMO, admin, page(signIn, "authenticated"));
    String inactive = pageId();
    Map<String, Object> off = page(inactive, "public");
    off.put("active", false);
    create(DEMO, admin, off);
    String open = pageId();
    create(DEMO, admin, page(open, "public"));

    String missing = notFound(DEMO, "pg-missing");
    assertThat(missing).contains("PAGE_NOT_FOUND");
    assertThat(notFound(DEMO, signIn)).isEqualTo(missing);
    assertThat(notFound(DEMO, inactive)).isEqualTo(missing);
    assertThat(notFound(DEMO, "Bad^ORactive=true")).isEqualTo(missing);
    assertThat(notFound("nosuchtenant", open)).isEqualTo(missing);

    // 캐시에 있어도 중지된 테넌트의 페이지는 보이지 않는다
    String suspended = pageId();
    create(OTHER, elevated(OTHER, PASSWORD), page(suspended, "public"));
    assertThat(open(OTHER, suspended)).hasStatusOk();
    status(OTHER, "suspended");
    try {
      assertThat(notFound(OTHER, suspended)).isEqualTo(missing);
    } finally {
      status(OTHER, "active");
    }
    assertThat(open(OTHER, suspended)).hasStatusOk();
  }

  @Test
  void changesAreVisibleRightAfterTheyAreSaved() {
    String id = pageId();
    String sysId = create(DEMO, admin, page(id, "public"));
    assertThat(open(DEMO, id)).hasStatusOk();
    patch(sysId, Map.of("html", "<p>new</p>"));
    assertThat((String) JsonPath.read(body(open(DEMO, id)), "$.result.html"))
        .isEqualTo("<p>new</p>");
    patch(sysId, Map.of("access", "authenticated"));
    notFound(DEMO, id);
    patch(sysId, Map.of("access", "public"));
    assertThat(open(DEMO, id)).hasStatusOk();
    assertThat(call(DEMO, HttpMethod.DELETE, "/api/v1/table/sys_ui_page/" + sysId, admin, null))
        .hasStatus(HttpStatus.NO_CONTENT);
    notFound(DEMO, id);
  }

  @Test
  void onlyReadingOnePageIsPossible() {
    String id = pageId();
    create(DEMO, admin, page(id, "public"));
    for (HttpMethod m :
        List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)) {
      assertThat(call(DEMO, m, "/api/v1/public/page/" + id, null, Map.of()))
          .as(m.name())
          .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    }
    assertThat(call(DEMO, HttpMethod.GET, "/api/v1/public/page", null, null))
        .hasStatus(HttpStatus.NOT_FOUND);
    // 로그인용 API와 다른 API는 그대로 닫혀 있다
    for (String path :
        List.of(
            "/api/v1/ui/page/" + id, "/api/v1/table/sys_ui_page", "/api/v1/public/../auth/me")) {
      assertThat(call(DEMO, HttpMethod.GET, path, null, null).getResponse().getStatus())
          .as(path)
          .isIn(400, 401);
    }
  }

  @Test
  void requestsAreLimitedPerAddress() {
    for (int i = 0; i < PublicPageController.PER_MINUTE; i++) {
      notFound(DEMO, "pg-missing");
    }
    MvcTestResult r = open(DEMO, "pg-missing");
    assertThat(r).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(Integer.parseInt(r.getResponse().getHeader("Retry-After"))).isBetween(1, 60);
    ip = "10.9.1.1";
    notFound(DEMO, "pg-missing");
  }

  // ---------------------------------------------------------------- 도우미

  private static Map<String, Object> page(String id, String access) {
    Map<String, Object> v = new HashMap<>();
    v.put("page_id", id);
    v.put("title", "Public page");
    v.put("access", access);
    v.put("show_shell", true);
    v.put("html", "<p>hi</p>");
    v.put("messages", "page.none");
    return v;
  }

  private static String pageId() {
    return "pg-" + UUID.randomUUID().toString().substring(0, 8);
  }

  private void status(String tenant, String status) {
    jdbc.sql("UPDATE platform.platform_tenant SET status = ? WHERE tenant_key = ?")
        .param(status)
        .param(tenant)
        .update();
  }

  private String elevated(String tenant, String password) {
    MvcTestResult login =
        call(
            tenant,
            HttpMethod.POST,
            "/api/v1/auth/login",
            null,
            Map.of("tenant", tenant, "user_name", "admin", "password", password));
    assertThat(login).as(body(login)).hasStatusOk();
    String token = "Bearer " + JsonPath.read(body(login), "$.result.access_token");
    assertThat(
            call(
                tenant,
                HttpMethod.POST,
                "/api/v1/auth/elevate",
                token,
                Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    return token;
  }

  private String create(String tenant, String token, Map<String, Object> page) {
    MvcTestResult r = call(tenant, HttpMethod.POST, "/api/v1/table/sys_ui_page", token, page);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String sysId, Map<String, Object> values) {
    MvcTestResult r =
        call(DEMO, HttpMethod.PATCH, "/api/v1/table/sys_ui_page/" + sysId, admin, values);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private MvcTestResult open(String tenant, String id) {
    return mvc.get()
        .uri("/api/v1/public/page/{id}", id)
        .with(q -> {
          q.setServerName(tenant + ".vulnops.test");
          q.setRemoteAddr(ip);
          return q;
        })
        .exchange();
  }

  /** 404 본문 (요청 경로만 지운 값) */
  private String notFound(String tenant, String id) {
    MvcTestResult r = open(tenant, id);
    assertThat(r).as(tenant + " " + id).hasStatus(HttpStatus.NOT_FOUND);
    return body(r).replaceAll("\"instance\":\"[^\"]*\",?", "");
  }

  private MvcTestResult call(
      String tenant, HttpMethod method, String uri, String token, Object body) {
    var req =
        mvc.method(method)
            .uri(uri)
            .with(q -> {
              q.setServerName(tenant + ".vulnops.test");
              q.setRemoteAddr(ip);
              return q;
            });
    if (token != null) {
      req = req.header("Authorization", token);
    }
    if (body != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body));
    }
    return req.exchange();
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (java.io.UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
