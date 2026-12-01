package com.vulnops.platform.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.util.HashMap;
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

/** P-11 §A.7 인수 조건: 필드 단위 감사, 제외 규칙, sys_audit 보호, 이력 API, 세션 이벤트, 테넌트 격리. */
class AuditTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "audit-user-pw-1";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;

  private final Map<String, String> admins = new HashMap<>();
  private final Map<String, String> userIds = new HashMap<>();
  private String tenant = DEMO;
  private String secAdmin;

  @BeforeEach
  void login() {
    admins.put(DEMO, TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD));
  }

  @Test
  void insertUpdateDeleteAreAuditedPerField() {
    String table = newTable("c_aud_crud");
    String userId = userIds.get(itilUser());
    String id = create(admin(), table, Map.of("title", "first", "assigned_to", userId));

    List<Map<String, Object>> inserted = audit(id);
    assertThat(inserted)
        .extracting(r -> r.get("fieldname"))
        .containsExactlyInAnyOrder("title", "assigned_to");
    assertThat(inserted)
        .allSatisfy(r -> {
          assertThat(r.get("operation")).isEqualTo("insert");
          assertThat(r.get("record_checkpoint")).isEqualTo(0);
          assertThat(r.get("oldvalue")).isNull();
          assertThat(r.get("user")).isEqualTo("admin");
        });

    // 같은 값 PATCH는 저장도 감사도 없음
    assertThat(patch(table + "/" + id, admin(), Map.of("title", "first"))).hasStatusOk();
    assertThat(audit(id)).hasSize(2);

    assertThat(patch(table + "/" + id, admin(), Map.of("title", "second"))).hasStatusOk();
    List<Map<String, Object>> updated = rows(id, "update");
    assertThat(updated).hasSize(1);
    assertThat(updated.getFirst())
        .containsEntry("fieldname", "title")
        .containsEntry("oldvalue", "first")
        .containsEntry("newvalue", "second")
        .containsEntry("record_checkpoint", 1);

    assertThat(delete(table + "/" + id, admin())).hasStatus(HttpStatus.NO_CONTENT);
    List<Map<String, Object>> deleted = rows(id, "delete");
    assertThat(deleted).hasSize(1);
    assertThat(deleted.getFirst()).containsEntry("fieldname", JdbcAuditWriter.DELETED);
    String snapshot = (String) deleted.getFirst().get("oldvalue");
    assertThat((String) JsonPath.read(snapshot, "$.title")).isEqualTo("second");
    assertThat((String) JsonPath.read(snapshot, "$.assigned_to")).isEqualTo(userId);
    assertThat((String) JsonPath.read(snapshot, "$.sys_id")).isEqualTo(id);
  }

  @Test
  void passwordValuesAreMasked() {
    String name = uniqueName("pw");
    String id =
        create(
            admin(),
            "sys_user",
            Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    assertThat(field(audit(id), "password_hash")).containsEntry("newvalue", JdbcAuditWriter.MASK);

    assertThat(patch("sys_user/" + id, admin(), Map.of("password_hash", "audit-user-pw-2")))
        .hasStatusOk();
    Map<String, Object> changed = field(rows(id, "update"), "password_hash");
    assertThat(changed)
        .containsEntry("oldvalue", JdbcAuditWriter.MASK)
        .containsEntry("newvalue", JdbcAuditWriter.MASK);
    assertThat(auditValues(id)).doesNotContain(PASSWORD, "audit-user-pw-2");
  }

  @Test
  void noAuditTablesAndPackageApplyAreNotAudited() {
    String table = newTable("c_aud_off");
    String tableId = sysIdOf("sys_db_object", "name=" + table);
    assertThat(patch("sys_db_object/" + tableId, admin(), Map.of("no_audit", true))).hasStatusOk();
    String id = create(admin(), table, Map.of("title", "quiet"));
    assertThat(audit(id)).isEmpty();

    // 새 테넌트: baseline 패키지 적용으로 생긴 메타데이터 레코드는 감사가 없다
    String key = "auda_" + UUID.randomUUID().toString().substring(0, 6);
    provisioner.provision(TenantKey.of(key), "Audit A", "aud-a-admin-pw-1");
    long packaged =
        tenantJdbc.inTenant(
            TenantKey.of(key),
            j ->
                j.sql(
                        "SELECT count(*) FROM sys_audit WHERE tablename IN"
                            + " ('sys_db_object', 'sys_dictionary', 'sys_security_acl')")
                    .query(Long.class)
                    .single());
    assertThat(packaged).isZero();
  }

  @Test
  void deniedWritesLeaveNoAudit() {
    String table = newTable("c_aud_deny");
    String id = create(admin(), table, Map.of("title", "t"));
    String itil = itilUser();
    int before = audit(id).size();

    assertThat(patch(table + "/" + id, itil, Map.of("title", "x"))).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(post("/api/v1/table/" + table, itil, Map.of("title", "new")))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(audit(id)).hasSize(before);
    assertThat(countWhere("tablename = '" + table + "' AND operation = 'insert'")).isEqualTo(1);
  }

  @Test
  void impersonatedChangesRecordTargetUserAndReason() {
    String table = newTable("c_aud_imp");
    String id = create(admin(), table, Map.of("title", "t"));
    String name = uniqueName("imp");
    String user =
        create(
            admin(),
            "sys_user",
            Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    create(
        admin(),
        "sys_user_has_role",
        Map.of("user", user, "role", sysIdOf("sys_user_role", "name=admin")));

    String adminToken = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    MvcTestResult started = post("/api/v1/auth/impersonate", adminToken, Map.of("user", user));
    assertThat(started).hasStatusOk();
    String imp = "Bearer " + JsonPath.read(body(started), "$.result.access_token");

    assertThat(patch(table + "/" + id, imp, Map.of("title", "by target"))).hasStatusOk();
    Map<String, Object> row = rows(id, "update").getFirst();
    assertThat(row).containsEntry("user", name).containsEntry("reason", "impersonated by admin");

    assertThat(post("/api/v1/auth/impersonate/end", imp, Map.of())).hasStatusOk();
    List<Map<String, Object>> events =
        query(
            "SELECT * FROM sys_audit WHERE tablename = 'sys_user_session'"
                + " AND fieldname = 'impersonating' AND (newvalue = ? OR oldvalue = ?)"
                + " ORDER BY sys_created_on",
            name,
            name);
    assertThat(events).hasSize(2);
    assertThat(events.get(0))
        .containsEntry("operation", "event")
        .containsEntry("user", "admin")
        .containsEntry("newvalue", name);
    assertThat(events.get(1)).containsEntry("user", "admin").containsEntry("oldvalue", name);
  }

  @Test
  void elevationIsAudited() {
    String token = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    String sessionUser = "admin";
    long before = countWhere("fieldname = 'elevated_roles' AND \"user\" = '" + sessionUser + "'");
    assertThat(post("/api/v1/auth/elevate", token, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat(mvc.delete().uri("/api/v1/auth/elevate").header("Authorization", token).exchange())
        .hasStatus(HttpStatus.NO_CONTENT);
    List<Map<String, Object>> events =
        query(
            "SELECT * FROM sys_audit WHERE fieldname = 'elevated_roles' AND \"user\" = ?"
                + " ORDER BY sys_created_on DESC LIMIT 2",
            sessionUser);
    assertThat(countWhere("fieldname = 'elevated_roles' AND \"user\" = '" + sessionUser + "'"))
        .isEqualTo(before + 2);
    assertThat(events.get(1)).containsEntry("newvalue", "security_admin");
    assertThat(events.get(0))
        .containsEntry("oldvalue", "security_admin")
        .containsEntry("newvalue", null);
  }

  @Test
  void auditTableIsReadOnlyForEveryone() {
    String table = newTable("c_aud_ro");
    String id = create(admin(), table, Map.of("title", "t"));
    String auditId = audit(id).getFirst().get("sys_id").toString();
    Map<String, Object> forged =
        Map.of(
            "tablename",
            table,
            "documentkey",
            id,
            "fieldname",
            "title",
            "user",
            "x",
            "record_checkpoint",
            1,
            "operation",
            "insert");

    for (String token : List.of(admin(), secAdmin())) {
      assertThat(post("/api/v1/table/sys_audit", token, forged)).hasStatus(HttpStatus.FORBIDDEN);
      assertThat(patch("sys_audit/" + auditId, token, Map.of("newvalue", "tampered")))
          .hasStatus(HttpStatus.FORBIDDEN);
      assertThat(delete("sys_audit/" + auditId, token)).hasStatus(HttpStatus.FORBIDDEN);
    }
    assertThat(get("/api/v1/table/sys_audit/" + auditId, admin())).hasStatusOk();
    assertThat(total(get("/api/v1/table/sys_audit?query=documentkey=" + id, admin()))).isEqualTo(1);
    assertThat(total(get("/api/v1/table/sys_audit", itilUser()))).isZero();
  }

  @Test
  void historyApiAppliesRecordAndFieldAcl() {
    String table = newTable("c_aud_hist");
    String itil = itilUser();
    String userId = userIds.get(itil);
    String id = create(admin(), table, Map.of("title", "one", "secret_note", "classified"));
    assertThat(
            patch(
                table + "/" + id,
                admin(),
                Map.of("title", "two", "secret_note", "top", "assigned_to", userId)))
        .hasStatusOk();

    // read 규칙 없음 → 404
    assertThat(get("/api/v1/audit/" + table + "/" + id, itil)).hasStatus(HttpStatus.NOT_FOUND);

    acl(table, "record", "read", List.of("itil"), null);
    acl(table + ".secret_note", "field", "read", List.of("admin"), null);
    MvcTestResult r = get("/api/v1/audit/" + table + "/" + id, itil);
    assertThat(r).hasStatusOk();
    String json = body(r);
    assertThat(json).doesNotContain("secret_note", "classified", "top");
    assertThat((Integer) JsonPath.read(json, "$.result[0].checkpoint")).isEqualTo(1);
    assertThat((String) JsonPath.read(json, "$.result[0].operation")).isEqualTo("update");
    assertThat((Integer) JsonPath.read(json, "$.result[1].checkpoint")).isEqualTo(0);
    List<Map<String, Object>> changes = JsonPath.read(json, "$.result[0].changes");
    assertThat(changes).extracting(c -> c.get("field")).containsExactly("assigned_to", "title");
    Map<String, Object> assigned = changes.getFirst();
    assertThat(assigned.get("new")).isEqualTo(userId);
    assertThat(assigned.get("new_display")).isNotEqualTo(userId).isNotNull();
    assertThat(changes.get(1)).containsEntry("old", "one").containsEntry("new", "two");

    // admin은 전체 필드
    assertThat(body(get("/api/v1/audit/" + table + "/" + id, admin()))).contains("secret_note");

    // 페이징: 그룹 단위
    String page = body(get("/api/v1/audit/" + table + "/" + id + "?limit=1&offset=1", admin()));
    assertThat((List<?>) JsonPath.read(page, "$.result")).hasSize(1);
    assertThat((Integer) JsonPath.read(page, "$.result[0].checkpoint")).isEqualTo(0);

    // 삭제 후: sys_audit read 권한(admin)만 이력 조회
    assertThat(delete(table + "/" + id, admin())).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(get("/api/v1/audit/" + table + "/" + id, itil)).hasStatus(HttpStatus.NOT_FOUND);
    String afterDelete = body(get("/api/v1/audit/" + table + "/" + id, admin()));
    assertThat((String) JsonPath.read(afterDelete, "$.result[0].operation")).isEqualTo("delete");

    assertThat(get("/api/v1/audit/" + table + "/" + UUID.randomUUID(), admin()))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void auditStaysInItsTenant() {
    String table = newTable("c_aud_ten");
    String id = create(admin(), table, Map.of("title", "a"));
    assertThat(audit(id)).isNotEmpty();

    String key = "audb_" + UUID.randomUUID().toString().substring(0, 6);
    provisioner.provision(TenantKey.of(key), "Audit B", "aud-b-admin-pw-1");
    admins.put(key, TestLogin.bearer(mvc, key, "admin", "aud-b-admin-pw-1"));
    tenant = key;
    assertThat(audit(id)).isEmpty();
    assertThat(get("/api/v1/audit/" + table + "/" + id, admin())).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(total(get("/api/v1/table/sys_audit?query=documentkey=" + id, admin()))).isZero();
  }

  // ---------------------------------------------------------------- helpers

  private String admin() {
    return admins.get(tenant);
  }

  private String secAdmin() {
    if (secAdmin == null) {
      String token = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
      assertThat(post("/api/v1/auth/elevate", token, Map.of("roles", List.of("security_admin"))))
          .hasStatus(HttpStatus.NO_CONTENT);
      secAdmin = token;
    }
    return secAdmin;
  }

  private List<Map<String, Object>> audit(String documentKey) {
    return query(
        "SELECT * FROM sys_audit WHERE documentkey = CAST(? AS uuid) ORDER BY fieldname",
        documentKey);
  }

  private List<Map<String, Object>> rows(String documentKey, String operation) {
    return query(
        "SELECT * FROM sys_audit WHERE documentkey = CAST(? AS uuid) AND operation = ?"
            + " ORDER BY fieldname",
        documentKey,
        operation);
  }

  private String auditValues(String documentKey) {
    return audit(documentKey).stream()
        .map(r -> r.get("oldvalue") + "|" + r.get("newvalue"))
        .reduce("", String::concat);
  }

  private static Map<String, Object> field(List<Map<String, Object>> rows, String field) {
    return rows.stream().filter(r -> field.equals(r.get("fieldname"))).findFirst().orElseThrow();
  }

  private long countWhere(String where) {
    return tenantJdbc.inTenant(
        TenantKey.of(tenant),
        j -> j.sql("SELECT count(*) FROM sys_audit WHERE " + where).query(Long.class).single());
  }

  private List<Map<String, Object>> query(String sql, Object... params) {
    return tenantJdbc.inTenant(
        TenantKey.of(tenant), j -> j.sql(sql).params(params).query().listOfRows());
  }

  private String acl(String name, String type, String op, List<String> roles, String condition) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", name);
    v.put("type", type);
    v.put("operation", op);
    v.put("admin_overrides", true);
    if (condition != null) {
      v.put("condition", condition);
    }
    String id = create(secAdmin(), "sys_security_acl", v);
    for (String role : roles) {
      create(
          secAdmin(),
          "sys_security_acl_role",
          Map.of("acl", id, "role", sysIdOf("sys_user_role", "name=" + role)));
    }
    return id;
  }

  /** 필드 title, secret_note, assigned_to(sys_user)를 가진 테이블 */
  private String newTable(String prefix) {
    String table = uniqueName(prefix);
    create(admin(), "sys_db_object", Map.of("name", table, "label", "Audit test"));
    addField(table, "title", "string");
    addField(table, "secret_note", "string");
    Map<String, Object> ref = new LinkedHashMap<>(fieldValues(table, "assigned_to", "reference"));
    ref.put("reference", "sys_user");
    create(admin(), "sys_dictionary", ref);
    return table;
  }

  private void addField(String table, String element, String type) {
    create(admin(), "sys_dictionary", fieldValues(table, element, type));
  }

  private static Map<String, Object> fieldValues(String table, String element, String type) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    if ("string".equals(type)) {
      v.put("max_length", 100);
    }
    return v;
  }

  /** itil Role 사용자를 만들고 로그인한 토큰 */
  private String itilUser() {
    String name = uniqueName("u");
    String id =
        create(
            admin(),
            "sys_user",
            Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    create(
        admin(),
        "sys_user_has_role",
        Map.of("user", id, "role", sysIdOf("sys_user_role", "name=itil")));
    String token = TestLogin.bearer(mvc, tenant, name, PASSWORD);
    userIds.put(token, id);
    return token;
  }

  private String sysIdOf(String table, String query) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=" + query, admin())), "$.result[0].sys_id");
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = post("/api/v1/table/" + table, token, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private static String uniqueName(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private static long total(MvcTestResult r) {
    assertThat(r).hasStatusOk();
    return Long.parseLong(r.getResponse().getHeader("X-Total-Count"));
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult delete(String path, String token) {
    return mvc.delete().uri("/api/v1/table/" + path).header("Authorization", token).exchange();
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
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
