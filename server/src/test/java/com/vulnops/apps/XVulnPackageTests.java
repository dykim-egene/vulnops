package com.vulnops.apps;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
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
 * A-01 §8 인수 조건: 앱 패키지 {@code apps/x_vuln/x_vuln-1.2.0.json}을 새 테넌트에 Update Set Import → Preview →
 * Commit으로만 설치하고(서버 코드·재기동 없음), 메뉴·리스트·폼·Table API와 업무 규칙(BR·ACL)을 확인한다.
 */
class XVulnPackageTests extends AbstractIntegrationTest {

  private static final Path PACKAGE = Path.of("../apps/x_vuln/x_vuln-1.2.0.json");
  private static final String TENANT = "xvuln_app";
  private static final String ADMIN_PW = "xvuln-admin-pw-1";
  private static final String USER_PW = "xvuln-user-pw-1";
  private static final String F = "x_vuln_finding";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static boolean installed;

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;

  private String admin;

  @BeforeEach
  void install() throws Exception {
    if (!installed) {
      provisioner.provision(TenantKey.of(TENANT), "x_vuln app", ADMIN_PW);
      String token = TestLogin.bearer(mvc, TENANT, "admin", ADMIN_PW);
      MvcTestResult imported =
          mvc.post()
              .uri("/api/v1/updateset/import")
              .header("Authorization", token)
              .contentType(MediaType.APPLICATION_JSON)
              .content(Files.readString(PACKAGE))
              .exchange();
      assertThat(imported).as(body(imported)).hasStatus(HttpStatus.CREATED);
      String remote = JsonPath.read(body(imported), "$.result.sysId");
      MvcTestResult preview =
          call(token, "POST", "/api/v1/updateset/remote/" + remote + "/preview", null);
      assertThat((List<?>) JsonPath.read(body(preview), "$.result.problems"))
          .as(body(preview))
          .isEmpty();
      MvcTestResult commit =
          call(token, "POST", "/api/v1/updateset/remote/" + remote + "/commit", null);
      assertThat(commit).as(body(commit)).hasStatusOk();
      installed = true;
    }
    admin = TestLogin.bearer(mvc, TENANT, "admin", ADMIN_PW);
  }

  // ---------------------------------------------------------------- 설치 결과 (메뉴·리스트·폼)

  @Test
  void packageProvidesMenusListsAndForms() {
    String viewer = userWithRoles("x_vuln.viewer");
    String nav = body(get("/api/v1/ui/navigator", viewer));
    List<String> titles = JsonPath.read(nav, "$.result.applications[*].title");
    assertThat(titles).contains("Vulnerability Management");
    List<String> tables = JsonPath.read(nav, "$.result.applications[*].modules[*].table");
    assertThat(tables).contains(F, "x_vuln_asset", "x_vuln_cve");

    String list = body(get("/api/v1/ui/list/" + F, viewer));
    List<String> columns = JsonPath.read(list, "$.result.columns[*].field");
    assertThat(columns)
        .containsExactly(
            "number",
            "severity",
            "short_description",
            "asset",
            "cve",
            "state",
            "assigned_to",
            "due_date");

    String form = body(get("/api/v1/ui/form/" + F, viewer));
    assertThat((String) JsonPath.read(form, "$.result.resolved_from")).isEqualTo(F + "/default");
    String exec = body(get("/api/v1/ui/form/" + F + "?view=executive", viewer));
    assertThat((String) JsonPath.read(exec, "$.result.resolved_from")).isEqualTo(F + "/executive");
    List<String> states = JsonPath.read(form, "$.result.fields.state.choices[*].label");
    assertThat(states).contains("Open", "Verified", "Accepted", "Reopened");
  }

  @Test
  void autoNumbersInheritFromTask() {
    String asset = asset();
    String id = finding(admin, asset, Map.of("severity", "LOW"));
    assertThat(value(admin, F, id, "number")).startsWith("VUL");
    assertThat(value(admin, "x_vuln_asset", asset, "number")).startsWith("AST");
    // task를 상속하므로 task 조회에도 포함
    assertThat(get("/api/v1/table/task/" + id, admin)).hasStatusOk();
  }

  // ---------------------------------------------------------------- 심각도·기한 (BR + Script Include)

