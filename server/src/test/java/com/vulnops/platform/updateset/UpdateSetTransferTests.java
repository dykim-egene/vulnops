package com.vulnops.platform.updateset;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.updateset.pkg.PackageApplyResult;
import com.vulnops.platform.updateset.pkg.PackageLoader;
import com.vulnops.platform.updateset.pkg.PackageReader;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.util.LinkedHashMap;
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
import tools.jackson.databind.node.ObjectNode;

/** P-07 §4·§5·§8 인수 조건 (M4): 테넌트 demo(원본) → ustgt(대상) 이관. */
class UpdateSetTransferTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TARGET = "ustgt";
  private static final String TARGET_PASSWORD = "us-target-password-1";
  private static boolean provisioned;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;
  @Autowired PackageLoader packageLoader;
  @Autowired PackageReader packageReader;

  private String src;
  private String tgt;

  @BeforeEach
  void login() {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(TARGET), "Transfer target", TARGET_PASSWORD);
      provisioned = true;
    }
    src = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    tgt = TestLogin.bearer(mvc, TARGET, "admin", TARGET_PASSWORD);
  }

  /** 다른 테스트가 complete 세트에 묶이지 않도록 현재 세트 선택을 지운다 (테스트 정리용 직접 SQL) */
  @AfterEach
  void clearCurrentSet() {
    for (String t : List.of(DEMO, TARGET)) {
      tenantJdbc.inTenant(
          TenantKey.of(t),
          j ->
              j.sql(
                      "DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%' OR name = 'vulnops.current_scope'")
                  .update());
    }
  }

  // ---------------------------------------------------------------- 인수 조건

  @Test
  void tableFieldAndBusinessRuleMoveToTargetAndWorkThroughTableApi() {
    String sfx = suffix();
    String table = "c_tr_" + sfx;
    String set = newCurrentSet(src, "Transfer " + sfx);
    create(src, "sys_db_object", Map.of("name", table, "label", "Transfer"));
    create(src, "sys_dictionary", field(table, "c_note"));
    String br =
        create(
            src,
            "sys_script",
            businessRule(table, "current.setValue('c_note', 'br:' + current.getValue('c_note'));"));

    String remote = transfer(set);
    MvcTestResult preview = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/preview");
    assertThat(preview).hasStatusOk();
    assertThat((List<?>) JsonPath.read(body(preview), "$.result.problems")).isEmpty();

    MvcTestResult commit = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/commit");
    assertThat(commit).hasStatusOk();
    assertThat((String) JsonPath.read(body(commit), "$.result.state")).isEqualTo("committed");

    // 대상: DDL로 테이블 생성, BR 동작, Table API CRUD
    String row = create(tgt, "/api/v1/table/" + table, Map.of("c_note", "x"), true);
    MvcTestResult read = call(tgt, "GET", "/api/v1/table/" + table + "/" + row);
    assertThat((String) JsonPath.read(body(read), "$.result.c_note")).isEqualTo("br:x");
    assertThat(call(tgt, "DELETE", "/api/v1/table/" + table + "/" + row))
        .hasStatus(HttpStatus.NO_CONTENT);

    // 커밋된 엔트리는 대상의 현재 Update Set에 다시 캡처하지 않고, 버전은 Remote 세트를 출처로 남는다
    assertThat(count(TARGET, "SELECT count(*) FROM sys_update_entry WHERE target_sys_id = ?", br))
        .isZero();
    assertThat(
            count(
                TARGET,
                "SELECT count(*) FROM sys_update_version WHERE target_sys_id = ?"
                    + " AND remote_update_set = ?",
                br,
                remote))
        .isEqualTo(1);
  }

  /** 워크플로우와 게시 버전은 서로를 가리킨다. 새로 만드는 이관, 새 버전 이관, Back out이 모두 되어야 한다 */
  @Test
  void publishedWorkflowMovesWithItsVersionAndCanBeBackedOut() {
    String sfx = suffix();
    String table = "c_wf_" + sfx;
    String set1 = newCurrentSet(src, "Workflow " + sfx);
    create(src, "sys_db_object", Map.of("name", table, "label", "Flow"));
    create(src, "sys_dictionary", field(table, "c_note"));
    String wf = create(src, "sys_workflow", Map.of("name", "wf " + sfx, "table_name", table));
    publish(wf, table, "one");
    String v1 = field(src, "sys_workflow", wf, "current_version");
    String remote1 = transfer(set1);
    commitAll(remote1);
    assertThat(field(tgt, "sys_workflow", wf, "current_version")).isEqualTo(v1);
    assertThat(versions(wf, remote1)).isEqualTo(1);

    String set2 = newCurrentSet(src, "Workflow change " + sfx);
    publish(wf, table, "two");
    String v2 = field(src, "sys_workflow", wf, "current_version");
    assertThat(v2).isNotEqualTo(v1);
    String remote2 = transfer(set2);
    commitAll(remote2);
    assertThat(field(tgt, "sys_workflow", wf, "current_version")).isEqualTo(v2);
    assertThat(versions(wf, remote2)).isEqualTo(1);

    // 새 버전을 되돌리면 이전 버전으로, 새로 만든 이관을 되돌리면 워크플로우와 버전이 함께 없어진다
    backout(remote2);
    assertThat(field(tgt, "sys_workflow", wf, "current_version")).isEqualTo(v1);

    String set3 = newCurrentSet(src, "Workflow new " + sfx);
    String other = create(src, "sys_workflow", Map.of("name", "wf2 " + sfx, "table_name", table));
    publish(other, table, "x");
    String remote3 = transfer(set3);
    commitAll(remote3);
    assertThat(field(tgt, "sys_workflow", other, "current_version")).isNotBlank();
    backout(remote3);
    assertThat(count(TARGET, "SELECT count(*) FROM sys_workflow WHERE sys_id = ?", other)).isZero();
    assertThat(count(TARGET, "SELECT count(*) FROM sys_workflow_version WHERE workflow = ?", other))
        .isZero();
  }

  private void backout(String remote) {
    MvcTestResult r = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/backout");
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private long versions(String target, String remote) {
    return count(
        TARGET,
        "SELECT count(*) FROM sys_update_version WHERE target_sys_id = ? AND remote_update_set = ?",
        target,
        remote);
  }

  private void publish(String wf, String table, String value) {
    Map<String, Object> step =
        Map.of(
            "id", "note",
            "type", "action",
            "action", "update_record",
            "inputs", Map.of("values", Map.of("c_note", value)));
    Map<String, Object> definition =
        Map.of(
            "trigger",
            Map.of("type", "manual", "table", table),
            "stages",
            List.of(Map.of("id", "s1", "label", "S1", "steps", List.of(step))));
    MvcTestResult draft =
        call(
            src,
            "PUT",
            "/api/v1/workflow/" + wf + "/draft",
            Map.of("definition", definition, "mod_count", 0));
    assertThat(draft).as(body(draft)).hasStatusOk();
    MvcTestResult published =
        call(src, "POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", value));
    assertThat(published).as(body(published)).hasStatus(HttpStatus.CREATED);
  }

  @Test
  void targetChangedFirstIsReportedAsConflictWarningAndNeedsResolution() {
    String sfx = suffix();
    String set1 = newCurrentSet(src, "Conflict base " + sfx);
    String br = create(src, "sys_script", businessRule("task", "var a = 1;"));
    commitAll(transfer(set1));

    // 대상에서 같은 BR을 먼저 수정
    assertThat(call(tgt, "PATCH", "/api/v1/table/sys_script/" + br, Map.of("script", "var t = 1;")))
        .hasStatusOk();
    // 원본에서 수정 → 이관
    String set2 = newCurrentSet(src, "Conflict change " + sfx);
    assertThat(call(src, "PATCH", "/api/v1/table/sys_script/" + br, Map.of("script", "var b = 2;")))
        .hasStatusOk();
    String remote = transfer(set2);

    MvcTestResult preview = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/preview");
    List<Map<String, Object>> problems = JsonPath.read(body(preview), "$.result.problems");
    assertThat(problems).hasSize(1);
    assertThat(problems.getFirst())
        .containsEntry("type", "warning")
        .containsEntry("code", "TARGET_MODIFIED")
        .containsEntry("targetSysId", br);

    // 해결 전 Commit 불가
    MvcTestResult blocked = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/commit");
    assertThat(blocked).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(blocked), "$.code")).isEqualTo("PROBLEMS_UNRESOLVED");

    String pid = (String) problems.getFirst().get("sysId");
    assertThat(
            call(
                tgt,
                "PATCH",
                "/api/v1/updateset/remote/" + remote + "/problems/" + pid,
                Map.of("resolution", "accept")))
        .hasStatusOk();
    assertThat(call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/commit")).hasStatusOk();
    assertThat(field(tgt, "sys_script", br, "script")).isEqualTo("var b = 2;");
  }

  @Test
  void commitFailureRollsBackEverythingIncludingDdl() {
    String sfx = suffix();
    String table = "c_rb_" + sfx;
    String property = "c.rb." + sfx;
    String set = newCurrentSet(src, "Rollback " + sfx);
    create(src, "sys_db_object", Map.of("name", table, "label", "Rollback"));
    create(src, "sys_dictionary", field(table, "c_note"));
    create(src, "sys_properties", Map.of("name", property, "value", "src"));
    String remote = transfer(set);

    // 대상에 같은 이름의 속성이 이미 있음(다른 sys_id) → 테이블·필드 적용 뒤 속성 insert가 unique 위반
    create(tgt, "sys_properties", Map.of("name", property, "value", "tgt"));
    MvcTestResult preview = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/preview");
    assertThat((List<?>) JsonPath.read(body(preview), "$.result.problems")).isEmpty();

    MvcTestResult commit = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/commit");
    assertThat(commit).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(commit), "$.code")).isEqualTo("COMMIT_FAILED");

    assertThat(count(TARGET, "SELECT count(*) FROM sys_db_object WHERE name = ?", table)).isZero();
    assertThat(
            count(
                TARGET,
                "SELECT count(*) FROM information_schema.tables WHERE table_schema = current_schema()"
                    + " AND table_name = ?",
                table))
        .isZero();
    assertThat(
            count(
                TARGET,
                "SELECT count(*) FROM sys_remote_update_set WHERE sys_id = ? AND state = 'previewed'",
                remote))
        .isEqualTo(1);
  }

  @Test
  void backoutRestoresPreviousStateAndRefusesWhenCreatedTableHasData() {
    String sfx = suffix();
    String property = "c.bo." + sfx;
    String set1 = newCurrentSet(src, "Backout base " + sfx);
    String prop = create(src, "sys_properties", Map.of("name", property, "value", "a"));
    commitAll(transfer(set1));

    String table = "c_bo_" + sfx;
    String set2 = newCurrentSet(src, "Backout change " + sfx);
    assertThat(call(src, "PATCH", "/api/v1/table/sys_properties/" + prop, Map.of("value", "b")))
        .hasStatusOk();
    create(src, "sys_db_object", Map.of("name", table, "label", "Backout"));
    String fieldId = create(src, "sys_dictionary", field(table, "c_note"));
    String remote = transfer(set2);
    commitAll(remote);
    assertThat(field(tgt, "sys_properties", prop, "value")).isEqualTo("b");

    // Commit으로 만든 테이블에 데이터가 있으면 거부
    String row = create(tgt, "/api/v1/table/" + table, Map.of("c_note", "keep"), true);
    MvcTestResult refused = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/backout");
    assertThat(refused).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(refused), "$.code")).isEqualTo("BACKOUT_DATA_EXISTS");
    assertThat(call(tgt, "DELETE", "/api/v1/table/" + table + "/" + row))
        .hasStatus(HttpStatus.NO_CONTENT);

    assertThat(call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/backout")).hasStatusOk();
    assertThat(field(tgt, "sys_properties", prop, "value")).isEqualTo("a");
    assertThat(count(TARGET, "SELECT count(*) FROM sys_db_object WHERE name = ?", table)).isZero();
    assertThat(count(TARGET, "SELECT count(*) FROM sys_dictionary WHERE sys_id = ?", fieldId))
        .isZero();
    assertThat(
            count(
                TARGET,
                "SELECT count(*) FROM sys_remote_update_set WHERE sys_id = ? AND state = 'backed_out'",
                remote))
        .isEqualTo(1);
  }

  @Test
  void backoutIsRefusedWhenRecordChangedAfterCommit() {
    String sfx = suffix();
    String set = newCurrentSet(src, "Superseded " + sfx);
    String prop = create(src, "sys_properties", Map.of("name", "c.sup." + sfx, "value", "a"));
    String remote = transfer(set);
    commitAll(remote);
    assertThat(call(tgt, "PATCH", "/api/v1/table/sys_properties/" + prop, Map.of("value", "z")))
        .hasStatusOk();
    MvcTestResult refused = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/backout");
    assertThat(refused).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(refused), "$.code")).isEqualTo("BACKOUT_SUPERSEDED");
  }

  @Test
  void tamperedPackageCannotBeCommitted() {
    String sfx = suffix();
    String set = newCurrentSet(src, "Tamper " + sfx);
    create(src, "sys_properties", Map.of("name", "c.tamper." + sfx, "value", "a"));
    complete(src, set);
    ObjectNode doc = (ObjectNode) JSON.readTree(body(call(src, "GET", exportUri(set))));
    ((ObjectNode) doc.get("entries").get(0).get("payload")).put("value", "evil");
    String remote = importInto(tgt, JSON.writeValueAsString(doc));

    MvcTestResult preview = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/preview");
    List<Map<String, Object>> problems = JsonPath.read(body(preview), "$.result.problems");
    assertThat(problems).anySatisfy(p -> assertThat(p).containsEntry("code", "CHECKSUM_MISMATCH"));
    String pid =
        (String)
            problems.stream()
                .filter(p -> "CHECKSUM_MISMATCH".equals(p.get("code")))
                .findFirst()
                .orElseThrow()
                .get("sysId");
    assertThat(
            call(
                tgt,
                "PATCH",
                "/api/v1/updateset/remote/" + remote + "/problems/" + pid,
                Map.of("resolution", "skip")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    MvcTestResult commit = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/commit");
    assertThat(commit).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(commit), "$.code")).isEqualTo("COMMIT_BLOCKED");
  }

  @Test
  void batchExportsParentAndChildrenInOnePackage() {
    String sfx = suffix();
    String parent = newCurrentSet(src, "Batch parent " + sfx);
    String p1 = create(src, "sys_properties", Map.of("name", "c.bp." + sfx, "value", "p"));
    Map<String, Object> child = new LinkedHashMap<>();
    child.put("name", "Batch child " + sfx);
    child.put("parent", parent);
    String childId = create(src, "sys_update_set", child);
    setCurrent(src, childId);
    String c1 = create(src, "sys_properties", Map.of("name", "c.bc." + sfx, "value", "c"));
    complete(src, parent);

    // 자식이 완료되지 않았으면 Export 거부
    MvcTestResult refused = call(src, "GET", exportUri(parent));
    assertThat(refused).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(refused), "$.code"))
        .isEqualTo("UPDATE_SET_NOT_COMPLETE");

    complete(src, childId);
    String doc = body(call(src, "GET", exportUri(parent)));
    List<String> ids = JsonPath.read(doc, "$.entries[*].sysId");
    assertThat(ids).contains(p1, c1);
    String remote = importInto(tgt, doc);
    commitAll(remote);
    assertThat(field(tgt, "sys_properties", c1, "value")).isEqualTo("c");
  }

  @Test
  void versionsCanBeListedComparedAndRestored() {
    String sfx = suffix();
    newCurrentSet(src, "Versions " + sfx);
    String prop = create(src, "sys_properties", Map.of("name", "c.ver." + sfx, "value", "v1"));
    for (String v : List.of("v2", "v3")) {
      assertThat(call(src, "PATCH", "/api/v1/table/sys_properties/" + prop, Map.of("value", v)))
          .hasStatusOk();
    }
    String base = "/api/v1/updateset/versions/sys_properties/" + prop;
    MvcTestResult list = call(src, "GET", base);
    List<String> versions = JsonPath.read(body(list), "$.result[*].sysId");
    assertThat(versions).hasSize(3);
    String first = versions.getLast();

    MvcTestResult diff = call(src, "GET", base + "/diff?from=" + first);
    assertThat(body(diff)).contains("\"field\":\"value\"").contains("\"from\":\"v1\"");

    assertThat(call(src, "POST", base + "/restore", Map.of("versionId", first))).hasStatusOk();
    assertThat(field(src, "sys_properties", prop, "value")).isEqualTo("v1");
    // 복원도 현재 Update Set에 캡처된다
    assertThat(count(DEMO, "SELECT count(*) FROM sys_update_version WHERE target_sys_id = ?", prop))
        .isEqualTo(4);
  }

  @Test
  void applicationPackageExportInstallsInAnotherTenant() {
    String sfx = suffix();
    String scopeName = "x_t" + sfx.replace("-", "");
    String scope = create(src, "sys_scope", Map.of("scope", scopeName, "name", "Test app"));
    // 전역 스코프에서 만든 뒤 옮기므로 c_ 접두어 (스코프 전환 생성은 M5)
    String table = "c_app_" + sfx;
    String tableId = create(src, "sys_db_object", Map.of("name", table, "label", "Item"));
    create(src, "sys_dictionary", field(table, "c_note"));
    // 테스트 준비: 테이블을 앱 스코프로 옮긴다 (스코프 전환 UI는 M5)
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j -> {
          j.sql("UPDATE sys_db_object SET sys_scope = ? WHERE sys_id = ?")
              .params(UUID.fromString(scope), UUID.fromString(tableId))
              .update();
          return j.sql("UPDATE sys_dictionary SET sys_scope = ? WHERE name = ?")
              .params(UUID.fromString(scope), table)
              .update();
        });

    MvcTestResult export =
        call(src, "GET", "/api/v1/package/" + scopeName + "/export?version=1.0.0");
    assertThat(export).hasStatusOk();
    String doc = body(export);
    assertThat((String) JsonPath.read(doc, "$.manifest.type")).isEqualTo("application");
    List<String> tables = JsonPath.read(doc, "$.entries[*].table");
    assertThat(tables).contains("sys_scope", "sys_db_object", "sys_dictionary");

    PackageApplyResult result =
        packageLoader.apply(
            TenantKey.of(TARGET), packageReader.read(JSON.readTree(doc), "test export"));
    assertThat(result.status()).isEqualTo(PackageApplyResult.Status.APPLIED);
    assertThat(create(tgt, "/api/v1/table/" + table, Map.of("c_note", "ok"), true)).isNotBlank();
  }

  @Test
  void transferApisAreAdminOnly() {
    String user = "us_itil_" + suffix();
    create(
        src,
        "sys_user",
        Map.of("user_name", user, "password_hash", "itil-password-123", "name", "Itil"));
    String itil = TestLogin.bearer(mvc, DEMO, user, "itil-password-123");
    assertThat(call(itil, "POST", "/api/v1/updateset/import", Map.of("manifest", Map.of())))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(call(itil, "GET", "/api/v1/package/x_any/export?version=1.0.0"))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  // ---------------------------------------------------------------- helpers

  /** 세트 완료 → Export → 대상 Import. Remote 세트 id */
  private String transfer(String set) {
    complete(src, set);
    MvcTestResult export = call(src, "GET", exportUri(set));
    assertThat(export).hasStatusOk();
    return importInto(tgt, body(export));
  }

  private String importInto(String token, String doc) {
    MvcTestResult imported =
        mvc.post()
            .uri("/api/v1/updateset/import")
            .header("Authorization", token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(doc)
            .exchange();
    assertThat(imported).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(imported), "$.result.sysId");
  }

  private void commitAll(String remote) {
    MvcTestResult preview = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/preview");
    assertThat(preview).hasStatusOk();
    List<String> problems = JsonPath.read(body(preview), "$.result.problems[*].sysId");
    for (String pid : problems) {
      assertThat(
              call(
                  tgt,
                  "PATCH",
                  "/api/v1/updateset/remote/" + remote + "/problems/" + pid,
                  Map.of("resolution", "accept")))
          .hasStatusOk();
    }
    MvcTestResult commit = call(tgt, "POST", "/api/v1/updateset/remote/" + remote + "/commit");
    assertThat(commit).hasStatusOk();
  }

  private static String exportUri(String set) {
    return "/api/v1/updateset/" + set + "/export";
  }

  private String newCurrentSet(String token, String name) {
    String id = create(token, "sys_update_set", Map.of("name", name));
    setCurrent(token, id);
    return id;
  }

  private void setCurrent(String token, String id) {
    assertThat(call(token, "PUT", "/api/v1/updateset/current", Map.of("sysId", id))).hasStatusOk();
  }

  private void complete(String token, String set) {
    assertThat(call(token, "POST", "/api/v1/updateset/" + set + "/complete")).hasStatusOk();
  }

  private static Map<String, Object> field(String table, String element) {
    return Map.of(
        "name",
        table,
        "element",
        element,
        "column_label",
        "Note",
        "internal_type",
        "string",
        "max_length",
        100);
  }

  private static Map<String, Object> businessRule(String table, String script) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", "br_" + suffix());
    v.put("collection", table);
    v.put("when", "before");
    v.put("order", 100);
    v.put("action_insert", true);
    v.put("script", script);
    return v;
  }

  private String field(String token, String table, String id, String element) {
    return JsonPath.read(
        body(call(token, "GET", "/api/v1/table/" + table + "/" + id)), "$.result." + element);
  }

  private String create(String token, String table, Map<String, Object> body) {
    return create(token, "/api/v1/table/" + table, body, true);
  }

  private String create(String token, String uri, Map<String, Object> body, boolean expect) {
    MvcTestResult r = call(token, "POST", uri, body);
    if (expect) {
      assertThat(r).hasStatus(HttpStatus.CREATED);
    }
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult call(String token, String method, String uri) {
    return call(token, method, uri, null);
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

  private long count(String tenant, String sql, Object... params) {
    return tenantJdbc.inTenant(
        TenantKey.of(tenant),
        j -> {
          var spec = j.sql(sql);
          for (Object p : params) {
            spec = spec.param(p instanceof String s && isUuid(s) ? UUID.fromString(s) : p);
          }
          return spec.query(Long.class).single();
        });
  }

  private static boolean isUuid(String s) {
    try {
      UUID.fromString(s);
      return s.length() == 36;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
