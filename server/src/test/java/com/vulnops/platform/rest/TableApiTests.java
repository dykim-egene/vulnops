package com.vulnops.platform.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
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

/** P-03 §10 인수 조건 (2단계: 코어 테이블 대상). */
class TableApiTests extends AbstractIntegrationTest {

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;

  private String admin;
  private String adminId;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    adminId =
        JsonPath.read(
            body(get("/api/v1/table/sys_user?query=user_name=admin", admin)), "$.result[0].sys_id");
  }

  @Test
  void taskCrudWithNumberEtagAndOptimisticLock() {
    MvcTestResult created =
        post(
            "/api/v1/table/task",
            admin,
            Map.of("short_description", "crud test", "priority", 2, "assigned_to", adminId));
    assertThat(created).hasStatus(HttpStatus.CREATED);
    String id = JsonPath.read(body(created), "$.result.sys_id");
    assertThat(created.getResponse().getHeader("Location")).isEqualTo("/api/v1/table/task/" + id);
    assertThat(created.getResponse().getHeader("ETag")).isEqualTo("\"0\"");
    assertThat((String) JsonPath.read(body(created), "$.result.number")).matches("TSK\\d{7}");
    assertThat((Integer) JsonPath.read(body(created), "$.result.state")).isEqualTo(1);
    assertThat((Boolean) JsonPath.read(body(created), "$.result.active")).isTrue();
    assertThat((String) JsonPath.read(body(created), "$.result.sys_class_name")).isEqualTo("task");
    assertThat((String) JsonPath.read(body(created), "$.result.sys_created_by")).isEqualTo("admin");

    MvcTestResult all = get("/api/v1/table/task/" + id + "?display_value=all", admin);
    assertThat(all).hasStatusOk();
    assertThat((String) JsonPath.read(body(all), "$.result.assigned_to.display_value"))
        .isEqualTo("admin");
    assertThat((String) JsonPath.read(body(all), "$.result.assigned_to.link"))
        .isEqualTo("/api/v1/table/sys_user/" + adminId);
    assertThat((String) JsonPath.read(body(all), "$.result.priority.display_value"))
        .isEqualTo("2 - High");
    MvcTestResult display =
        get("/api/v1/table/task/" + id + "?display_value=true&fields=priority,number", admin);
    assertThat(body(display)).doesNotContain("short_description");
    assertThat((String) JsonPath.read(body(display), "$.result.priority")).isEqualTo("2 - High");

    MvcTestResult patched =
        mvc.patch()
            .uri("/api/v1/table/task/" + id)
            .header("Authorization", admin)
            .header("If-Match", "\"0\"")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"short_description\":\"changed\"}")
            .exchange();
    assertThat(patched).hasStatusOk();
    assertThat(patched.getResponse().getHeader("ETag")).isEqualTo("\"1\"");
    assertThat((String) JsonPath.read(body(patched), "$.result.short_description"))
        .isEqualTo("changed");

    MvcTestResult stale =
        mvc.patch()
            .uri("/api/v1/table/task/" + id)
            .header("Authorization", admin)
            .header("If-Match", "\"0\"")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"short_description\":\"again\"}")
            .exchange();
    assertThat(stale).hasStatus(HttpStatus.CONFLICT);
    assertThat(body(stale)).contains("MOD_COUNT_CONFLICT");

    // 변경 없는 PATCH는 저장하지 않는다
    MvcTestResult same =
        patch("/api/v1/table/task/" + id, admin, Map.of("short_description", "changed"));
    assertThat(same.getResponse().getHeader("ETag")).isEqualTo("\"1\"");

    // PUT: 입력에 없는 일반 필드는 null (mandatory는 400)
    MvcTestResult put =
        mvc.put()
            .uri("/api/v1/table/task/" + id)
            .header("Authorization", admin)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"short_description\":\"put\"}")
            .exchange();
    assertThat(put).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(put)).contains("\"field\":\"priority\"");

    assertThat(mvc.delete().uri("/api/v1/table/task/" + id).header("Authorization", admin))
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat(get("/api/v1/table/task/" + id, admin)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void validationErrorsAreCollected() {
    MvcTestResult r =
        post(
            "/api/v1/table/task",
            admin,
            Map.of(
                "nosuch",
                1,
                "priority",
                9,
                "assigned_to",
                UUID.randomUUID().toString(),
                "description",
                "x".repeat(4001),
                "active",
                "maybe"));
    assertThat(r).hasStatus(HttpStatus.BAD_REQUEST);
    String body = body(r);
    assertThat(body)
        .contains(
            "VALIDATION_FAILED",
            "\"field\":\"nosuch\"",
            "\"field\":\"description\"",
            "\"field\":\"active\"");

    MvcTestResult r2 =
        post(
            "/api/v1/table/task",
            admin,
            Map.of("priority", 9, "assigned_to", UUID.randomUUID().toString()));
    assertThat(body(r2))
        .contains(
            "\"field\":\"short_description\"",
            "\"field\":\"priority\"",
            "\"field\":\"assigned_to\"");
  }

  @Test
  void queryPagingDotWalkAndOrdering() {
    String marker = "q" + UUID.randomUUID().toString().substring(0, 8);
    for (int p : List.of(1, 3, 5)) {
      post(
          "/api/v1/table/task",
          admin,
          Map.of("short_description", marker + "-" + p, "priority", p, "assigned_to", adminId));
    }
    MvcTestResult page =
        get(
            "/api/v1/table/task?query=short_descriptionSTARTSWITH"
                + marker
                + "^ORDERBYDESCpriority&limit=2",
            admin);
    assertThat(page).hasStatusOk();
    assertThat(page.getResponse().getHeader("X-Total-Count")).isEqualTo("3");
    assertThat(page.getResponse().getHeader("Link")).contains("offset=2", "rel=\"next\"");
    assertThat((List<Integer>) JsonPath.read(body(page), "$.result[*].priority"))
        .containsExactly(5, 3);

    MvcTestResult second =
        get(
            "/api/v1/table/task?query=short_descriptionSTARTSWITH"
                + marker
                + "^ORDERBYDESCpriority&limit=2&offset=2",
            admin);
    assertThat((List<Integer>) JsonPath.read(body(second), "$.result[*].priority"))
        .containsExactly(1);
    assertThat(second.getResponse().getHeader("Link"))
        .contains("rel=\"prev\"")
        .doesNotContain("next");

    MvcTestResult walk =
        get(
            "/api/v1/table/task?query=short_descriptionSTARTSWITH"
                + marker
                + "^assigned_to.user_name=admin^priorityIN1,5",
            admin);
    assertThat(walk.getResponse().getHeader("X-Total-Count")).isEqualTo("2");

    MvcTestResult nq =
        get(
            "/api/v1/table/task?query=short_description="
                + marker
                + "-1^NQshort_description="
                + marker
                + "-5",
            admin);
    assertThat(nq.getResponse().getHeader("X-Total-Count")).isEqualTo("2");
  }

  @Test
  void invalidQueriesAndIdentifiersAreRejected() {
    for (String q :
        List.of(
            "nosuch=1",
            "short_description~x",
            "sys_id;drop table task=1",
            "ORDERBYnumber;drop",
            "short_description.name=x",
            "priority=abc")) {
      MvcTestResult r =
          mvc.get()
              .uri("/api/v1/table/task")
              .param("query", q)
              .header("Authorization", admin)
              .exchange();
      assertThat(r).as(q).hasStatus(HttpStatus.BAD_REQUEST);
      assertThat(body(r)).as(q).contains("INVALID_QUERY");
    }
    MvcTestResult pw =
        mvc.get()
            .uri("/api/v1/table/sys_user")
            .param("query", "password_hashSTARTSWITH$argon")
            .header("Authorization", admin)
            .exchange();
    assertThat(pw).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(get("/api/v1/table/task?fields=number,password_hash", admin))
        .hasStatus(HttpStatus.BAD_REQUEST);
    for (String table : List.of("task;drop", "TASK", "nosuch_table", "sys_user\"")) {
      assertThat(mvc.get().uri("/api/v1/table/{t}", table).header("Authorization", admin))
          .as(table)
          .hasStatus4xxClientError(); // ";"는 HttpFirewall이 400, 나머지는 404
    }
    // SQL 메타문자가 들어간 값은 그대로 바인딩된다
    assertThat(get("/api/v1/table/task?query=short_description=x'%20OR%20'1'='1", admin))
        .hasStatusOk();
  }

  @Test
  void passwordsAreNeverReturnedAndStoredHashed() {
    String name = "tbl_" + UUID.randomUUID().toString().substring(0, 8);
    MvcTestResult created =
        post(
            "/api/v1/table/sys_user",
            admin,
            Map.of("user_name", name, "name", "Table User", "password_hash", "table-user-pw-1"));
    assertThat(created).hasStatus(HttpStatus.CREATED);
    assertThat(body(created)).doesNotContain("password_hash", "table-user-pw-1");
    assertThat(get("/api/v1/table/sys_user?query=user_name=" + name, admin))
        .bodyText()
        .doesNotContain("password_hash");
    // 해시로 저장됐으므로 로그인 가능 (Role 없음 → 목록은 빈 결과, 쓰기는 403: P-05 §3.4)
    String user = TestLogin.bearer(mvc, DEMO, name, "table-user-pw-1");
    MvcTestResult list = get("/api/v1/table/task", user);
    assertThat(list).hasStatusOk();
    assertThat(list.getResponse().getHeader("X-Total-Count")).isEqualTo("0");
    assertThat(post("/api/v1/table/task", user, Map.of("short_description", "x")))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void metadataDefaultsAndGuardedTables() {
    String prop = "vulnops.test." + UUID.randomUUID().toString().substring(0, 8);
    MvcTestResult created =
        post("/api/v1/table/sys_properties", admin, Map.of("name", prop, "value", "1"));
    assertThat(created).hasStatus(HttpStatus.CREATED);
    String globalScope =
        JsonPath.read(
            body(get("/api/v1/table/sys_scope?query=scope=global", admin)), "$.result[0].sys_id");
    assertThat((String) JsonPath.read(body(created), "$.result.sys_scope")).isEqualTo(globalScope);
    assertThat((String) JsonPath.read(body(created), "$.result.sys_update_name"))
        .startsWith("sys_properties_");

    // baseline 테이블에 추가하는 필드는 스코프 접두어 필요 (P-02 결정 로그)
    assertThat(
            body(
                post(
                    "/api/v1/table/sys_dictionary",
                    admin,
                    Map.of("name", "task", "element", "x", "internal_type", "string"))))
        .contains("VALIDATION_FAILED", "\"field\":\"element\"");
    assertThat(post("/api/v1/table/sys_user_session", admin, Map.of()))
        .hasStatus(HttpStatus.FORBIDDEN);

    String baselineProp =
        JsonPath.read(
            body(get("/api/v1/table/sys_properties?query=name=vulnops.sys.date_format", admin)),
            "$.result[0].sys_id");
    MvcTestResult del =
        mvc.delete()
            .uri("/api/v1/table/sys_properties/" + baselineProp)
            .header("Authorization", admin)
            .exchange();
    assertThat(del).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(body(del)).contains("PROTECTED_RECORD");
  }

  @Test
  void tenantsCannotSeeEachOthersRecords() {
    provisioner.provision(TenantKey.of("iso_t"), "Isolation", "iso-admin-password-1");
    String other = TestLogin.bearer(mvc, "iso_t", "admin", "iso-admin-password-1");
    String id =
        JsonPath.read(
            body(post("/api/v1/table/task", admin, Map.of("short_description", "demo only"))),
            "$.result.sys_id");
    assertThat(get("/api/v1/table/task/" + id, other)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(
            get("/api/v1/table/task?query=sys_id=" + id, other)
                .getResponse()
                .getHeader("X-Total-Count"))
        .isEqualTo("0");
    assertThat(mvc.delete().uri("/api/v1/table/task/" + id).header("Authorization", other))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(get("/api/v1/table/task/" + id, admin)).hasStatusOk();
  }

  @Test
  void anonymousIsUnauthorized() {
    assertThat(mvc.get().uri("/api/v1/table/task")).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  // --- helpers ---

  private MvcTestResult get(String uri, String auth) {
    return mvc.get().uri(uri).header("Authorization", auth).exchange();
  }

  private MvcTestResult post(String uri, String auth, Map<String, Object> body) {
    return mvc.post()
        .uri(uri)
        .header("Authorization", auth)
        .contentType(MediaType.APPLICATION_JSON)
        .content(json(body))
        .exchange();
  }

  private MvcTestResult patch(String uri, String auth, Map<String, Object> body) {
    return mvc.patch()
        .uri(uri)
        .header("Authorization", auth)
        .contentType(MediaType.APPLICATION_JSON)
        .content(json(body))
        .exchange();
  }

  private static String json(Map<String, Object> body) {
    return tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(body);
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