  @Test
  void cvssScoreSetsSeverityAndDueDate() {
    String id = finding(admin, asset(), Map.of("cvss_score", 9.1));
    assertThat(value(admin, F, id, "severity")).isEqualTo("CRITICAL");
    Instant created = Instant.parse(value(admin, F, id, "sys_created_on"));
    Instant due = Instant.parse(value(admin, F, id, "due_date"));
    assertThat(Duration.between(created, due).minus(Duration.ofDays(7)).abs())
        .isLessThan(Duration.ofMinutes(1));

    // 점수가 바뀌면 심각도·기한 재산출 (생성일 기준)
    assertThat(patch(admin, id, Map.of("cvss_score", 5.0))).hasStatusOk();
    assertThat(value(admin, F, id, "severity")).isEqualTo("MEDIUM");
    Instant due2 = Instant.parse(value(admin, F, id, "due_date"));
    assertThat(Duration.between(created, due2).minus(Duration.ofDays(90)).abs())
        .isLessThan(Duration.ofMinutes(1));
  }

  @Test
  void cvssOutOfRangeIsRejected() {
    MvcTestResult r = post(admin, F, base(asset(), Map.of("cvss_score", 10.5)));
    assertAborted(r, "CVSS score must be between 0.0 and 10.0");
  }

  // ---------------------------------------------------------------- 상태 전이

  @Test
  void invalidTransitionIsRejectedWithMessage() {
    String id = finding(admin, asset(), Map.of("severity", "LOW"));
    assertAborted(
        patch(admin, id, Map.of("state", 4)), "State transition is not allowed: Open → Verified");
    assertThat(value(admin, F, id, "state")).isEqualTo("1");
  }

  @Test
  void fullLifecycleClosesFinding() {
    String id = finding(admin, asset(), Map.of("severity", "HIGH"));
    for (int s : new int[] {2, 3, 7, 2, 3, 4, 5}) {
      assertThat(patch(admin, id, Map.of("state", s))).as("→ " + s).hasStatusOk();
    }
    assertThat(value(admin, F, id, "active")).isEqualTo("false");
    assertThat(value(admin, F, id, "closed_at")).isNotNull();
  }

  @Test
  void onlyVulnAdminCanAcceptAndReasonIsRequired() {
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    String id = finding(admin, asset(), Map.of("severity", "LOW", "assigned_to", analystId));

    assertAborted(
        patch(analyst, id, Map.of("state", 6, "accept_reason", "risk ok")),
        "Only the x_vuln.admin role can accept a risk");

    String vulnAdmin = userWithRoles("x_vuln.admin");
    assertAborted(
        patch(vulnAdmin, id, Map.of("state", 6)),
        "A risk acceptance reason is required for the Accepted state");
    assertThat(patch(vulnAdmin, id, Map.of("state", 6, "accept_reason", "보상 통제 적용"))).hasStatusOk();
    assertThat(value(admin, F, id, "active")).isEqualTo("false");
  }

  // ---------------------------------------------------------------- 역할·ACL

  @Test
  void analystChangesStateOnlyOnOwnAssignments() {
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    String mine = finding(analyst, asset(), Map.of("severity", "LOW", "assigned_to", analystId));
    String other = finding(analyst, asset(), Map.of("severity", "LOW"));

    assertThat(patch(analyst, mine, Map.of("state", 2))).hasStatusOk();
    assertThat(patch(analyst, other, Map.of("state", 2))).hasStatus(HttpStatus.FORBIDDEN);
    // 상태 외 필드는 수정 가능
    assertThat(patch(analyst, other, Map.of("short_description", "updated"))).hasStatusOk();
  }

  @Test
  void viewerReadsButCannotWrite() {
    String id = finding(admin, asset(), Map.of("severity", "LOW"));
    String viewer = userWithRoles("x_vuln.viewer");
    assertThat(get("/api/v1/table/" + F + "/" + id, viewer)).hasStatusOk();
    assertThat(post(viewer, F, base(asset(), Map.of("severity", "LOW"))))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(patch(viewer, id, Map.of("short_description", "x"))).hasStatus(HttpStatus.FORBIDDEN);

    String outsider = userWithRoles();
    assertThat(get("/api/v1/table/" + F + "/" + id, outsider)).hasStatus(HttpStatus.NOT_FOUND);
  }

  // ---------------------------------------------------------------- Import 중복 (P-14 연동 준비)

