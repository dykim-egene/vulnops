package com.vulnops.platform.security.role;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.security.auth.AuthController;
import com.vulnops.support.TestLogin;
import jakarta.servlet.http.Cookie;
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

/**
 * P-04 §8.5 M3 인수 조건: 그룹 Role, 상위 그룹 상속, 포함 전개, elevate, impersonate. 관리 데이터는 Table API(admin)로
 * 만든다.
 */
class RoleGroupImpersonationTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "role-user-pw-1";

  @Autowired MockMvcTester mvc;
  private static final tools.jackson.databind.json.JsonMapper JSON =
      tools.jackson.databind.json.JsonMapper.builder().build();

  private String admin;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
  }

  @Test
  void groupRoleAppliesToMembersAndIsRevokedWhenMembershipIsDeleted() {
    String user = newUser();
    String group = create("sys_user_group", Map.of("name", unique("grp")));
    create("sys_group_has_role", Map.of("group", group, "role", roleId("itil")));
    String member = create("sys_user_grmember", Map.of("user", user, "group", group));

    String token = TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD);
    assertThat(roles(token)).contains("itil");

    assertThat(
            mvc.delete()
                .uri("/api/v1/table/sys_user_grmember/" + member)
                .header("Authorization", admin)
                .exchange())
        .hasStatus(HttpStatus.NO_CONTENT);
    // 커밋 후 캐시 무효화 → 다음 요청부터 미적용
    assertThat(roles(token)).doesNotContain("itil");
  }

  @Test
  void parentGroupRolesAreInheritedOnlyWhenInheritsIsTrue() {
    String user = newUser();
    String parent = create("sys_user_group", Map.of("name", unique("parent")));
    String child = create("sys_user_group", Map.of("name", unique("child"), "parent", parent));
    create(
        "sys_group_has_role",
        Map.of("group", parent, "role", roleId("import_admin"), "inherits", true));
    create(
        "sys_group_has_role",
        Map.of("group", parent, "role", roleId("rest_api_explorer"), "inherits", false));
    create("sys_user_grmember", Map.of("user", user, "group", child));

    List<String> roles = roles(TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD));
    assertThat(roles).contains("import_admin").doesNotContain("rest_api_explorer");
  }

  @Test
  void containedRolesExpandAndCyclesTerminate() {
    assertThat(roles(admin)).contains("admin", "itil", "script_admin");

    String r1 = create("sys_user_role", Map.of("name", unique("r1")));
    String r2 = create("sys_user_role", Map.of("name", unique("r2")));
    create("sys_user_role_contains", Map.of("role", r1, "contains", r2));
    create("sys_user_role_contains", Map.of("role", r2, "contains", r1));
    String user = newUser();
    create("sys_user_has_role", Map.of("user", user, "role", r1));

    List<String> roles = roles(TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD));
    assertThat(roles).contains(roleName(r1), roleName(r2));
  }

  @Test
  void elevatedRoleIsInactiveUntilActivatedInTheSession() {
    String user = newUser();
    create("sys_user_has_role", Map.of("user", user, "role", roleId("security_admin")));
    String token = TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD);

    MvcTestResult me = me(token);
    assertThat((List<String>) JsonPath.read(body(me), "$.result.roles"))
        .doesNotContain("security_admin");
    assertThat((Boolean) JsonPath.read(body(me), "$.result.elevated_roles[0].active")).isFalse();

    assertThat(post("/api/v1/auth/elevate", token, Map.of("roles", List.of("itil"))))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(post("/api/v1/auth/elevate", token, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat(roles(token)).contains("security_admin");
    assertThat((Boolean) JsonPath.read(body(me(token)), "$.result.elevated_roles[0].active"))
        .isTrue();

    // 다른 세션에는 영향 없음
    assertThat(roles(TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD)))
        .doesNotContain("security_admin");

    assertThat(mvc.delete().uri("/api/v1/auth/elevate").header("Authorization", token).exchange())
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat(roles(token)).doesNotContain("security_admin");
  }

  @Test
  void adminImpersonatesUserAndReturns() {
    String user = newUser();
    create("sys_user_has_role", Map.of("user", user, "role", roleId("itil")));

    MvcTestResult started = post("/api/v1/auth/impersonate", admin, Map.of("user", user));
    assertThat(started).hasStatusOk();
    String imp = bearer(started);

    MvcTestResult me = me(imp);
    assertThat((String) JsonPath.read(body(me), "$.result.user.user_name"))
        .isEqualTo(userName(user));
    assertThat((String) JsonPath.read(body(me), "$.result.impersonator.user_name"))
        .isEqualTo("admin");
    assertThat((List<String>) JsonPath.read(body(me), "$.result.roles"))
        .contains("itil")
        .doesNotContain("admin");
    // 대상 권한으로 동작: admin 전용 테이블은 목록이 비고(P-05 §3.5) 쓰기는 403
    assertThat(get("/api/v1/table/sys_user_role", imp).getResponse().getHeader("X-Total-Count"))
        .isEqualTo("0");
    assertThat(post("/api/v1/table/sys_user_role", imp, Map.of("name", unique("r"))))
        .hasStatus(HttpStatus.FORBIDDEN);

    // 가장 중에는 elevate·재가장 불가
    assertThat(post("/api/v1/auth/elevate", imp, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(post("/api/v1/auth/impersonate", imp, Map.of("user", user)))
        .hasStatus(HttpStatus.BAD_REQUEST);

    // 이전 admin 토큰(sub=admin)은 같은 세션이 가장 중이므로 거부
    assertThat(me(admin)).hasStatus(HttpStatus.UNAUTHORIZED);

    MvcTestResult ended = post("/api/v1/auth/impersonate/end", imp, Map.of());
    assertThat(ended).hasStatusOk();
    String back = bearer(ended);
    assertThat(roles(back)).contains("admin");
    assertThat(get("/api/v1/table/sys_user_role", back)).hasStatusOk();
    assertThat(me(imp)).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void impersonationSurvivesRefresh() {
    String user = newUser();
    MvcTestResult login =
        mvc.post()
            .uri("/api/v1/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                "{\"tenant\":\"%s\",\"user_name\":\"admin\",\"password\":\"%s\"}"
                    .formatted(DEMO, ADMIN_PASSWORD))
            .exchange();
    String token = bearer(login);
    Cookie refresh = login.getResponse().getCookie(AuthController.REFRESH_COOKIE);
    assertThat(post("/api/v1/auth/impersonate", token, Map.of("user", user))).hasStatusOk();

    MvcTestResult refreshed = mvc.post().uri("/api/v1/auth/refresh").cookie(refresh).exchange();
    assertThat(refreshed).hasStatusOk();
    MvcTestResult me = me(bearer(refreshed));
    assertThat((String) JsonPath.read(body(me), "$.result.user.user_name"))
        .isEqualTo(userName(user));
    assertThat((String) JsonPath.read(body(me), "$.result.impersonator.user_name"))
        .isEqualTo("admin");
  }

  @Test
  void nonAdminCannotImpersonateAndInvalidTargetsAreRejected() {
    String user = newUser();
    String other = newUser();
    String token = TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD);
    assertThat(post("/api/v1/auth/impersonate", token, Map.of("user", other)))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(
            post("/api/v1/auth/impersonate", admin, Map.of("user", UUID.randomUUID().toString())))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(post("/api/v1/auth/impersonate/end", admin, Map.of()))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  // ---------------------------------------------------------------- helpers

  private final Map<String, String> userNames = new java.util.HashMap<>();
  private final Map<String, String> roleNames = new java.util.HashMap<>();

  private String newUser() {
    String name = unique("u");
    String id =
        create("sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    userNames.put(id, name);
    return id;
  }

  private String userName(String id) {
    return userNames.get(id);
  }

  private String roleName(String id) {
    return JsonPath.read(body(get("/api/v1/table/sys_user_role/" + id, admin)), "$.result.name");
  }

  private String roleId(String name) {
    return roleNames.computeIfAbsent(
        name,
        n ->
            JsonPath.read(
                body(get("/api/v1/table/sys_user_role?query=name=" + n, admin)),
                "$.result[0].sys_id"));
  }

  private String create(String table, Map<String, Object> values) {
    MvcTestResult r = post("/api/v1/table/" + table, admin, values);
    assertThat(r).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private List<String> roles(String token) {
    MvcTestResult me = me(token);
    assertThat(me).hasStatusOk();
    return JsonPath.read(body(me), "$.result.roles");
  }

  private MvcTestResult me(String token) {
    return get("/api/v1/auth/me", token);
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

  private static String unique(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private static String bearer(MvcTestResult r) {
    return "Bearer " + JsonPath.read(body(r), "$.result.access_token");
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
