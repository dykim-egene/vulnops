package com.vulnops.platform.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-20 2단계: 저장 검사, 페이지 ACL 자동 생성·삭제와 판정, 공개 전환 권한, 로그인용 API, 이관, 테넌트 격리 */
class UiPageTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "page-test-password-1";
  private static final String OTHER = "pagetgt";
  private static boolean provisioned;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;

  private String admin;
  private String secAdmin;
  private String other;

  @BeforeEach
  void setUp() {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(OTHER), "Page target", PASSWORD);
      provisioned = true;
    }
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    secAdmin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    assertThat(
            call(
                secAdmin,
                "POST",
                "/api/v1/auth/elevate",
                Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    other = TestLogin.bearer(mvc, OTHER, "admin", PASSWORD);
  }

  /** 현재 Update Set·스코프 선택을 지운다 (테스트 정리용 직접 SQL) */
  @AfterEach
  void clearCurrentSet() {
    for (String t : List.of(DEMO, OTHER)) {
      tenantJdbc.inTenant(
          TenantKey.of(t),
          j ->
              j.sql(
                      "DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%' OR name = 'vulnops.current_scope'")
                  .update());
    }
  }

  // ---------------------------------------------------------------- 권한

  @Test
  void newPageIsAdminOnlyUntilItsAclIsOpened() {
    String id = pageId();
    create(admin, "sys_ui_page", page(id));
    String itil = user("itil");
    String nobody = user(null);

    MvcTestResult read = open(admin, id);
    assertThat(read).hasStatusOk();
    assertThat((String) JsonPath.read(body(read), "$.result.html")).isEqualTo("<p>hi</p>");
    assertThat((Boolean) JsonPath.read(body(read), "$.result.show_shell")).isTrue();
    denied(itil, id);

    String acl = aclOf(id);
    assertThat(roles(acl)).containsExactly("admin");
    create(secAdmin, "sys_security_acl_role", Map.of("acl", acl, "role", roleId("itil")));
    assertThat(open(itil, id)).hasStatusOk();
    denied(nobody, id);
    // 페이지를 볼 수 있어도 테이블은 읽지 못한다
    assertThat(rows(itil, "sys_ui_page", "page_id=" + id)).isEmpty();

    for (String link : ids(admin, "sys_security_acl_role", "acl=" + acl)) {
      assertThat(call(secAdmin, "DELETE", "/api/v1/table/sys_security_acl_role/" + link, null))
          .hasStatus(HttpStatus.NO_CONTENT);
    }
    assertThat(open(nobody, id)).hasStatusOk();

    // script는 Role과 함께 본다
    patch(secAdmin, "sys_security_acl", acl, Map.of("script", "answer = gs.hasRole('itil');"));
    assertThat(open(itil, id)).hasStatusOk();
    denied(nobody, id);
  }

  @Test
  void missingInactiveAndMalformedPagesLookLikeDeniedOnes() {
    String id = pageId();
    String page = create(admin, "sys_ui_page", page(id));
    String nobody = user(null);
    String expected = body(open(nobody, id)).replace(id, "");
    for (String missing : List.of(pageId(), "A", "a^ORactive=true")) {
      MvcTestResult r =
          mvc.get().uri("/api/v1/ui/page/{id}", missing).header("Authorization", nobody).exchange();
      assertThat(r).hasStatus(HttpStatus.NOT_FOUND);
      assertThat((String) JsonPath.read(body(r), "$.code"))
          .isEqualTo(JsonPath.read(expected, "$.code"))
          .isEqualTo("PAGE_NOT_FOUND");
    }
    patch(admin, "sys_ui_page", page, Map.of("active", false));
    denied(admin, id);
    assertThat(mvc.get().uri("/api/v1/ui/page/" + id)).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void recreatedPageDoesNotInheritOldPermissions() {
    String id = pageId();
    String page = create(admin, "sys_ui_page", page(id));
    String acl = aclOf(id);
    create(secAdmin, "sys_security_acl_role", Map.of("acl", acl, "role", roleId("itil")));
    String itil = user("itil");
    assertThat(open(itil, id)).hasStatusOk();

    delete(admin, page);
    assertThat(ids(admin, "sys_security_acl", "name=" + id)).isEmpty();
    assertThat(ids(admin, "sys_security_acl_role", "acl=" + acl)).isEmpty();

    create(admin, "sys_ui_page", page(id));
    denied(itil, id);
    assertThat(open(admin, id)).hasStatusOk();
  }

  @Test
  void existingAclIsKept() {
    String id = pageId();
    String acl =
        create(
            secAdmin,
            "sys_security_acl",
            Map.of("name", id, "type", "ui_page", "operation", "read"));
    create(admin, "sys_ui_page", page(id));
    assertThat(ids(admin, "sys_security_acl", "name=" + id)).containsExactly(acl);
    assertThat(open(user(null), id)).hasStatusOk();
  }

  @Test
  void onlyActivatedSecurityAdminMakesPagesPublic() {
    String id = pageId();
    Map<String, Object> open = page(id);
    open.put("access", "public");
    assertThat(call(admin, "POST", "/api/v1/table/sys_ui_page", open))
        .hasStatus(HttpStatus.FORBIDDEN);
    String page = create(admin, "sys_ui_page", page(id));
    MvcTestResult r =
        call(admin, "PATCH", "/api/v1/table/sys_ui_page/" + page, Map.of("access", "public"));
    assertThat(r).hasStatus(HttpStatus.FORBIDDEN);
    assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).isEqualTo("access");

    String nobody = user(null);
    denied(nobody, id);
    patch(secAdmin, "sys_ui_page", page, Map.of("access", "public"));
    // 공개 페이지는 ACL을 보지 않고, 항상 셸 없이 표시한다
    MvcTestResult read = open(nobody, id);
    assertThat(read).hasStatusOk();
    assertThat((Boolean) JsonPath.read(body(read), "$.result.show_shell")).isFalse();

    patch(secAdmin, "sys_ui_page", page, Map.of("access", "authenticated"));
    denied(nobody, id);
  }

  @Test
  void scriptAdminEditsPagesButOthersCannot() {
    String script = user("script_admin");
    String id = pageId();
    String page = create(script, "sys_ui_page", page(id));
    assertThat(roles(aclOf(id))).containsExactly("admin");
    patch(script, "sys_ui_page", page, Map.of("html", "<b>x</b>"));
    assertThat(call(user("itil"), "POST", "/api/v1/table/sys_ui_page", page(pageId())))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  // ---------------------------------------------------------------- 저장 검사

  @Test
  void pageIdAndSizeAreValidated() {
    for (String bad : List.of("A-page", "1page", "p", "a/b", "x_page", "a".repeat(81))) {
      invalid(page(bad), "page_id");
    }
    String id = pageId();
    String page = create(admin, "sys_ui_page", page(id));
    invalid(page(id), "page_id");
    MvcTestResult renamed =
        call(admin, "PATCH", "/api/v1/table/sys_ui_page/" + page, Map.of("page_id", pageId()));
    assertThat(renamed).hasStatus(HttpStatus.BAD_REQUEST);

    Map<String, Object> big = page(pageId());
    big.put("css", "가".repeat(UiPageWriteHook.MAX_KB * 1024 / 3 + 1));
    invalid(big, "css");
  }

  @Test
  void appPagesUseTheScopeAsPrefix() {
    String scope = "x_pg" + suffix();
    String scopeId = create(admin, "sys_scope", Map.of("scope", scope, "name", scope));
    useScope(scopeId);
    invalid(page(pageId()), "page_id");
    String id = scope + "_home";
    create(admin, "sys_ui_page", page(id));
    assertThat(open(admin, id)).hasStatusOk();
    // ACL도 같은 스코프에 만든다
    assertThat(
            text(
                DEMO,
                "SELECT sys_scope::text FROM sys_security_acl WHERE type = 'ui_page' AND name = '"
                    + id
                    + "'"))
        .isEqualTo(scopeId);
  }

  @Test
  void onlyTheScriptFieldIsCheckedAsJavaScript() {
    Map<String, Object> ok = page(pageId());
    ok.put("html", "<div class=\"a\">{{</div>");
    ok.put("css", ".a { color: red }");
    create(admin, "sys_ui_page", ok);

    Map<String, Object> bad = page(pageId());
    bad.put("script", "const a = 1;\nconst = 2;");
    MvcTestResult r = call(admin, "POST", "/api/v1/table/sys_ui_page", bad);
    assertThat(r).hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).isEqualTo("script");
    assertThat((String) JsonPath.read(body(r), "$.errors[0].message")).contains("line 2");
  }

  @Test
  void pageAclsAllowOnlyReadWithoutCondition() {
    Map<String, Object> acl = new HashMap<>(Map.of("name", pageId(), "type", "ui_page"));
    acl.put("operation", "write");
    MvcTestResult r = call(secAdmin, "POST", "/api/v1/table/sys_security_acl", acl);
    assertThat(r).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).isEqualTo("operation");
    acl.put("operation", "read");
    acl.put("condition", "active=true");
    r = call(secAdmin, "POST", "/api/v1/table/sys_security_acl", acl);
    assertThat(r).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).isEqualTo("condition");
  }

  // ---------------------------------------------------------------- 번역

  @Test
  void titleAndMessagesFollowTheUsersLanguage() {
    String id = pageId();
    String key = "page." + suffix();
    Map<String, Object> page = page(id);
    page.put("title", "Title " + id);
    page.put("messages", key + "\n\n  missing.key  ");
    create(admin, "sys_ui_page", page);
    create(admin, "sys_ui_message", Map.of("key", key, "language", "ko", "message", "안녕 {0}"));
    create(
        admin,
        "sys_translated",
        Map.of(
            "name", "sys_ui_page",
            "element", "title",
            "value", "Title " + id,
            "language", "ko",
            "label", "제목입니다"));
    assertThat((String) JsonPath.read(body(open(admin, id)), "$.result.title"))
        .isEqualTo("Title " + id);

    String korean = user("admin", "ko");
    String read = body(open(korean, id));
    assertThat((String) JsonPath.read(read, "$.result.title")).isEqualTo("제목입니다");
    Map<String, String> messages = JsonPath.read(read, "$.result.messages");
    assertThat(messages)
        .containsOnly(Map.entry(key, "안녕 {0}"), Map.entry("missing.key", "missing.key"));
  }

  // ---------------------------------------------------------------- 이관·격리

  @Test
  void pageAndAclMoveTogetherAndKeepTheirPermissions() {
    String id = pageId();
    String set = newCurrentSet();
    String page = create(admin, "sys_ui_page", page(id));
    String acl = aclOf(id);
    assertThat(captured(set))
        .containsExactlyInAnyOrder("sys_ui_page", "sys_security_acl", "sys_security_acl_role");
    String remote = transfer(set);

    assertThat(open(other, id)).hasStatusOk();
    // 설치 중에는 새로 만들지 않고 패키지의 ACL만 쓴다
    assertThat(ids(other, "sys_security_acl", "name=" + id)).containsExactly(acl);

    backout(remote);
    denied(other, id);
    assertThat(ids(other, "sys_security_acl", "name=" + id)).isEmpty();

    // 삭제도 함께 옮겨진다. 대상에서 따로 만든 ACL도 남지 않는다
    install(export(set));
    String otherSec = TestLogin.bearer(mvc, OTHER, "admin", PASSWORD);
    call(otherSec, "POST", "/api/v1/auth/elevate", Map.of("roles", List.of("security_admin")));
    create(
        otherSec, "sys_security_acl", Map.of("name", id, "type", "ui_page", "operation", "read"));
    String removal = newCurrentSet();
    delete(admin, page);
    String removed = transfer(removal);
    denied(other, id);
    assertThat(ids(other, "sys_security_acl", "name=" + id)).isEmpty();

    // 삭제를 되돌리면 원래 ACL만 돌아온다 (대상에서 따로 연 권한은 살아나지 않는다)
    backout(removed);
    assertThat(open(other, id)).hasStatusOk();
    assertThat(ids(other, "sys_security_acl", "name=" + id)).containsExactly(acl);
    denied(user(OTHER, other, null, null), id);
  }

  @Test
  void pageMovedWithoutItsAclIsAdminOnly() {
    String id = pageId();
    create(admin, "sys_ui_page", page(id));
    String set = newCurrentSet();
    patch(
        admin,
        "sys_ui_page",
        ids(admin, "sys_ui_page", "page_id=" + id).getFirst(),
        Map.of("html", "<p>2</p>"));
    assertThat(captured(set)).containsExactly("sys_ui_page");
    transfer(set);
    assertThat(ids(other, "sys_security_acl", "name=" + id)).isEmpty();
    assertThat(open(other, id)).hasStatusOk();
    denied(user(OTHER, other, null, null), id);
  }

  /** 새로 공개되는 페이지만 알린다 (P-20 §4.2) */
  @Test
  void previewWarnsWhenAPageBecomesPublic() {
    String id = pageId();
    String set = newCurrentSet();
    Map<String, Object> page = page(id);
    page.put("access", "public");
    String sysId = create(secAdmin, "sys_ui_page", page);
    String remote = importInto(set);
    List<Map<String, Object>> problems = preview(remote);
    assertThat(problems).hasSize(1);
    assertThat(problems.getFirst().toString()).contains("PAGE_BECOMES_PUBLIC", "warning", id);
    // 고르기 전에는 반영할 수 없다
    assertThat(call(other, "POST", "/api/v1/updateset/remote/" + remote + "/commit", null))
        .hasStatus(HttpStatus.CONFLICT);
    denied(other, id);
    accept(remote, problems);
    assertThat(open(user(OTHER, other, null, null), id)).hasStatusOk();

    // 이미 공개인 페이지의 내용 변경은 알리지 않는다
    set = newCurrentSet();
    patch(admin, "sys_ui_page", sysId, Map.of("html", "<p>v2</p>"));
    remote = importInto(set);
    problems = preview(remote);
    assertThat(problems.toString()).doesNotContain("PAGE_BECOMES_PUBLIC");
    accept(remote, problems);

    // 대상에서 껐던 공개 페이지를 다시 켜는 것은 알린다
    patch(other, "sys_ui_page", sysId, Map.of("active", false));
    set = newCurrentSet();
    patch(admin, "sys_ui_page", sysId, Map.of("html", "<p>v3</p>"));
    assertThat(preview(importInto(set)).toString()).contains("PAGE_BECOMES_PUBLIC");
  }

  /** 환경 도메인이 없으면 테넌트를 알 수 없다 */
  @Test
  void publicApiIsClosedWithoutABaseDomain() {
    String id = pageId();
    Map<String, Object> page = page(id);
    page.put("access", "public");
    create(secAdmin, "sys_ui_page", page);
    assertThat(mvc.get().uri("/api/v1/public/page/" + id).exchange())
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void pagesStayInTheirTenant() {
    String id = pageId();
    create(admin, "sys_ui_page", page(id));
    denied(other, id);
    create(other, "sys_ui_page", page(id));
    assertThat(open(other, id)).hasStatusOk();
  }

  // ---------------------------------------------------------------- 도우미

  private static Map<String, Object> page(String id) {
    Map<String, Object> v = new HashMap<>();
    v.put("page_id", id);
    v.put("title", "Test page");
    v.put("html", "<p>hi</p>");
    v.put("script", "document.title = 'x';");
    return v;
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private static String pageId() {
    return "pg-" + suffix();
  }

  private MvcTestResult open(String token, String id) {
    return call(token, "GET", "/api/v1/ui/page/" + id, null);
  }

  private void denied(String token, String id) {
    assertThat(open(token, id)).hasStatus(HttpStatus.NOT_FOUND);
  }

  private void invalid(Map<String, Object> page, String field) {
    MvcTestResult r = call(admin, "POST", "/api/v1/table/sys_ui_page", page);
    assertThat(r.getResponse().getStatus()).as(body(r)).isIn(400, 409);
    assertThat((List<String>) JsonPath.read(body(r), "$.errors[*].field")).contains(field);
  }

  private String aclOf(String id) {
    List<String> found = ids(admin, "sys_security_acl", "type=ui_page^operation=read^name=" + id);
    assertThat(found).hasSize(1);
    return found.getFirst();
  }

  private List<String> roles(String acl) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql(
                    "SELECT r.name FROM sys_security_acl_role a JOIN sys_user_role r ON r.sys_id ="
                        + " a.role WHERE a.acl = ?")
                .param(UUID.fromString(acl))
                .query(String.class)
                .list());
  }

  private String roleId(String name) {
    return ids(admin, "sys_user_role", "name=" + name).getFirst();
  }

  private String user(String role) {
    return user(DEMO, admin, role, null);
  }

  private String user(String role, String language) {
    return user(DEMO, admin, role, language);
  }

  private String user(String tenant, String by, String role, String language) {
    String name = "pgu_" + suffix();
    Map<String, Object> v = new HashMap<>();
    v.put("user_name", name);
    v.put("name", name);
    v.put("password_hash", PASSWORD);
    if (language != null) {
      v.put("language", language);
    }
    String id = create(by, "sys_user", v);
    if (role != null) {
      create(
          by,
          "sys_user_has_role",
          Map.of("user", id, "role", ids(by, "sys_user_role", "name=" + role).getFirst()));
    }
    return TestLogin.bearer(mvc, tenant, name, PASSWORD);
  }

  private void useScope(String scopeId) {
    assertThat(call(admin, "PUT", "/api/v1/updateset/scope", Map.of("sysId", scopeId)))
        .hasStatusOk();
  }

  private String newCurrentSet() {
    String id = create(admin, "sys_update_set", Map.of("name", "Pages " + suffix()));
    assertThat(call(admin, "PUT", "/api/v1/updateset/current", Map.of("sysId", id))).hasStatusOk();
    return id;
  }

  private List<String> captured(String set) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql("SELECT table_name FROM sys_update_entry WHERE update_set = ?")
                .param(UUID.fromString(set))
                .query(String.class)
                .list());
  }

  /** 원본에서 완료 → 내보내기 → 대상에서 가져오기·Preview(문제 없음)·Commit */
  private String transfer(String set) {
    assertThat(call(admin, "POST", "/api/v1/updateset/" + set + "/complete", null)).hasStatusOk();
    return install(export(set));
  }

  private String export(String set) {
    MvcTestResult export = call(admin, "GET", "/api/v1/updateset/" + set + "/export", null);
    assertThat(export).hasStatusOk();
    return body(export);
  }

  private String install(String document) {
    MvcTestResult imported =
        mvc.post()
            .uri("/api/v1/updateset/import")
            .header("Authorization", other)
            .contentType(MediaType.APPLICATION_JSON)
            .content(document)
            .exchange();
    assertThat(imported).hasStatus(HttpStatus.CREATED);
    String remote = JsonPath.read(body(imported), "$.result.sysId");
    commit(remote);
    return remote;
  }

  private String importInto(String set) {
    assertThat(call(admin, "POST", "/api/v1/updateset/" + set + "/complete", null)).hasStatusOk();
    MvcTestResult r =
        mvc.post()
            .uri("/api/v1/updateset/import")
            .header("Authorization", other)
            .contentType(MediaType.APPLICATION_JSON)
            .content(export(set))
            .exchange();
    assertThat(r).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sysId");
  }

  private List<Map<String, Object>> preview(String remote) {
    MvcTestResult r = call(other, "POST", "/api/v1/updateset/remote/" + remote + "/preview", null);
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result.problems");
  }

  private void accept(String remote, List<Map<String, Object>> problems) {
    for (Map<String, Object> p : problems) {
      MvcTestResult r =
          call(
              other,
              "PATCH",
              "/api/v1/updateset/remote/" + remote + "/problems/" + p.get("sysId"),
              Map.of("resolution", "accept"));
      assertThat(r).as(body(r)).hasStatusOk();
    }
    MvcTestResult r = call(other, "POST", "/api/v1/updateset/remote/" + remote + "/commit", null);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private void backout(String remote) {
    MvcTestResult r = call(other, "POST", "/api/v1/updateset/remote/" + remote + "/backout", null);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private void commit(String remote) {
    MvcTestResult preview =
        call(other, "POST", "/api/v1/updateset/remote/" + remote + "/preview", null);
    assertThat(preview).hasStatusOk();
    assertThat((List<?>) JsonPath.read(body(preview), "$.result.problems"))
        .as(body(preview))
        .isEmpty();
    MvcTestResult r = call(other, "POST", "/api/v1/updateset/remote/" + remote + "/commit", null);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private String create(String token, String table, Map<String, ?> values) {
    MvcTestResult r = call(token, "POST", "/api/v1/table/" + table, values);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String token, String table, String id, Map<String, ?> values) {
    MvcTestResult r = call(token, "PATCH", "/api/v1/table/" + table + "/" + id, values);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private void delete(String token, String page) {
    assertThat(call(token, "DELETE", "/api/v1/table/sys_ui_page/" + page, null))
        .hasStatus(HttpStatus.NO_CONTENT);
  }

  private List<?> rows(String token, String table, String query) {
    MvcTestResult r =
        mvc.get()
            .uri("/api/v1/table/{t}?query={q}", table, query)
            .header("Authorization", token)
            .exchange();
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result");
  }

  private List<String> ids(String token, String table, String query) {
    return rows(token, table, query).stream()
        .map(x -> (String) ((Map<?, ?>) x).get("sys_id"))
        .toList();
  }

  private String text(String tenant, String sql) {
    return tenantJdbc.inTenant(TenantKey.of(tenant), j -> j.sql(sql).query(String.class).single());
  }

  private MvcTestResult call(String token, String method, String uri, Object body) {
    var req =
        switch (method) {
          case "GET" -> mvc.get().uri(uri);
          case "POST" -> mvc.post().uri(uri);
          case "PUT" -> mvc.put().uri(uri);
          case "PATCH" -> mvc.patch().uri(uri);
          case "DELETE" -> mvc.delete().uri(uri);
          default -> throw new IllegalArgumentException(method);
        };
    req = req.header("Authorization", token);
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