  @Test
  void importDuplicateOfOpenFindingIsRejected() {
    String asset = asset();
    String cve = create(admin, "x_vuln_cve", Map.of("cve_id", "CVE-2026-" + suffix()));
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("cve", cve);
    extra.put("source", "IMPORT");
    extra.put("cvss_score", 5.0);
    String first = finding(admin, asset, extra);

    extra.put("cvss_score", 9.8);
    String number = value(admin, F, first, "number");
    assertAborted(
        post(admin, F, base(asset, extra)),
        "Not created because open finding "
            + number
            + " already exists for the same asset and CVE");
    assertThat(count("asset=" + asset)).isEqualTo(1);

    // 수동 등록은 중복 검사 대상이 아니다
    extra.put("source", "MANUAL");
    finding(admin, asset, extra);
    assertThat(count("asset=" + asset)).isEqualTo(2);
  }

  // ---------------------------------------------------------------- 메뉴 필터의 동적 값

  @Test
  void myAssignmentsFilterResolvesCurrentUser() {
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    finding(admin, asset(), Map.of("severity", "LOW", "assigned_to", analystId));
    MvcTestResult r =
        get(
            "/api/v1/table/" + F + "?query=assigned_to=javascript:gs.getUserID()^active=true",
            analyst);
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat((List<?>) JsonPath.read(body(r), "$.result")).hasSize(1);
  }

  @Test
  void overdueFilterComparesWithNow() {
    String asset = asset();
    String late =
        finding(admin, asset, Map.of("severity", "LOW", "due_date", "2020-01-01T00:00:00Z"));
    finding(admin, asset, Map.of("severity", "LOW"));
    MvcTestResult r =
        get(
            "/api/v1/table/"
                + F
                + "?query=due_date<javascript:gs.nowDateTime()^active=true^asset="
                + asset,
            admin);
    assertThat(r).as(body(r)).hasStatusOk();
    List<String> ids = JsonPath.read(body(r), "$.result[*].sys_id");
    assertThat(ids).containsExactly(late);
  }

  @Test
  void otherJavascriptInQueryIsRejected() {
    MvcTestResult r =
        get("/api/v1/table/" + F + "?query=short_description=javascript:gs.getUserName()", admin);
    assertThat(r).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("INVALID_QUERY");
  }

  // ---------------------------------------------------------------- Scripted REST 전이 API (1.1.0,
  // A-01 §7)

