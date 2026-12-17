package com.vulnops.platform.importset;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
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

/** P-14 1단계: 정의 저장 검사, 업로드와 임시 행, 권한, 연계 토큰, 이관, 테넌트 격리 */
class ImportSetTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "import-test-password-1";
  private static final String OTHER = "importtgt";
  private static final String SOURCE = "sys_import_source";
  private static final String MAP = "sys_transform_map";
  private static final String ENTRY = "sys_transform_entry";
  private static boolean provisioned;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;

  private String admin;
  private String other;

  private record User(String id, String token) {}

  @BeforeEach
  void setUp() {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(OTHER), "Import target", PASSWORD);
      provisioned = true;
    }
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    other = TestLogin.bearer(mvc, OTHER, "admin", PASSWORD);
  }

  /** 현재 Update Set 선택을 지운다 (테스트 정리용 직접 SQL) */
  @AfterEach
  void clearCurrentSet() {
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j -> j.sql("DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%'").update());
  }

  // ---------------------------------------------------------------- 업로드

  @Test
  void uploadStoresRowsInFileOrder() {
    User analyst = user("itil");
    Map<String, Object> def = csvSource("itil, approver_user");
    def.put("split_column", "cve");
    String api = source(def);

    MvcTestResult r =
        upload(
            analyst.token(),
            api + "/sets?file_name=C:%5Cscan%2F%EA%B2%B0%EA%B3%BC+1.csv",
            "host,cve\nweb-1,CVE-1;CVE-2\nonly\nweb-3,");
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    String id = JsonPath.read(body(r), "$.result.sys_id");
    assertThat((String) JsonPath.read(body(r), "$.result.number")).startsWith("IMP");
    assertThat((String) JsonPath.read(body(r), "$.result.file_name")).isEqualTo("결과 1.csv");
    assertThat((String) JsonPath.read(body(r), "$.result.source.api_name")).isEqualTo(api);
    assertThat((String) JsonPath.read(body(r), "$.result.requested_by")).isEqualTo(analyst.id());
    assertThat((String) JsonPath.read(body(r), "$.result.state")).isEqualTo("loaded");
    assertThat((Integer) JsonPath.read(body(r), "$.result.total_rows")).isEqualTo(4);
    assertThat((Integer) JsonPath.read(body(r), "$.result.errors")).isEqualTo(1);

    String rows = body(get(analyst.token(), "/api/v1/import/sets/" + id + "/rows"));
    assertThat((List<Integer>) JsonPath.read(rows, "$.result.rows[*].row_number"))
        .containsExactly(1, 1, 2, 3);
    assertThat((List<String>) JsonPath.read(rows, "$.result.rows[*].data.cve"))
        .containsExactly("CVE-1", "CVE-2", "", "");
    assertThat((List<String>) JsonPath.read(rows, "$.result.rows[*].state"))
        .containsExactly("pending", "pending", "error", "pending");
    String errors =
        body(get(analyst.token(), "/api/v1/import/sets/" + id + "/rows?state=error&limit=1"));
    assertThat((Integer) JsonPath.read(errors, "$.result.total")).isEqualTo(1);
    assertThat((String) JsonPath.read(errors, "$.result.rows[0].error")).contains("1 columns");
    assertThat(get(analyst.token(), "/api/v1/import/sets/" + id + "/rows?state=x"))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void rejectedFilesLeaveNothingBehind() {
    String api = source(csvSource(null));
    long sets = count("sys_import_set");
    long rows = count("sys_import_row");
    long counter = counter();

    problem(upload(admin, api + "/sets", "a,a\n1,2"), HttpStatus.BAD_REQUEST, "IMPORT_PARSE_ERROR");
    problem(
        upload(admin, api + "/sets", "a\n" + "1\n".repeat(50_001)),
        HttpStatus.BAD_REQUEST,
        "IMPORT_LIMIT_EXCEEDED");
    problem(
        upload(admin, api + "/sets", "a\n" + "x".repeat(26 * 1024 * 1024)),
        HttpStatus.CONTENT_TOO_LARGE,
        "IMPORT_FILE_TOO_LARGE");
    // 맵이 없는 정의는 올리면서 실행할 수 없고, 올린 것도 남지 않는다
    problem(
        upload(admin, api + "/sets?run=true", "a\n1"),
        HttpStatus.CONFLICT,
        "IMPORT_DEFINITION_INVALID");

    assertThat(count("sys_import_set")).isEqualTo(sets);
    assertThat(count("sys_import_row")).isEqualTo(rows);
    assertThat(counter()).isEqualTo(counter);
  }

  @Test
  void xmlDefinitionReadsParentValues() {
    Map<String, Object> def = new HashMap<>();
    def.put("format", "xml");
    def.put("row_path", "/scan/host/item");
    def.put(
        "columns",
        List.of(Map.of("name", "host", "path", "../@name"), Map.of("name", "id", "path", "@id")));
    String api = source(def);
    String id =
        JsonPath.read(
            body(
                upload(
                    admin,
                    api + "/sets",
                    "<scan><host name='a'><item id='1'/></host><host name='b'><item id='2'/></host></scan>")),
            "$.result.sys_id");
    String rows = body(get(admin, "/api/v1/import/sets/" + id + "/rows"));
    assertThat((List<String>) JsonPath.read(rows, "$.result.rows[*].data.host"))
        .containsExactly("a", "b");
    problem(
        upload(admin, api + "/sets", "<!DOCTYPE scan><scan/>"),
        HttpStatus.BAD_REQUEST,
        "IMPORT_PARSE_ERROR");
  }

  // ---------------------------------------------------------------- 권한

  @Test
  void onlyUsersWithTheDefinitionRoleCanUpload() {
    User itil = user("itil");
    User nobody = user(null);
    String open = source(csvSource("itil"));
    String closed = source(csvSource(null));

    assertThat(sources(itil.token())).contains(open).doesNotContain(closed);
    assertThat(sources(nobody.token())).doesNotContain(open, closed);
    assertThat(sources(admin)).contains(open, closed);
    // 실행하는 사람에게 정의 테이블의 ACL을 열지 않는다
    assertThat(ids(itil.token(), SOURCE, "api_name=" + open)).isEmpty();

    assertThat(upload(itil.token(), open + "/sets", "a\n1")).hasStatus(HttpStatus.CREATED);
    for (String missing : List.of(closed, "global.none", "x^ORactive=true")) {
      problem(
          upload(itil.token(), missing + "/sets", "a\n1"),
          HttpStatus.NOT_FOUND,
          "IMPORT_SOURCE_NOT_FOUND");
    }
    patch(
        admin, SOURCE, ids(admin, SOURCE, "api_name=" + open).getFirst(), Map.of("active", false));
    problem(
        upload(itil.token(), open + "/sets", "a\n1"),
        HttpStatus.NOT_FOUND,
        "IMPORT_SOURCE_NOT_FOUND");
    assertThat(sources(admin)).doesNotContain(open);
    assertThat(mvc.get().uri("/api/v1/import/sources")).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void importsAreVisibleToTheUploaderAndAdminOnly() {
    User owner = user("itil");
    User peer = user("itil");
    String id =
        JsonPath.read(
            body(upload(owner.token(), source(csvSource("itil")) + "/sets", "a\n1")),
            "$.result.sys_id");

    for (String path : List.of("", "/rows")) {
      assertThat(get(owner.token(), "/api/v1/import/sets/" + id + path)).hasStatusOk();
      assertThat(get(admin, "/api/v1/import/sets/" + id + path)).hasStatusOk();
      for (String token : List.of(peer.token(), other)) {
        problem(
            get(token, "/api/v1/import/sets/" + id + path),
            HttpStatus.NOT_FOUND,
            "IMPORT_SET_NOT_FOUND");
      }
    }
    // Table API: 이력은 자기 것만, 원본 행은 admin만
    assertThat(ids(owner.token(), "sys_import_set", "sys_id=" + id)).containsExactly(id);
    assertThat(ids(peer.token(), "sys_import_set", "sys_id=" + id)).isEmpty();
    assertThat(ids(owner.token(), "sys_import_row", "import_set=" + id)).isEmpty();
    String row = ids(admin, "sys_import_row", "import_set=" + id).getFirst();
    // 아무도 직접 쓰지 못한다
    for (String path : List.of("sys_import_set/" + id, "sys_import_row/" + row)) {
      assertThat(call(admin, "PATCH", "/api/v1/table/" + path, Map.of("state", "done")))
          .hasStatus(HttpStatus.FORBIDDEN);
      assertThat(call(admin, "DELETE", "/api/v1/table/" + path, null))
          .hasStatus(HttpStatus.FORBIDDEN);
    }
  }

  @Test
  void definitionsAreEditedByAdminsAndScriptAdmins() {
    User script = user("script_admin");
    Map<String, Object> def = csvSource(null);
    String source = create(script.token(), SOURCE, def);
    create(script.token(), MAP, map(source, newTable(admin)));
    assertThat(call(user("itil").token(), "POST", "/api/v1/table/" + SOURCE, csvSource(null)))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  // ---------------------------------------------------------------- 저장 검사

  @Test
  void sourceDefinitionsAreValidated() {
    invalid(SOURCE, with(csvSource(null), "api_name", "x_app.scan"), "api_name");
    invalid(SOURCE, with(csvSource(null), "api_name", "global.Scan"), "api_name");
    invalid(SOURCE, with(csvSource(null), "columns", Map.of("a", 1)), "columns");
    invalid(
        SOURCE,
        with(csvSource(null), "columns", List.of(Map.of("name", "a"), Map.of("name", "a"))),
        "columns");
    Map<String, Object> split =
        with(csvSource(null), "columns", List.of(Map.of("name", "a", "path", "A")));
    invalid(SOURCE, with(split, "split_column", "A"), "split_column");

    Map<String, Object> xml = with(csvSource(null), "format", "xml");
    xml.put("columns", List.of(Map.of("name", "h", "path", "../@name")));
    invalid(SOURCE, xml, "row_path");
    invalid(SOURCE, with(xml, "row_path", "//item"), "row_path");
    // 최상위 요소보다 위로 올라가는 경로
    invalid(SOURCE, with(xml, "row_path", "/item"), "columns");
    create(admin, SOURCE, with(xml, "row_path", "/a/item"));
    invalid(SOURCE, with(csvSource(null), "format", "json"), "columns");

    String id = create(admin, SOURCE, csvSource(null));
    MvcTestResult renamed =
        call(
            admin,
            "PATCH",
            "/api/v1/table/" + SOURCE + "/" + id,
            Map.of("api_name", "global.renamed_" + suffix()));
    assertThat(renamed).hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void systemTablesAndProtectedFieldsCannotBeTargets() {
    String source = create(admin, SOURCE, csvSource(null));
    for (String table :
        List.of("sys_user", "sys_user_has_role", "sys_script", "sysevent", "no_such_table")) {
      invalid(MAP, map(source, table), "target_table");
    }
    String table = newTable(admin);
    invalid(MAP, with(map(source, table), "match_filter", "nope=1"), "match_filter");
    String map = create(admin, MAP, with(map(source, table), "match_filter", "title=x^ORnote=1"));

    for (String field : List.of("sys_id", "sys_created_by", "secret", "locked", "nope")) {
      invalid(ENTRY, entry(map, field), "target_field");
    }
    invalid(ENTRY, with(entry(map, "title"), "value_from", "constant"), "constant_value");
    invalid(ENTRY, with(entry(map, "title"), "value_map", List.of("a")), "value_map");
    invalid(ENTRY, with(entry(map, "title"), "date_format", "{"), "date_format");
    invalid(ENTRY, with(entry(map, "title"), "time_zone", "Mars/One"), "time_zone");
    invalid(ENTRY, with(entry(map, "title"), "reference_field", "user_name"), "reference_field");
    invalid(
        ENTRY, with(entry(map, "owner"), "reference_field", "password_hash"), "reference_field");
    create(admin, ENTRY, with(entry(map, "owner"), "reference_field", "user_name"));
    create(admin, ENTRY, with(entry(map, "title"), "value_map", Map.of("4", "CRITICAL")));
    // 한 맵에서 같은 필드는 한 번만
    assertThat(call(admin, "POST", "/api/v1/table/" + ENTRY, entry(map, "title")))
        .hasStatus(HttpStatus.BAD_REQUEST);

    // 대상 테이블을 바꿔 매핑의 검사를 피할 수 없다
    MvcTestResult moved =
        call(
            admin,
            "PATCH",
            "/api/v1/table/" + MAP + "/" + map,
            Map.of("target_table", newTable(admin, false), "match_filter", ""));
    assertThat(moved).as(body(moved)).hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void scriptSyntaxIsCheckedWithTheImportArguments() {
    String source = create(admin, SOURCE, csvSource(null));
    String table = newTable(admin);
    Map<String, Object> bad = with(map(source, table), "before_script", "if (");
    assertThat(call(admin, "POST", "/api/v1/table/" + MAP, bad))
        .hasStatus(HttpStatus.UNPROCESSABLE_CONTENT);
    String map =
        create(
            admin,
            MAP,
            with(
                map(source, table),
                "before_script",
                "if (row.risk === '0') { transform.skip('x'); return; }"));
    Map<String, Object> entry = with(entry(map, "title"), "value_from", "script");
    create(admin, ENTRY, with(entry, "script", "return row.host + '!';"));
  }

  @Test
  void deletingADefinitionRemovesItsMapsUnlessItWasUsed() {
    String source = create(admin, SOURCE, csvSource(null));
    String map = create(admin, MAP, map(source, newTable(admin)));
    create(admin, ENTRY, entry(map, "title"));
    assertThat(call(admin, "DELETE", "/api/v1/table/" + SOURCE + "/" + source, null))
        .hasStatus(HttpStatus.NO_CONTENT);
    assertThat(ids(admin, MAP, "source=" + source)).isEmpty();
    assertThat(ids(admin, ENTRY, "map=" + map)).isEmpty();

    String used = source(csvSource(null));
    assertThat(upload(admin, used + "/sets", "a\n1")).hasStatus(HttpStatus.CREATED);
    problem(
        call(
            admin,
            "DELETE",
            "/api/v1/table/" + SOURCE + "/" + ids(admin, SOURCE, "api_name=" + used).getFirst(),
            null),
        HttpStatus.CONFLICT,
        "IMPORT_SOURCE_IN_USE");
  }

  // ---------------------------------------------------------------- 연계 토큰

  @Test
  void integrationTokensUploadAndReadResults() {
    String token = integration("itil");
    String api = source(csvSource("itil"));
    assertThat(sources(token)).contains(api);
    // curl --data-binary의 기본 Content-Type이어도 본문과 쿼리를 모두 읽는다
    MvcTestResult r =
        mvc.post()
            .uri("/api/v1/import/sources/" + api + "/sets?file_name=ci.csv")
            .header("Authorization", token)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .content("a\n1")
            .exchange();
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    assertThat((String) JsonPath.read(body(r), "$.result.file_name")).isEqualTo("ci.csv");
    String id = JsonPath.read(body(r), "$.result.sys_id");
    assertThat(get(token, "/api/v1/import/sets/" + id + "/rows")).hasStatusOk();

    // 맵의 대상 중 하나라도 연계에 닫혀 있으면 거부. UI 사용자는 그대로
    String table = newTable(admin);
    create(admin, MAP, map(ids(admin, SOURCE, "api_name=" + api).getFirst(), table));
    assertThat(upload(token, api + "/sets", "a\n1")).hasStatus(HttpStatus.CREATED);
    patch(
        admin,
        "sys_db_object",
        ids(admin, "sys_db_object", "name=" + table).getFirst(),
        Map.of("ws_access", false));
    problem(upload(token, api + "/sets", "a\n1"), HttpStatus.FORBIDDEN, "WS_ACCESS_DENIED");
    assertThat(upload(admin, api + "/sets", "a\n1")).hasStatus(HttpStatus.CREATED);
  }

  // ---------------------------------------------------------------- 이관

  @Test
  void definitionsAreCapturedAndMovedButImportsAreNot() {
    String set = create(admin, "sys_update_set", Map.of("name", "Import " + suffix()));
    assertThat(call(admin, "PUT", "/api/v1/updateset/current", Map.of("sysId", set))).hasStatusOk();
    String api = source(csvSource("itil"));
    // 두 테넌트에 모두 있는 업무 테이블
    String map = create(admin, MAP, map(ids(admin, SOURCE, "api_name=" + api).getFirst(), "task"));
    create(admin, ENTRY, entry(map, "short_description"));
    assertThat(upload(admin, api + "/sets", "a\n1")).hasStatus(HttpStatus.CREATED);

    List<String> captured =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql("SELECT table_name FROM sys_update_entry WHERE update_set = ?")
                    .param(UUID.fromString(set))
                    .query(String.class)
                    .list());
    assertThat(captured).containsExactlyInAnyOrder(SOURCE, MAP, ENTRY);

    assertThat(call(admin, "POST", "/api/v1/updateset/" + set + "/complete", null)).hasStatusOk();
    String document = body(get(admin, "/api/v1/updateset/" + set + "/export"));
    MvcTestResult imported =
        mvc.post()
            .uri("/api/v1/updateset/import")
            .header("Authorization", other)
            .contentType(MediaType.APPLICATION_JSON)
            .content(document)
            .exchange();
    assertThat(imported).as(body(imported)).hasStatus(HttpStatus.CREATED);
    String remote = "/api/v1/updateset/remote/" + JsonPath.read(body(imported), "$.result.sysId");
    MvcTestResult preview = call(other, "POST", remote + "/preview", null);
    assertThat((List<?>) JsonPath.read(body(preview), "$.result.problems")).isEmpty();
    MvcTestResult commit = call(other, "POST", remote + "/commit", null);
    assertThat(commit).as(body(commit)).hasStatusOk();
    assertThat(ids(other, ENTRY, "map=" + map)).hasSize(1);
    assertThat(upload(other, api + "/sets", "a\n1")).hasStatus(HttpStatus.CREATED);
  }

  // ---------------------------------------------------------------- 도우미

  private static Map<String, Object> csvSource(String roles) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", "Scan " + suffix());
    v.put("format", "csv");
    v.put("api_name", "global.scan_" + suffix());
    if (roles != null) {
      v.put("roles", roles);
    }
    return v;
  }

  /** 정의를 만들고 api_name을 돌려준다 */
  private String source(Map<String, Object> values) {
    Map<String, Object> v = csvSource(null);
    v.putAll(values);
    create(admin, SOURCE, v);
    return (String) v.get("api_name");
  }

  private static Map<String, Object> map(String source, String table) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", "Map " + suffix());
    v.put("source", source);
    v.put("target_table", table);
    return v;
  }

  private static Map<String, Object> entry(String map, String field) {
    Map<String, Object> v = new HashMap<>();
    v.put("map", map);
    v.put("target_field", field);
    v.put("source_column", "host");
    return v;
  }

  private static Map<String, Object> with(Map<String, Object> base, String key, Object value) {
    Map<String, Object> v = new HashMap<>(base);
    v.put(key, value);
    return v;
  }

  private String newTable(String token) {
    return newTable(token, true);
  }

  /** 업무 테이블. {@code withFields}면 일반·참조·읽기 전용·비밀 필드를 둔다 */
  private String newTable(String token, boolean withFields) {
    String name = "c_imp_" + suffix();
    create(token, "sys_db_object", Map.of("name", name, "label", name));
    if (withFields) {
      field(token, name, "title", "string", Map.of("max_length", 100));
      field(token, name, "note", "integer", Map.of());
      field(token, name, "owner", "reference", Map.of("reference", "sys_user"));
      field(token, name, "locked", "string", Map.of("max_length", 40, "read_only", true));
      field(token, name, "secret", "password", Map.of());
    }
    return name;
  }

  private void field(
      String token, String table, String element, String type, Map<String, Object> extra) {
    Map<String, Object> v = new HashMap<>(extra);
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    create(token, "sys_dictionary", v);
  }

  private User user(String role) {
    String name = "imp_" + suffix();
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    grant(id, role);
    return new User(id, TestLogin.bearer(mvc, DEMO, name, PASSWORD));
  }

  private void grant(String user, String role) {
    if (role != null) {
      String roleId = ids(admin, "sys_user_role", "name=" + role).getFirst();
      create(admin, "sys_user_has_role", Map.of("user", user, "role", roleId));
    }
  }

  private String integration(String role) {
    String name = "impci_" + suffix();
    String user =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "user_type", "integration"));
    grant(user, role);
    String client = create(admin, "sys_oauth_client", Map.of("name", name, "user", user));
    String elevated = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    assertThat(
            call(
                elevated,
                "POST",
                "/api/v1/auth/elevate",
                Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    String secret =
        JsonPath.read(
            body(call(elevated, "POST", "/api/v1/oauth/clients/" + client + "/secret", Map.of())),
            "$.result.client_secret");
    String clientId =
        JsonPath.read(
            body(get(admin, "/api/v1/table/sys_oauth_client/" + client)), "$.result.client_id");
    MvcTestResult token =
        mvc.post()
            .uri("/oauth/token")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("grant_type", "client_credentials")
            .param("client_id", clientId)
            .param("client_secret", secret)
            .exchange();
    return "Bearer " + JsonPath.read(body(token), "$.access_token");
  }

  private List<String> sources(String token) {
    MvcTestResult r = get(token, "/api/v1/import/sources");
    assertThat(r).hasStatusOk();
    return JsonPath.read(body(r), "$.result[*].api_name");
  }

  private MvcTestResult upload(String token, String path, String content) {
    String[] parts = path.split("\\?", 2);
    String uri =
        "/api/v1/import/sources/"
            + java.net.URLEncoder.encode(
                    parts[0].substring(0, parts[0].lastIndexOf('/')), StandardCharsets.UTF_8)
                .replace("+", "%20")
            + "/sets"
            + (parts.length > 1 ? "?" + parts[1] : "");
    return mvc.post()
        .uri(java.net.URI.create(uri))
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .content(content.getBytes(StandardCharsets.UTF_8))
        .exchange();
  }

  private long count(String table) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO), j -> j.sql("SELECT count(*) FROM " + table).query(Long.class).single());
  }

  private long counter() {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql("SELECT coalesce(max(number), 0) FROM sys_number_counter WHERE category = ?")
                .param("sys_import_set")
                .query(Long.class)
                .single());
  }

  private void invalid(String table, Map<String, Object> values, String field) {
    MvcTestResult r = call(admin, "POST", "/api/v1/table/" + table, values);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((List<String>) JsonPath.read(body(r), "$.errors[*].field")).contains(field);
  }

  private static void problem(MvcTestResult r, HttpStatus status, String code) {
    assertThat(r).as(body(r)).hasStatus(status);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo(code);
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = call(token, "POST", "/api/v1/table/" + table, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String token, String table, String id, Map<String, Object> values) {
    MvcTestResult r = call(token, "PATCH", "/api/v1/table/" + table + "/" + id, values);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private List<String> ids(String token, String table, String query) {
    MvcTestResult r =
        mvc.get()
            .uri("/api/v1/table/{t}?query={q}", table, query)
            .header("Authorization", token)
            .exchange();
    return r.getResponse().getStatus() == 403
        ? List.of()
        : JsonPath.read(body(r), "$.result[*].sys_id");
  }

  private MvcTestResult get(String token, String uri) {
    return call(token, "GET", uri, null);
  }

  private MvcTestResult call(String token, String method, String uri, Object payload) {
    var request =
        mvc.method(org.springframework.http.HttpMethod.valueOf(method))
            .uri(uri)
            .header("Authorization", token);
    if (payload != null) {
      request =
          request.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(payload));
    }
    return request.exchange();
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
