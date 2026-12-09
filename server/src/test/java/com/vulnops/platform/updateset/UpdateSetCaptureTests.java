package com.vulnops.platform.updateset;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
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

/** P-03 §10 / P-07 §8 인수 조건 중 캡처 (M2 4단계). */
class UpdateSetCaptureTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;

  private String admin;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
  }

  /**
   * 현재 세트 선택을 지운다 → 다음 기록은 스코프 Default로 간다. 테스트 순서와 무관하게 다른 테스트가 complete·다른 스코프 세트에 묶이지 않도록 한다.
   * (테스트 정리용 직접 SQL)
   */
  @AfterEach
  void clearCurrentSet() {
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql(
                    "DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%' OR name = 'vulnops.current_scope'")
                .update());
  }

  @Test
  void metadataChangeKeepsOneEntryWithFinalPayloadAndEveryVersion() {
    String table = "c_us_cap_" + suffix();
    assertThat(post("sys_db_object", Map.of("name", table, "label", "Cap")))
        .hasStatus(HttpStatus.CREATED);
    String fieldId =
        JsonPath.read(
            body(
                post(
                    "sys_dictionary",
                    Map.of(
                        "name", table,
                        "element", "c_note",
                        "column_label", "Note",
                        "internal_type", "string",
                        "max_length", 100))),
            "$.result.sys_id");
    String updateName = "sys_dictionary_" + fieldId;
    long firstSequence = entrySequence(updateName);

    for (String label : List.of("Note 1", "Note 2", "Note 3")) {
      assertThat(patch("sys_dictionary/" + fieldId, Map.of("column_label", label))).hasStatusOk();
    }

    assertThat(count("SELECT count(*) FROM sys_update_entry WHERE name = ?", updateName))
        .isEqualTo(1);
    String payload =
        querySingle(
            "SELECT payload::text FROM sys_update_entry WHERE name = ?", String.class, updateName);
    assertThat((String) JsonPath.read(payload, "$.column_label")).isEqualTo("Note 3");
    assertThat((String) JsonPath.read(payload, "$.sys_id")).isEqualTo(fieldId);
    assertThat((Integer) JsonPath.read(payload, "$.sys_mod_count")).isEqualTo(3);
    assertThat(
            querySingle(
                "SELECT action FROM sys_update_entry WHERE name = ?", String.class, updateName))
        .isEqualTo("INSERT_OR_UPDATE");
    // 이 세트에서 만든 레코드라 이관 기준 mod_count 없음
    assertThat(
            querySingle(
                "SELECT base_mod_count FROM sys_update_entry WHERE name = ?",
                Integer.class,
                updateName))
        .isNull();
    assertThat(entrySequence(updateName)).isGreaterThan(firstSequence);
    // 버전: insert 1 + 수정 3
    assertThat(count("SELECT count(*) FROM sys_update_version WHERE name = ?", updateName))
        .isEqualTo(4);

    // 기본 세트는 global Default, 엔트리는 그 세트에
    MvcTestResult current =
        mvc.get().uri("/api/v1/updateset/current").header("Authorization", admin).exchange();
    assertThat(current).hasStatusOk();
    assertThat((String) JsonPath.read(body(current), "$.result.name")).isEqualTo("Default");
    assertThat((String) JsonPath.read(body(current), "$.result.scope")).isEqualTo("global");
    assertThat(
            querySingle(
                "SELECT update_set::text FROM sys_update_entry WHERE name = ?",
                String.class,
                updateName))
        .isEqualTo(JsonPath.read(body(current), "$.result.sysId"));

    // 테이블 생성에 딸린 표준 필드 딕셔너리도 같은 세트에 사용자 이름으로 기록
    assertThat(
            count(
                """
                SELECT count(*) FROM sys_update_entry e JOIN sys_dictionary d ON e.target_sys_id = d.sys_id
                 WHERE d.name = ? AND d.element = 'sys_created_on' AND e.sys_created_by = 'admin'
                """,
                table))
        .isEqualTo(1);
  }

  @Test
  void sameScriptUpdatedThreeTimesKeepsOneEntryWithFinalScript() {
    Map<String, Object> br = new java.util.LinkedHashMap<>();
    br.put("name", "cap_br_" + suffix());
    br.put("collection", "task");
    br.put("when", "before");
    br.put("script", "var v = 0;");
    String id = JsonPath.read(body(post("sys_script", br)), "$.result.sys_id");
    for (int i = 1; i <= 3; i++) {
      assertThat(patch("sys_script/" + id, Map.of("script", "var v = " + i + ";"))).hasStatusOk();
    }
    String name = "sys_script_" + id;
    assertThat(count("SELECT count(*) FROM sys_update_entry WHERE name = ?", name)).isEqualTo(1);
    String payload =
        querySingle(
            "SELECT payload::text FROM sys_update_entry WHERE name = ?", String.class, name);
    assertThat((String) JsonPath.read(payload, "$.script")).isEqualTo("var v = 3;");
  }

  @Test
  void businessDataIsNotCaptured() {
    String id =
        JsonPath.read(
            body(post("task", Map.of("short_description", "not captured"))), "$.result.sys_id");
    assertThat(patch("task/" + id, Map.of("short_description", "still not"))).hasStatusOk();
    assertThat(count("SELECT count(*) FROM sys_update_entry WHERE target_sys_id = ?::uuid", id))
        .isZero();
    assertThat(count("SELECT count(*) FROM sys_update_version WHERE target_sys_id = ?::uuid", id))
        .isZero();
  }

  @Test
  void deleteIsCapturedWithPayloadBeforeDelete() {
    String table = "c_us_del_" + suffix();
    post("sys_db_object", Map.of("name", table, "label", "Del"));
    post(
        "sys_dictionary",
        Map.of(
            "name",
            table,
            "element",
            "c_kind",
            "column_label",
            "Kind",
            "internal_type",
            "choice",
            "max_length",
            20));
    String choiceId =
        JsonPath.read(
            body(
                post(
                    "sys_choice",
                    Map.of("name", table, "element", "c_kind", "value", "a", "label", "Alpha"))),
            "$.result.sys_id");
    assertThat(
            mvc.delete()
                .uri("/api/v1/table/sys_choice/" + choiceId)
                .header("Authorization", admin)
                .exchange())
        .hasStatus(HttpStatus.NO_CONTENT);

    String updateName = "sys_choice_" + choiceId;
    assertThat(
            querySingle(
                "SELECT action FROM sys_update_entry WHERE name = ?", String.class, updateName))
        .isEqualTo("DELETE");
    String payload =
        querySingle(
            "SELECT payload::text FROM sys_update_entry WHERE name = ?", String.class, updateName);
    assertThat((String) JsonPath.read(payload, "$.label")).isEqualTo("Alpha");
    assertThat(count("SELECT count(*) FROM sys_update_version WHERE name = ?", updateName))
        .isEqualTo(2);
  }

  /** 테이블 삭제에 딸린 딕셔너리·choice·번호 규칙 정리도 DELETE로 캡처돼야 이관 시 고아 메타데이터가 생기지 않는다 */
  @Test
  void dropTableCapturesDeleteOfDerivedMetadata() {
    String table = "c_us_drop_" + suffix();
    post("sys_db_object", Map.of("name", table, "label", "Drop", "number_prefix", "DRP"));
    post(
        "sys_dictionary",
        Map.of(
            "name",
            table,
            "element",
            "c_kind",
            "column_label",
            "Kind",
            "internal_type",
            "choice",
            "max_length",
            20));
    post("sys_choice", Map.of("name", table, "element", "c_kind", "value", "a", "label", "Alpha"));
    String tableId = sysIdOf("sys_db_object", "name=" + table);

    assertThat(
            mvc.delete()
                .uri("/api/v1/table/sys_db_object/" + tableId)
                .header("Authorization", admin)
                .exchange())
        .hasStatus(HttpStatus.NO_CONTENT);

    String ofTable =
        "FROM sys_update_entry WHERE (payload->>'name' = ? OR payload->>'category' = ?)";
    for (String t : List.of("sys_db_object", "sys_dictionary", "sys_choice", "sys_number")) {
      assertThat(
              count(
                  "SELECT count(*) " + ofTable + " AND table_name = ? AND action = 'DELETE'",
                  table,
                  table,
                  t))
          .as(t + " DELETE 캡처")
          .isPositive();
    }
    assertThat(count("SELECT count(*) " + ofTable + " AND action <> 'DELETE'", table, table))
        .as("삭제 후에도 INSERT_OR_UPDATE로 남은 엔트리")
        .isZero();
    assertThat(count("SELECT count(*) FROM sys_dictionary WHERE name = ?", table)).isZero();
    assertThat(count("SELECT count(*) FROM sys_number WHERE category = ?", table)).isZero();
  }

  @Test
  void completeSetRejectsMetadataWriteAndRollsBackRecord() {
    String table = "c_us_cmp_" + suffix();
    post("sys_db_object", Map.of("name", table, "label", "Before"));
    String tableId = sysIdOf("sys_db_object", "name=" + table);

    String setId =
        JsonPath.read(
            body(post("sys_update_set", Map.of("name", "us complete " + suffix()))),
            "$.result.sys_id");
    assertThat(putCurrent(setId)).hasStatusOk();
    assertThat(patch("sys_update_set/" + setId, Map.of("state", "complete"))).hasStatusOk();

    MvcTestResult rejected = patch("sys_db_object/" + tableId, Map.of("label", "After"));
    assertThat(rejected).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(rejected)).contains("UPDATE_SET_NOT_IN_PROGRESS");
    assertThat((String) JsonPath.read(body(get("sys_db_object/" + tableId)), "$.result.label"))
        .isEqualTo("Before");
    assertThat(count("SELECT count(*) FROM sys_update_entry WHERE update_set = ?::uuid", setId))
        .isZero();

    // complete 세트로는 전환할 수 없다
    MvcTestResult switchBack = putCurrent(setId);
    assertThat(switchBack).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(switchBack)).contains("UPDATE_SET_NOT_IN_PROGRESS");
  }

  @Test
  void everyScopeHasADefaultSetFromTheStart() {
    // 테넌트를 만들 때 모든 스코프에 진행 중인 Default가 있다
    assertThat(
            count(
                "SELECT count(*) FROM sys_scope sc WHERE NOT EXISTS (SELECT 1 FROM sys_update_set s"
                    + " WHERE s.name = 'Default' AND s.state = 'in_progress' AND COALESCE(s.application,"
                    + " (SELECT g.sys_id FROM sys_scope g WHERE g.scope = 'global')) = sc.sys_id)"))
        .isZero();
    // 새 스코프를 만들면 그 스코프의 Default도 생긴다
    String scope = "x_df" + suffix();
    String scopeId =
        JsonPath.read(
            body(post("sys_scope", Map.of("scope", scope, "name", "DF " + scope))),
            "$.result.sys_id");
    assertThat(
            count(
                "SELECT count(*) FROM sys_update_set WHERE name = 'Default' AND state ="
                    + " 'in_progress' AND application = ?::uuid",
                scopeId))
        .isEqualTo(1);
  }

  @Test
  void currentScopeDecidesNewRecordsTheSetAndWhatCanBeChanged() {
    MvcTestResult scope = api("GET", "/api/v1/updateset/scope", null);
    assertThat((String) JsonPath.read(body(scope), "$.result.scope")).isEqualTo("global");
    // global에서 고른 세트
    String globalSet =
        JsonPath.read(
            body(post("sys_update_set", Map.of("name", "us global pick " + suffix()))),
            "$.result.sys_id");
    assertThat(putCurrent(globalSet)).hasStatusOk();
    String globalProp =
        JsonPath.read(
            body(post("sys_properties", Map.of("name", "us.g." + suffix(), "value", "1"))),
            "$.result.sys_id");

    // 스코프를 바꾸면 새 레코드는 그 스코프로, 그 스코프의 Default에 기록된다
    String name = "x_sc" + suffix();
    String scopeId =
        JsonPath.read(
            body(post("sys_scope", Map.of("scope", name, "name", "SC " + name))),
            "$.result.sys_id");
    assertThat(api("PUT", "/api/v1/updateset/scope", Map.of("sysId", scopeId))).hasStatusOk();
    MvcTestResult current = api("GET", "/api/v1/updateset/current", null);
    assertThat((String) JsonPath.read(body(current), "$.result.name")).isEqualTo("Default");
    assertThat((String) JsonPath.read(body(current), "$.result.application")).isEqualTo(scopeId);
    String scopedProp =
        JsonPath.read(
            body(post("sys_properties", Map.of("name", name + ".p", "value", "1"))),
            "$.result.sys_id");
    assertThat(
            querySingle(
                "SELECT sys_scope::text FROM sys_properties WHERE sys_id = ?::uuid",
                String.class,
                scopedProp))
        .isEqualTo(scopeId);
    assertThat(
            count(
                "SELECT count(*) FROM sys_update_entry e JOIN sys_update_set s ON s.sys_id ="
                    + " e.update_set WHERE e.target_sys_id = ?::uuid AND s.name = 'Default' AND"
                    + " s.application = ?::uuid",
                scopedProp,
                scopeId))
        .isEqualTo(1);

    // 다른 스코프의 레코드는 바꿀 수 없다
    MvcTestResult other = patch("sys_properties/" + globalProp, Map.of("value", "2"));
    assertThat(other).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(other)).contains("UPDATE_SET_SCOPE_MISMATCH").contains("global");

    // global로 돌아가면 global에서 마지막으로 고른 세트가 현재 세트다
    String globalId =
        querySingle("SELECT sys_id::text FROM sys_scope WHERE scope = 'global'", String.class);
    assertThat(api("PUT", "/api/v1/updateset/scope", Map.of("sysId", globalId))).hasStatusOk();
    current = api("GET", "/api/v1/updateset/current", null);
    assertThat((String) JsonPath.read(body(current), "$.result.sysId")).isEqualTo(globalSet);
    assertThat(patch("sys_properties/" + globalProp, Map.of("value", "2"))).hasStatusOk();
  }

  @Test
  void fulfillersChooseScopeAndSetButUsersWithoutRolesCannot() {
    String scopeName = "x_ful" + suffix();
    post("sys_scope", Map.of("scope", scopeName, "name", "F " + scopeName));
    String itil = login(user("us-itil", "itil"));
    String plain = login(user("us-plain", null));
    MvcTestResult scopes = api("GET", "/api/v1/updateset/scopes", null, itil);
    assertThat(scopes).hasStatusOk();
    assertThat(JsonPath.<List<String>>read(body(scopes), "$.result[*].scope"))
        .contains("global", scopeName);
    String vuln =
        JsonPath.<List<String>>read(
                body(scopes), "$.result[?(@.scope == '" + scopeName + "')].sysId")
            .get(0);
    assertThat(api("PUT", "/api/v1/updateset/scope", Map.of("sysId", vuln), itil)).hasStatusOk();
    MvcTestResult sets = api("GET", "/api/v1/updateset/in-progress", null, itil);
    assertThat(JsonPath.<List<String>>read(body(sets), "$.result[*].name"))
        .containsExactly("Default");
    String set = JsonPath.read(body(sets), "$.result[0].sysId");
    assertThat(api("PUT", "/api/v1/updateset/current", Map.of("sysId", set), itil)).hasStatusOk();

    for (String uri :
        List.of(
            "/api/v1/updateset/scopes",
            "/api/v1/updateset/in-progress",
            "/api/v1/updateset/scope")) {
      assertThat(api("GET", uri, null, plain)).hasStatus(HttpStatus.FORBIDDEN);
    }
    assertThat(api("PUT", "/api/v1/updateset/scope", Map.of("sysId", vuln), plain))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void scopeMismatchRejectsWriteAndRollsBackRecord() {
    String scope = "x_us" + suffix();
    String scopeId =
        JsonPath.read(
            body(post("sys_scope", Map.of("scope", scope, "name", "US " + scope))),
            "$.result.sys_id");
    String setId =
        JsonPath.read(
            body(
                post(
                    "sys_update_set",
                    Map.of("name", "us scoped " + suffix(), "application", scopeId))),
            "$.result.sys_id");
    String table = "c_us_scp_" + suffix();
    post("sys_db_object", Map.of("name", table, "label", "Global"));
    String tableId = sysIdOf("sys_db_object", "name=" + table);

    assertThat(putCurrent(setId)).hasStatusOk();
    MvcTestResult rejected = patch("sys_db_object/" + tableId, Map.of("label", "Changed"));
    assertThat(rejected).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(rejected)).contains("UPDATE_SET_SCOPE_MISMATCH");
    assertThat((String) JsonPath.read(body(get("sys_db_object/" + tableId)), "$.result.label"))
        .isEqualTo("Global");
  }

  @Test
  void currentApiSwitchesAndValidates() {
    String setId =
        JsonPath.read(
            body(post("sys_update_set", Map.of("name", "us switch " + suffix()))),
            "$.result.sys_id");
    assertThat(putCurrent(setId)).hasStatusOk();
    MvcTestResult current =
        mvc.get().uri("/api/v1/updateset/current").header("Authorization", admin).exchange();
    assertThat((String) JsonPath.read(body(current), "$.result.sysId")).isEqualTo(setId);
    assertThat((String) JsonPath.read(body(current), "$.result.state")).isEqualTo("in_progress");

    // 전환 후 메타데이터 변경은 새 세트에
    String table = "c_us_sw_" + suffix();
    post("sys_db_object", Map.of("name", table, "label", "Switch"));
    String tableId = sysIdOf("sys_db_object", "name=" + table);
    assertThat(
            querySingle(
                "SELECT update_set::text FROM sys_update_entry WHERE name = ?",
                String.class,
                "sys_db_object_" + tableId))
        .isEqualTo(setId);

    assertThat(putCurrent("not-a-uuid")).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(putCurrent(UUID.randomUUID().toString())).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(mvc.get().uri("/api/v1/updateset/current").exchange())
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  // ------------------------------------------------------------ helpers

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private long entrySequence(String name) {
    return querySingle("SELECT sequence FROM sys_update_entry WHERE name = ?", Long.class, name);
  }

  private long count(String sql, Object... params) {
    return querySingle(sql, Long.class, params);
  }

  private <T> T querySingle(String sql, Class<T> type, Object... params) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j -> {
          var spec = j.sql(sql);
          for (Object p : params) {
            spec = spec.param(p);
          }
          return spec.query(type).optional().orElse(null);
        });
  }

  private MvcTestResult api(String method, String uri, Object payload) {
    return api(method, uri, payload, admin);
  }

  private MvcTestResult api(String method, String uri, Object payload, String token) {
    return mvc.method(org.springframework.http.HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(payload == null ? "" : JSON.writeValueAsString(payload))
        .exchange();
  }

  private static final String PASSWORD = "update-set-user-pw-1";

  /** Table API로 사용자와 Role을 만든다 (admin) */
  private String user(String prefix, String role) {
    String name = prefix + suffix();
    String id =
        JsonPath.read(
            body(
                post(
                    "sys_user",
                    Map.of("user_name", name, "name", name, "password_hash", PASSWORD))),
            "$.result.sys_id");
    if (role != null) {
      String roleId =
          querySingle("SELECT sys_id::text FROM sys_user_role WHERE name = ?", String.class, role);
      assertThat(post("sys_user_has_role", Map.of("user", id, "role", roleId)))
          .hasStatus(HttpStatus.CREATED);
    }
    return name;
  }

  private String login(String userName) {
    return TestLogin.bearer(mvc, DEMO, userName, PASSWORD);
  }

  private MvcTestResult putCurrent(String sysId) {
    return mvc.put()
        .uri("/api/v1/updateset/current")
        .header("Authorization", admin)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(Map.of("sysId", sysId)))
        .exchange();
  }

  private String sysIdOf(String table, String query) {
    return JsonPath.read(body(get(table + "?query=" + query)), "$.result[0].sys_id");
  }

  private MvcTestResult get(String path) {
    return mvc.get().uri("/api/v1/table/" + path).header("Authorization", admin).exchange();
  }

  private MvcTestResult post(String table, Map<String, Object> body) {
    return mvc.post()
        .uri("/api/v1/table/" + table)
        .header("Authorization", admin)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(body))
        .exchange();
  }

  private MvcTestResult patch(String path, Map<String, Object> body) {
    return mvc.patch()
        .uri("/api/v1/table/" + path)
        .header("Authorization", admin)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(body))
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