  @Test
  void transitionApiAppliesSameRulesAsTableApi() {
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    String id = finding(admin, asset(), Map.of("severity", "LOW", "assigned_to", analystId));
    String url = "/api/v1/x/x_vuln/findings/" + id + "/transition";

    MvcTestResult ok = call(analyst, "POST", url, Map.of("state", 2));
    assertThat(ok).as(body(ok)).hasStatusOk();
    assertThat((Integer) JsonPath.read(body(ok), "$.result.state")).isEqualTo(2);
    assertThat((String) JsonPath.read(body(ok), "$.result.number")).startsWith("VUL");

    // 전이 규칙 위반: BR abort가 그대로 409
    assertAborted(
        call(analyst, "POST", url, Map.of("state", 5)),
        "State transition is not allowed: In Progress → Closed");
    // accepted는 x_vuln.admin만
    assertAborted(
        call(analyst, "POST", url, Map.of("state", 6, "accept_reason", "x")),
        "Only the x_vuln.admin role can accept a risk");
    // 본문 검사
    MvcTestResult missing = call(analyst, "POST", url, Map.of());
    assertThat(missing).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(missing), "$.code")).isEqualTo("SCRIPTED_REST_ERROR");
    assertThat(
            call(
                analyst,
                "POST",
                "/api/v1/x/x_vuln/findings/" + UUID.randomUUID() + "/transition",
                Map.of("state", 2)))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void transitionApiRequiresAnalystRoleAndOwnAssignment() {
    String id = finding(admin, asset(), Map.of("severity", "LOW"));
    String url = "/api/v1/x/x_vuln/findings/" + id + "/transition";
    // operation roles = x_vuln.analyst
    assertThat(call(userWithRoles("x_vuln.viewer"), "POST", url, Map.of("state", 2)))
        .hasStatus(HttpStatus.FORBIDDEN);
    // 본인 할당이 아니면 state field ACL로 거부
    assertThat(call(userWithRoles("x_vuln.analyst"), "POST", url, Map.of("state", 2)))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(value(admin, F, id, "state")).isEqualTo("1");
  }

  // ---------------------------------------------------------------- 다국어 (P-19)

  @Test
  void koreanUserSeesTheAppInKorean() {
    String id = finding(admin, asset(), Map.of("severity", "LOW"));
    String ko = userWithRoles("x_vuln.admin");
    assertThat(call(ko, "PATCH", "/api/v1/auth/me", Map.of("language", "ko"))).hasStatusOk();

    String nav = body(get("/api/v1/ui/navigator", ko));
    assertThat((List<String>) JsonPath.read(nav, "$.result.applications[*].title"))
        .contains("취약점 관리");
    assertThat((List<String>) JsonPath.read(nav, "$.result.applications[*].modules[*].title"))
        .contains("내 할당", "기한 초과", "자산");

    String form = body(get("/api/v1/ui/form/" + F, ko));
    assertThat((String) JsonPath.read(form, "$.result.label")).isEqualTo("취약점");
    // 앱 필드, task에서 상속한 필드, 표준 컬럼
    assertThat((String) JsonPath.read(form, "$.result.fields.severity.label")).isEqualTo("심각도");
    assertThat((String) JsonPath.read(form, "$.result.fields.number.label")).isEqualTo("번호");
    assertThat((String) JsonPath.read(form, "$.result.fields.sys_created_on.label"))
        .isEqualTo("생성 일시");
    assertThat((List<String>) JsonPath.read(form, "$.result.fields.state.choices[*].label"))
        .containsExactly("열림", "진행 중", "해결됨", "검증됨", "종료", "위험 수용", "재개됨");
    assertThat((List<String>) JsonPath.read(form, "$.result.layout.sections[*].title"))
        .contains("상세");

    assertAborted(patch(ko, id, Map.of("state", 4)), "허용되지 않는 상태 전이입니다: 열림 → 검증됨");
  }

  // ---------------------------------------------------------------- helpers

  private void assertAborted(MvcTestResult r, String message) {
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("RECORD_ABORTED");
    assertThat((String) JsonPath.read(body(r), "$.detail")).isEqualTo(message);
  }

  private String asset() {
    return create(admin, "x_vuln_asset", Map.of("name", "srv-" + suffix(), "asset_type", "host"));
  }

  private Map<String, Object> base(String asset, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("short_description", "finding " + suffix());
    v.put("asset", asset);
    v.putAll(extra);
    return v;
  }

  private String finding(String token, String asset, Map<String, Object> extra) {
    return create(token, F, base(asset, extra));
  }

  private int count(String query) {
    return ((List<?>)
            JsonPath.read(body(get("/api/v1/table/" + F + "?query=" + query, admin)), "$.result"))
        .size();
  }

  private String newUser(String... roles) {
    String name = "u_" + suffix();
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", USER_PW));
    for (String role : roles) {
      create(
          admin, "sys_user_has_role", Map.of("user", id, "role", sysIdOf("sys_user_role", role)));
    }
    return id;
  }

  private String login(String userId) {
    String name = value(admin, "sys_user", userId, "user_name");
    return TestLogin.bearer(mvc, TENANT, name, USER_PW);
  }

  private String userWithRoles(String... roles) {
    return login(newUser(roles));
  }

  private String sysIdOf(String table, String name) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=name=" + name, admin)), "$.result[0].sys_id");
  }

  private String value(String token, String table, String id, String field) {
    MvcTestResult r = get("/api/v1/table/" + table + "/" + id, token);
    assertThat(r).as(body(r)).hasStatusOk();
    Object v = JsonPath.read(body(r), "$.result." + field);
    return v == null ? null : String.valueOf(v);
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = post(token, table, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult post(String token, String table, Map<String, Object> values) {
    return call(token, "POST", "/api/v1/table/" + table, values);
  }

  private MvcTestResult patch(String token, String id, Map<String, Object> values) {
    return call(token, "PATCH", "/api/v1/table/" + F + "/" + id, values);
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult call(String token, String method, String uri, Object payload) {
    var req =
        switch (method) {
          case "POST" -> mvc.post().uri(uri);
          case "PATCH" -> mvc.patch().uri(uri);
          default -> throw new IllegalArgumentException(method);
        };
    req = req.header("Authorization", token);
    if (payload != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(payload));
    }
    return req.exchange();
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
