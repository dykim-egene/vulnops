package com.vulnops.platform.dictionary;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-02 §10 인수 조건: Table API로 테이블·필드를 정의하면 런타임 DDL이 따라온다. */
class RuntimeDictionaryTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;

  private String admin;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
  }

  @Test
  void createTableAddFieldsAndCrudWithoutCode() {
    String table = uniqueTable("c_asset");
    MvcTestResult created =
        post("sys_db_object", Map.of("name", table, "label", "Asset", "number_prefix", "AST"));
    assertThat(created).hasStatus(HttpStatus.CREATED);

    // 표준 컬럼 + number 필드가 물리·딕셔너리 양쪽에 생긴다
    assertThat(physicalColumns(table))
        .containsExactlyInAnyOrder(
            "sys_id",
            "sys_created_on",
            "sys_created_by",
            "sys_updated_on",
            "sys_updated_by",
            "sys_mod_count",
            "number");
    assertThat(physicalColumns(table)).isEqualTo(dictionaryColumns(table));

    addField(table, "hostname", "string", Map.of("max_length", 100, "mandatory", true));
    addField(table, "owner", "reference", Map.of("reference", "sys_user"));
    addField(table, "score", "decimal", Map.of());

    MvcTestResult rec = post(table, Map.of("hostname", "web-01", "score", 7.5));
    assertThat(rec).hasStatus(HttpStatus.CREATED);
    String id = JsonPath.read(body(rec), "$.result.sys_id");
    assertThat((String) JsonPath.read(body(rec), "$.result.number")).matches("AST\\d{7}");

    // 필드 추가 시 기본값이 기존 행에 채워진다
    addField(table, "category", "string", Map.of("default_value", "server"));
    assertThat((String) JsonPath.read(body(get(table + "/" + id)), "$.result.category"))
        .isEqualTo("server");

    assertThat(post(table, Map.of("score", 1))).hasStatus(HttpStatus.BAD_REQUEST); // mandatory
    assertThat(patch(table + "/" + id, Map.of("hostname", "web-02"))).hasStatusOk();
    assertThat(
            get(table + "?query=hostnameSTARTSWITHweb^score>5")
                .getResponse()
                .getHeader("X-Total-Count"))
        .isEqualTo("1");
    assertThat(physicalColumns(table)).isEqualTo(dictionaryColumns(table));
  }

  @Test
  void childOfTaskSharesRowsNumberingAndChoices() {
    String child = uniqueTable("c_incident");
    String taskId = sysIdOf("sys_db_object", "name=task");
    assertThat(
            post(
                "sys_db_object", Map.of("name", child, "label", "Incident", "super_class", taskId)))
        .hasStatus(HttpStatus.CREATED);
    assertThat(physicalColumns(child)).containsExactly("sys_id");
    addField(child, "impact", "integer", Map.of());

    // 조상과 같은 이름의 필드는 거부, 부모에 자식과 같은 이름 추가도 거부
    assertThat(addFieldResult(child, "short_description", "string", Map.of()))
        .hasStatus(HttpStatus.BAD_REQUEST);

    MvcTestResult rec =
        post(child, Map.of("short_description", "disk full", "impact", 2, "priority", 3));
    assertThat(rec).hasStatus(HttpStatus.CREATED);
    String id = JsonPath.read(body(rec), "$.result.sys_id");
    assertThat((String) JsonPath.read(body(rec), "$.result.number")).matches("TSK\\d{7}");
    assertThat((String) JsonPath.read(body(rec), "$.result.sys_class_name")).isEqualTo(child);

    // 부모 테이블 조회에 포함되고, 상속 choice 표시값이 나온다
    assertThat(get("task/" + id)).hasStatusOk();
    assertThat(get("task?query=sys_class_name=" + child).getResponse().getHeader("X-Total-Count"))
        .isEqualTo("1");
    assertThat(
            (String)
                JsonPath.read(
                    body(get(child + "/" + id + "?display_value=true")), "$.result.priority"))
        .isEqualTo("3 - Moderate");
    assertThat(
            get(child + "?query=impact=2^short_descriptionLIKEdisk")
                .getResponse()
                .getHeader("X-Total-Count"))
        .isEqualTo("1");

    MvcTestResult patched =
        patch(child + "/" + id, Map.of("short_description", "disk ok", "impact", 3));
    assertThat(patched).hasStatusOk();
    assertThat((Integer) JsonPath.read(body(patched), "$.result.sys_mod_count")).isEqualTo(1);

    // 부모 테이블로 지워도 계층 전체가 지워진다
    assertThat(mvc.delete().uri("/api/v1/table/task/" + id).header("Authorization", admin))
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat(get(child + "/" + id)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(count("SELECT count(*) FROM \"" + child + "\"")).isZero();
  }

  @Test
  void invalidTableAndFieldNamesAreRejected() {
    for (String name :
        List.of(
            "c_a;drop",
            "select",
            "sys_custom",
            "x_other_thing",
            "C_upper",
            "c_" + "a".repeat(62))) {
      MvcTestResult r = post("sys_db_object", Map.of("name", name, "label", "Bad"));
      assertThat(r).as(name).hasStatus(HttpStatus.BAD_REQUEST);
    }
    String table = uniqueTable("c_names");
    post("sys_db_object", Map.of("name", table, "label", "Names"));
    for (String element : List.of("sys_x", "Bad", "a-b", "x;drop")) {
      assertThat(addFieldResult(table, element, "string", Map.of()))
          .as(element)
          .hasStatus(HttpStatus.BAD_REQUEST);
    }
    assertThat(addFieldResult(table, "ok_ref", "reference", Map.of("reference", "c_nosuch")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(addFieldResult(table, "ok_type", "no_such_type", Map.of()))
        .hasStatus(HttpStatus.BAD_REQUEST);
    // 예약어 필드 이름은 인용해서 허용
    addField(table, "order", "integer", Map.of());
    assertThat(post(table, Map.of("order", 1))).hasStatus(HttpStatus.CREATED);
  }

  @Test
  void deletingFieldDeactivatesAndKeepsColumn() {
    String table = uniqueTable("c_del");
    post("sys_db_object", Map.of("name", table, "label", "Del"));
    String fieldId = addField(table, "legacy", "string", Map.of());
    assertThat(
            mvc.delete()
                .uri("/api/v1/table/sys_dictionary/" + fieldId)
                .header("Authorization", admin))
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat((Boolean) JsonPath.read(body(get("sys_dictionary/" + fieldId)), "$.result.active"))
        .isFalse();
    assertThat(physicalColumns(table)).contains("legacy");
    assertThat(post(table, Map.of("legacy", "x"))).hasStatus(HttpStatus.BAD_REQUEST);
    MvcTestResult rec = post(table, Map.of());
    assertThat(body(rec)).doesNotContain("legacy");

    // 표준 필드 삭제는 거부
    String sysIdField = sysIdOf("sys_dictionary", "name=" + table + "^element=sys_created_on");
    assertThat(
            mvc.delete()
                .uri("/api/v1/table/sys_dictionary/" + sysIdField)
                .header("Authorization", admin))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void failedDdlRollsBackRecordAndSchema() {
    String table = uniqueTable("c_dup");
    post("sys_db_object", Map.of("name", table, "label", "Dup"));
    String fieldId = addField(table, "code", "string", Map.of());
    post(table, Map.of("code", "A"));
    post(table, Map.of("code", "A"));
    // 중복 값이 있어 유니크 인덱스 생성 실패 → 400, 딕셔너리 변경도 롤백
    MvcTestResult r = patch("sys_dictionary/" + fieldId, Map.of("unique", true));
    assertThat(r).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((Boolean) JsonPath.read(body(get("sys_dictionary/" + fieldId)), "$.result.unique"))
        .isFalse();

    // 같은 이름 필드 두 번째 추가 → 400, 컬럼·딕셔너리 그대로
    assertThat(addFieldResult(table, "code", "string", Map.of())).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(physicalColumns(table)).isEqualTo(dictionaryColumns(table));
  }

  @Test
  void fieldChangesAreLimited() {
    String table = uniqueTable("c_chg");
    post("sys_db_object", Map.of("name", table, "label", "Chg"));
    String fieldId = addField(table, "title", "string", Map.of("max_length", 50));
    assertThat(patch("sys_dictionary/" + fieldId, Map.of("max_length", 100))).hasStatusOk();
    assertThat(
            count(
                "SELECT character_maximum_length FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = '"
                    + table
                    + "' AND column_name = 'title'"))
        .isEqualTo(100);
    assertThat(patch("sys_dictionary/" + fieldId, Map.of("max_length", 10)))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(patch("sys_dictionary/" + fieldId, Map.of("internal_type", "integer")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(patch("sys_dictionary/" + fieldId, Map.of("unique", true))).hasStatusOk();
    post(table, Map.of("title", "same"));
    assertThat(post(table, Map.of("title", "same"))).hasStatus(HttpStatus.BAD_REQUEST);

    String tableId = sysIdOf("sys_db_object", "name=" + table);
    assertThat(patch("sys_db_object/" + tableId, Map.of("name", table + "_x")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(patch("sys_db_object/" + tableId, Map.of("label", "Changed"))).hasStatusOk();
  }

  @Test
  void dropTableOnlyWhenEmptyAndNotExtended() {
    String parent = uniqueTable("c_par");
    post("sys_db_object", Map.of("name", parent, "label", "Parent", "is_extendable", true));
    String parentId = sysIdOf("sys_db_object", "name=" + parent);
    String child = uniqueTable("c_chi");
    post("sys_db_object", Map.of("name", child, "label", "Child", "super_class", parentId));
    String childId = sysIdOf("sys_db_object", "name=" + child);

    assertThat(body(delete("sys_db_object/" + parentId))).contains("TABLE_HAS_CHILDREN");
    String rec = JsonPath.read(body(post(child, Map.of())), "$.result.sys_id");
    assertThat(body(delete("sys_db_object/" + childId))).contains("TABLE_NOT_EMPTY");
    delete(child + "/" + rec);
    assertThat(delete("sys_db_object/" + childId)).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(physicalColumns(child)).isEmpty();
    assertThat(dictionaryColumns(child)).isEmpty();
    assertThat(delete("sys_db_object/" + parentId)).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(get(parent)).hasStatus(HttpStatus.NOT_FOUND);

    // baseline 테이블은 삭제 불가
    assertThat(delete("sys_db_object/" + sysIdOf("sys_db_object", "name=task")))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void metadataTableGetsScopeColumnsAndProtection() {
    String table = uniqueTable("c_meta");
    assertThat(post("sys_db_object", Map.of("name", table, "label", "Meta", "update_synch", true)))
        .hasStatus(HttpStatus.CREATED);
    assertThat(physicalColumns(table)).contains("sys_scope", "sys_update_name", "sys_policy");
    MvcTestResult rec = post(table, Map.of());
    assertThat((String) JsonPath.read(body(rec), "$.result.sys_update_name"))
        .startsWith(table + "_");
    assertThat(
            count("SELECT count(*) FROM pg_trigger WHERE tgname = '" + table + "_protect_delete'"))
        .isEqualTo(1);
  }

  // --- helpers ---

  private static String uniqueTable(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8).replace("-", "");
  }

  private String addField(String table, String element, String type, Map<String, Object> extra) {
    MvcTestResult r = addFieldResult(table, element, type, extra);
    assertThat(r).as(element).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult addFieldResult(
      String table, String element, String type, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>(extra);
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    return post("sys_dictionary", v);
  }

  private String sysIdOf(String table, String query) {
    return JsonPath.read(body(get(table + "?query=" + query)), "$.result[0].sys_id");
  }

  private Set<String> physicalColumns(String table) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            new TreeSet<>(
                j.sql(
                        """
                        SELECT column_name FROM information_schema.columns
                         WHERE table_schema = current_schema() AND table_name = ?
                        """)
                    .param(table)
                    .query(String.class)
                    .list()));
  }

  private Set<String> dictionaryColumns(String table) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            new TreeSet<>(
                j.sql("SELECT element FROM sys_dictionary WHERE name = ? AND element <> ''")
                    .param(table)
                    .query(String.class)
                    .list()));
  }

  private long count(String sql) {
    return tenantJdbc.inTenant(TenantKey.of(DEMO), j -> j.sql(sql).query(Long.class).single());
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

  private MvcTestResult delete(String path) {
    return mvc.delete().uri("/api/v1/table/" + path).header("Authorization", admin).exchange();
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
