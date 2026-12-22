package com.vulnops.platform.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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

/** P-15 §A 1단계: 브랜딩 저장 규칙, 권한, 로그인 전 공개 API (ADR-009), Update Set 이관 */
@TestPropertySource(properties = "vulnops.site.base-domain=vulnops.test")
class BrandingTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ONE = "brandone";
  private static final String TWO = "brandtwo";
  private static final String PASSWORD = "branding-password-1";
  private static int nextIp = 1;

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;
  @Autowired PlatformTenantRepository tenants;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired JdbcClient jdbc;

  private String one;
  private String two;
  private String ip;

  @BeforeEach
  void setUp() {
    for (String t : List.of(ONE, TWO)) {
      if (tenants.find(TenantKey.of(t)).isEmpty()) {
        provisioner.provision(TenantKey.of(t), "Branding " + t, PASSWORD);
      }
    }
    ip = "10.8.0." + nextIp++;
    one = login(ONE);
    two = login(TWO);
    // 활성은 테넌트에 하나이므로 시험마다 비우고 시작한다
    for (String t : List.of(ONE, TWO)) {
      String token = t.equals(ONE) ? one : two;
      for (String id : ids(t, token, "sys_branding", "")) {
        assertThat(call(t, HttpMethod.DELETE, "/api/v1/table/sys_branding/" + id, token, null))
            .hasStatus(HttpStatus.NO_CONTENT);
      }
    }
  }

  @AfterEach
  void clearCurrentSet() {
    tenantJdbc.inTenant(
        TenantKey.of(ONE),
        j -> j.sql("DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%'").update());
  }

  // ---------------------------------------------------------------- 공개 API

  @Test
  void eachCustomerAddressGetsItsOwnBranding() {
    create(ONE, one, branding("Acme", "#1f4e8c", "split_left"));
    create(TWO, two, branding("Globex", "#7a1f3d", "center"));

    MvcTestResult r = open(ONE, null);
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat(r.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    Map<String, Object> result = JsonPath.read(body(r), "$.result");
    assertThat(result)
        .containsOnlyKeys(
            "title",
            "message",
            "footer",
            "accent_color",
            "background",
            "background_color",
            "layout")
        .containsEntry("title", "Acme")
        .containsEntry("message", "Welcome\nsecond line")
        .containsEntry("accent_color", "#1f4e8c")
        .containsEntry("layout", "split_left");
    assertThat((String) JsonPath.read(body(open(TWO, null)), "$.result.title")).isEqualTo("Globex");
  }

  @Test
  void everyoneWithoutBrandingGetsTheSameDefault() {
    String fallback = body(open("nosuchtenant", null));
    assertThat((String) JsonPath.read(fallback, "$.result.background")).isEqualTo("plain");
    assertThat((String) JsonPath.read(fallback, "$.result.layout")).isEqualTo("center");
    assertThat((Object) JsonPath.read(fallback, "$.result.title")).isNull();

    assertThat(body(open(ONE, null))).isEqualTo(fallback);
    Map<String, Object> off = branding("Off", "#1f4e8c", "center");
    off.put("active", false);
    create(ONE, one, off);
    assertThat(body(open(ONE, null))).isEqualTo(fallback);

    create(TWO, two, branding("Globex", "#7a1f3d", "center"));
    assertThat(body(open(TWO, null))).isNotEqualTo(fallback);
    status(TWO, "suspended");
    try {
      assertThat(body(open(TWO, null))).isEqualTo(fallback);
    } finally {
      status(TWO, "active");
    }
    // 환경 도메인 자체 같은 고객 주소가 아닌 Host는 주소 검사가 먼저 막는다 (P-04 §11.3)
    assertThat(
            mvc.get()
                .uri("/api/v1/public/branding")
                .with(q -> {
                  q.setServerName("vulnops.test");
                  q.setRemoteAddr(ip);
                  return q;
                })
                .exchange())
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void textFollowsTheRequestedLanguageAndChangesShowAtOnce() {
    String id = create(ONE, one, branding("Acme", "#1f4e8c", "center"));
    assertThat((String) JsonPath.read(body(open(ONE, "ko")), "$.result.title")).isEqualTo("Acme");

    create(
        ONE,
        one,
        Map.of(
            "name", "sys_branding",
            "element", "title",
            "value", "Acme",
            "language", "ko",
            "label", "애크미"));
    create(
        ONE,
        one,
        Map.of(
            "tablename", "sys_branding",
            "fieldname", "message",
            "documentkey", id,
            "language", "ko",
            "value", "환영합니다"),
        "sys_translated_text");
    String ko = body(open(ONE, "ko"));
    assertThat((String) JsonPath.read(ko, "$.result.title")).isEqualTo("애크미");
    assertThat((String) JsonPath.read(ko, "$.result.message")).isEqualTo("환영합니다");
    // 활성 언어가 아니거나 형식이 틀리면 기본 언어 원문
    for (String lang : List.of("fr", "Bad^ORx", "")) {
      assertThat((String) JsonPath.read(body(open(ONE, lang)), "$.result.title"))
          .as(lang)
          .isEqualTo("Acme");
    }

    patch(ONE, one, id, Map.of("accent_color", "#7a1f3d"));
    assertThat((String) JsonPath.read(body(open(ONE, "ko")), "$.result.accent_color"))
        .isEqualTo("#7a1f3d");
    patch(ONE, one, id, Map.of("active", false));
    assertThat((Object) JsonPath.read(body(open(ONE, "ko")), "$.result.title")).isNull();
  }

  @Test
  void onlyReadingIsPossibleAndRequestsAreLimited() {
    for (HttpMethod m :
        List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)) {
      assertThat(call(ONE, m, "/api/v1/public/branding", null, Map.of()))
          .as(m.name())
          .hasStatus(HttpStatus.METHOD_NOT_ALLOWED);
    }
    assertThat(call(ONE, HttpMethod.GET, "/api/v1/table/sys_branding", null, null))
        .hasStatus(HttpStatus.UNAUTHORIZED);

    // 공개 페이지와 한도를 함께 쓴다
    for (int i = 0; i < PublicRateLimit.PER_MINUTE - 1; i++) {
      assertThat(open(ONE, null)).hasStatusOk();
    }
    assertThat(
            mvc.get()
                .uri("/api/v1/public/page/pg-missing")
                .with(q -> {
                  q.setServerName(ONE + ".vulnops.test");
                  q.setRemoteAddr(ip);
                  return q;
                })
                .exchange())
        .hasStatus(HttpStatus.NOT_FOUND);
    MvcTestResult r = open(ONE, null);
    assertThat(r).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(Integer.parseInt(r.getResponse().getHeader("Retry-After"))).isBetween(1, 60);
  }

  // ---------------------------------------------------------------- 저장 규칙

  @Test
  void colorsAndBackgroundAreChecked() {
    invalid(with("accent_color", "blue"), "accent_color");
    invalid(with("accent_color", "#12345"), "accent_color");
    // 노란색은 흰 글자와 대비가 부족하다
    MvcTestResult low = post(with("accent_color", "#ffff00"));
    assertThat(low).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(low)).contains("1.0:1");
    invalid(with("background", "gradient"), "background_color");
    Map<String, Object> bad = with("background", "color");
    bad.put("background_color", "red");
    invalid(bad, "background_color");
    invalid(with("layout", "free"), "layout");

    Map<String, Object> ok = with("accent_color", "#1F4E8C");
    ok.put("background", "gradient");
    ok.put("background_color", "#F5F7FA");
    MvcTestResult r = post(ok);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    assertThat((String) JsonPath.read(body(r), "$.result.accent_color")).isEqualTo("#1f4e8c");
    assertThat((String) JsonPath.read(body(r), "$.result.background_color")).isEqualTo("#f5f7fa");
  }

  @Test
  void textIsKeptAsPlainTextWithoutControlCharacters() {
    Map<String, Object> b = branding("A\u0007cme\nCo", "#1f4e8c", "center");
    b.put("message", "<script>alert(1)</script>\r\nline\u0000two");
    b.put("footer", "<a href=\"javascript:x\">c</a>\t");
    create(ONE, one, b);
    String result = body(open(ONE, null));
    assertThat((String) JsonPath.read(result, "$.result.title")).isEqualTo("AcmeCo");
    assertThat((String) JsonPath.read(result, "$.result.message"))
        .isEqualTo("<script>alert(1)</script>\nlinetwo");
    assertThat((String) JsonPath.read(result, "$.result.footer"))
        .isEqualTo("<a href=\"javascript:x\">c</a>");
  }

  @Test
  void turningOneOnTurnsTheOthersOffInTheSameUpdateSet() {
    String first = create(ONE, one, branding("First", "#1f4e8c", "center"));
    String set = newCurrentSet();
    String second = create(ONE, one, branding("Second", "#7a1f3d", "center"));

    assertThat(active(first)).isFalse();
    assertThat(active(second)).isTrue();
    assertThat((String) JsonPath.read(body(open(ONE, null)), "$.result.title")).isEqualTo("Second");
    assertThat(captured(set)).containsOnly(second, first);

    patch(ONE, one, first, Map.of("active", true));
    assertThat(active(first)).isTrue();
    assertThat(active(second)).isFalse();
  }

  @Test
  void onlyAdminsCanReadOrWrite() {
    String id = create(ONE, one, branding("Acme", "#1f4e8c", "center"));
    String itil = user("itil");
    MvcTestResult read = call(ONE, HttpMethod.GET, "/api/v1/table/sys_branding/" + id, itil, null);
    assertThat(read.getResponse().getStatus()).as(body(read)).isIn(403, 404);
    MvcTestResult list = call(ONE, HttpMethod.GET, "/api/v1/table/sys_branding", itil, null);
    if (list.getResponse().getStatus() == 200) {
      assertThat((List<?>) JsonPath.read(body(list), "$.result")).isEmpty();
    } else {
      assertThat(list).hasStatus(HttpStatus.FORBIDDEN);
    }
    assertThat(
            call(
                ONE,
                HttpMethod.POST,
                "/api/v1/table/sys_branding",
                itil,
                branding("X", "#1f4e8c", "center")))
        .hasStatus(HttpStatus.FORBIDDEN);
    MvcTestResult write =
        call(ONE, HttpMethod.PATCH, "/api/v1/table/sys_branding/" + id, itil, Map.of("title", "X"));
    assertThat(write.getResponse().getStatus()).as(body(write)).isIn(403, 404);
  }

  @Test
  void brandingAndItsTranslationsMoveWithAnUpdateSet() {
    String set = newCurrentSet();
    String id = create(ONE, one, branding("Moved", "#1f4e8c", "split_right"));
    create(
        ONE,
        one,
        Map.of(
            "name", "sys_branding",
            "element", "title",
            "value", "Moved",
            "language", "ko",
            "label", "옮김"));

    assertThat(call(ONE, HttpMethod.POST, "/api/v1/updateset/" + set + "/complete", one, null))
        .hasStatusOk();
    MvcTestResult export =
        call(ONE, HttpMethod.GET, "/api/v1/updateset/" + set + "/export", one, null);
    assertThat(export).hasStatusOk();
    MvcTestResult imported =
        mvc.post()
            .uri("/api/v1/updateset/import")
            .with(q -> {
              q.setServerName(TWO + ".vulnops.test");
              q.setRemoteAddr(ip);
              return q;
            })
            .header("Authorization", two)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(export))
            .exchange();
    assertThat(imported).as(body(imported)).hasStatus(HttpStatus.CREATED);
    String remote = JsonPath.read(body(imported), "$.result.sysId");
    MvcTestResult preview =
        call(TWO, HttpMethod.POST, "/api/v1/updateset/remote/" + remote + "/preview", two, null);
    assertThat((List<?>) JsonPath.read(body(preview), "$.result.problems"))
        .as(body(preview))
        .isEmpty();
    assertThat(
            call(TWO, HttpMethod.POST, "/api/v1/updateset/remote/" + remote + "/commit", two, null))
        .hasStatusOk();

    String moved = body(open(TWO, "ko"));
    assertThat((String) JsonPath.read(moved, "$.result.title")).isEqualTo("옮김");
    assertThat((String) JsonPath.read(moved, "$.result.layout")).isEqualTo("split_right");
    assertThat(ids(TWO, two, "sys_branding", "")).containsExactly(id);
  }

  // ---------------------------------------------------------------- 도우미

  private static Map<String, Object> branding(String title, String accent, String layout) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", "b_" + UUID.randomUUID().toString().substring(0, 8));
    v.put("active", true);
    v.put("title", title);
    v.put("message", "Welcome\nsecond line");
    v.put("accent_color", accent);
    v.put("layout", layout);
    return v;
  }

  private static Map<String, Object> with(String field, String value) {
    Map<String, Object> v = branding("Check", "#1f4e8c", "center");
    v.put(field, value);
    return v;
  }

  private MvcTestResult post(Map<String, Object> values) {
    return call(ONE, HttpMethod.POST, "/api/v1/table/sys_branding", one, values);
  }

  @SuppressWarnings("unchecked")
  private void invalid(Map<String, Object> values, String field) {
    MvcTestResult r = post(values);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((List<String>) JsonPath.read(body(r), "$.errors[*].field")).contains(field);
  }

  private boolean active(String id) {
    MvcTestResult r = call(ONE, HttpMethod.GET, "/api/v1/table/sys_branding/" + id, one, null);
    assertThat(r).hasStatusOk();
    Object v = JsonPath.read(body(r), "$.result.active");
    return Boolean.TRUE.equals(v) || "true".equals(v);
  }

  private String newCurrentSet() {
    String id = create(ONE, one, Map.of("name", "Branding " + UUID.randomUUID()), "sys_update_set");
    assertThat(call(ONE, HttpMethod.PUT, "/api/v1/updateset/current", one, Map.of("sysId", id)))
        .hasStatusOk();
    return id;
  }

  /** Update Set에 캡처된 브랜딩 레코드 */
  private List<String> captured(String set) {
    return tenantJdbc.inTenant(
        TenantKey.of(ONE),
        j ->
            j.sql(
                    "SELECT DISTINCT target_sys_id::text FROM sys_update_entry WHERE update_set = ? AND"
                        + " table_name = 'sys_branding'")
                .param(UUID.fromString(set))
                .query(String.class)
                .list());
  }

  private String user(String role) {
    String name = "bru_" + UUID.randomUUID().toString().substring(0, 8);
    String id =
        create(
            ONE,
            one,
            Map.of("user_name", name, "name", name, "password_hash", PASSWORD),
            "sys_user");
    create(
        ONE,
        one,
        Map.of("user", id, "role", ids(ONE, one, "sys_user_role", "name=" + role).getFirst()),
        "sys_user_has_role");
    return login(ONE, name);
  }

  private void status(String tenant, String status) {
    jdbc.sql("UPDATE platform.platform_tenant SET status = ? WHERE tenant_key = ?")
        .param(status)
        .param(tenant)
        .update();
  }

  private String login(String tenant) {
    return login(tenant, "admin");
  }

  private String login(String tenant, String user) {
    MvcTestResult r =
        call(
            tenant,
            HttpMethod.POST,
            "/api/v1/auth/login",
            null,
            Map.of("tenant", tenant, "user_name", user, "password", PASSWORD));
    assertThat(r).as(body(r)).hasStatusOk();
    return "Bearer " + JsonPath.read(body(r), "$.result.access_token");
  }

  private List<String> ids(String tenant, String token, String table, String query) {
    MvcTestResult r =
        mvc.get()
            .uri("/api/v1/table/{t}?query={q}", table, query)
            .with(q -> {
              q.setServerName(tenant + ".vulnops.test");
              q.setRemoteAddr(ip);
              return q;
            })
            .header("Authorization", token)
            .exchange();
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result[*].sys_id");
  }

  /** sys_translated에 쓰는 짧은 형태 */
  private String create(String tenant, String token, Map<String, Object> values) {
    return create(
        tenant,
        token,
        values,
        values.containsKey("element") && values.containsKey("label")
            ? "sys_translated"
            : "sys_branding");
  }

  private String create(String tenant, String token, Map<String, ?> values, String table) {
    MvcTestResult r = call(tenant, HttpMethod.POST, "/api/v1/table/" + table, token, values);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String tenant, String token, String id, Map<String, Object> values) {
    MvcTestResult r =
        call(tenant, HttpMethod.PATCH, "/api/v1/table/sys_branding/" + id, token, values);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private MvcTestResult open(String tenant, String lang) {
    return mvc.get()
        .uri(lang == null ? "/api/v1/public/branding" : "/api/v1/public/branding?lang=" + lang)
        .with(q -> {
          q.setServerName(tenant + ".vulnops.test");
          q.setRemoteAddr(ip);
          return q;
        })
        .exchange();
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
