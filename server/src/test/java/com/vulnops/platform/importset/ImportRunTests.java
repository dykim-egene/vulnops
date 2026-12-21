package com.vulnops.platform.importset;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobUserResolver;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-14 2단계: 변환·실행·취소·오류 행 다시 실행·미리 실행·완료 이벤트·알림 억제·보존 정리. 작업은 테스트가 직접 실행한다 */
@TestPropertySource(properties = "vulnops.jobs.enabled=false")
class ImportRunTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final String PASSWORD = "import-run-password-1";

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired List<JobHandler> handlers;
  @Autowired JobUserResolver users;

  private String admin;
  private String table;
  private String source;
  private String api;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_imp_" + suffix();
    create("sys_db_object", Map.of("name", table, "label", table));
    field("code", "string", Map.of("max_length", 20));
    field("title", "string", Map.of("max_length", 10));
    field("sev", "choice", Map.of("max_length", 20));
    field("owner", "reference", Map.of("reference", "sys_user"));
    field("due", "glide_date_time", Map.of());
    field("day", "glide_date", Map.of());
    field("score", "integer", Map.of());
    for (String v : List.of("high", "low")) {
      create("sys_choice", Map.of("name", table, "element", "sev", "value", v, "label", v));
    }
    api = "global.run_" + suffix();
    source =
        create(
            "sys_import_source",
            Map.of("name", "Run " + suffix(), "format", "csv", "api_name", api));
  }

  // ---------------------------------------------------------------- 변환

  @Test
  void insertsUpdatesAndLeavesUnchangedByMatchKey() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code", "match_key", true));
    entry(map, "title", Map.of("source_column", "title"));
    create(table, Map.of("code", "A", "title", "old"));
    create(table, Map.of("code", "B", "title", "same"));

    String set = upload("code,title\nA,new\nB,same\nC,added\n,blank");
    assertThat(run(set)).hasStatus(HttpStatus.ACCEPTED);
    runJobs();

    MvcTestResult r = get("/api/v1/import/sets/" + set);
    assertThat(field(r, "state")).isEqualTo("completed_with_errors");
    assertThat((Integer) JsonPath.read(body(r), "$.result.inserted")).isEqualTo(1);
    assertThat((Integer) JsonPath.read(body(r), "$.result.updated")).isEqualTo(1);
    assertThat((Integer) JsonPath.read(body(r), "$.result.unchanged")).isEqualTo(1);
    assertThat((Integer) JsonPath.read(body(r), "$.result.errors")).isEqualTo(1);
    assertThat(values(table, "title", "code=A")).containsExactly("new");
    assertThat(values(table, "title", "code=C")).containsExactly("added");

    List<Map<String, Object>> rows = rows(set);
    assertThat(rows)
        .extracting(m -> m.get("state"))
        .containsExactly("done", "done", "done", "error");
    assertThat(JsonPath.<String>read(JSON.writeValueAsString(rows.get(2)), "$.results[0].action"))
        .isEqualTo("insert");
    assertThat((String) rows.get(3).get("error")).contains("code");
    // 완료 이벤트: parm1 상태, parm2 오류 행 수
    assertThat(
            sql(
                "SELECT parm1 || '/' || parm2 FROM sysevent WHERE name = 'import.completed'"
                    + " AND document::text = '"
                    + set
                    + "'"))
        .containsExactly("completed_with_errors/1");
  }

  @Test
  void convertsReferencesChoicesDatesAndValueMaps() {
    String owner = create("sys_user", Map.of("user_name", "own_" + suffix(), "name", "Owner"));
    String ownerName = values("sys_user", "user_name", "sys_id=" + owner).getFirst();
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code", "match_key", true));
    entry(map, "owner", Map.of("source_column", "owner", "reference_field", "user_name"));
    entry(map, "sev", Map.of("source_column", "sev", "value_map", Map.of("Severe", "high")));
    entry(
        map,
        "due",
        Map.of(
            "source_column", "due", "date_format", "yyyy.MM.dd HH:mm", "time_zone", "Asia/Seoul"));
    entry(map, "day", Map.of("source_column", "day"));
    entry(map, "title", Map.of("source_column", "title", "truncate", true));
    entry(map, "score", Map.of("source_column", "score", "on_invalid", "ignore"));

    String set =
        upload(
            "code,owner,sev,due,day,title,score\n"
                + "A,"
                + ownerName
                + ",LOW,2026.01.02 09:30,2026-03-04,0123456789ABC,x\n"
                + "B,,Severe,,,,7\n"
                + "C,nobody,low,,,,\n"
                + "D,,Medium,,,,\n");
    run(set);
    runJobs();

    assertThat(values(table, "owner", "code=A")).containsExactly(owner);
    assertThat(values(table, "sev", "code=A")).containsExactly("low");
    assertThat(values(table, "due", "code=A").getFirst()).startsWith("2026-01-02T00:30");
    assertThat(values(table, "day", "code=A")).containsExactly("2026-03-04");
    assertThat(values(table, "title", "code=A")).containsExactly("0123456789");
    assertThat(values(table, "score", "code=A")).containsExactly("");
    assertThat(values(table, "sev", "code=B")).containsExactly("high");
    assertThat(values(table, "score", "code=B")).containsExactly("7");
    // 찾지 못한 참조, 선택 목록에 없는 값은 행 오류
    List<Map<String, Object>> rows = rows(set);
    assertThat(rows)
        .extracting(m -> m.get("state"))
        .containsExactly("done", "done", "error", "error");
    assertThat((String) rows.get(2).get("error")).contains("nobody", "owner");
    assertThat((String) rows.get(3).get("error")).contains("Medium", "sev");
  }

  @Test
  void twoMatchesAndTooLongValuesAreRowErrors() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code", "match_key", true));
    entry(map, "title", Map.of("source_column", "title"));
    create(table, Map.of("code", "DUP"));
    create(table, Map.of("code", "DUP"));

    String set = upload("code,title\nDUP,x\nN,0123456789ABC");
    run(set);
    runJobs();

    List<Map<String, Object>> rows = rows(set);
    assertThat(rows).extracting(m -> m.get("state")).containsExactly("error", "error");
    assertThat((String) rows.get(0).get("error")).contains(table);
    assertThat((String) rows.get(1).get("error")).contains("title", "10");
    assertThat(values(table, "code", "code=N")).isEmpty();
  }

  @Test
  void laterMapReferencesRecordOfEarlierMapAndFailureRollsBackTheRow() {
    String parent = "c_imp_" + suffix();
    create("sys_db_object", Map.of("name", parent, "label", parent));
    createField(parent, "name", "string", Map.of("max_length", 40, "display", true));
    field("parent", "reference", Map.of("reference", parent));

    String first = map(parent, Map.of("order", 10));
    entry(first, "name", Map.of("source_column", "host", "match_key", true));
    String second = map(table, Map.of("order", 20));
    entry(second, "code", Map.of("source_column", "code", "match_key", true));
    entry(second, "parent", Map.of("source_column", "host"));
    entry(second, "sev", Map.of("source_column", "sev"));

    String set = upload("host,code,sev\nweb-1,A,high\nweb-2,B,wrong\nweb-1,C,low");
    run(set);
    runJobs();

    String web1 = values(parent, "sys_id", "name=web-1").getFirst();
    assertThat(values(table, "parent", "code=A")).containsExactly(web1);
    assertThat(values(table, "parent", "code=C")).containsExactly(web1);
    // 두 번째 맵이 실패한 행은 첫 번째 맵의 레코드도 남기지 않는다
    assertThat(values(parent, "sys_id", "name=web-2")).isEmpty();
    MvcTestResult r = get("/api/v1/import/sets/" + set);
    assertThat((Integer) JsonPath.read(body(r), "$.result.inserted")).isEqualTo(3);
    assertThat((Integer) JsonPath.read(body(r), "$.result.unchanged")).isEqualTo(1);
  }

  @Test
  void scriptsChangeTargetSkipAndStopRows() {
    String map =
        map(
            table,
            Map.of(
                "before_script",
                "if (row.code === 'S') transform.skip('skip map');\n"
                    + "if (row.code === 'R') transform.skipRow('skip row');\n"
                    + "if (row.code === 'E') transform.error('bad ' + row.code);\n"
                    + "if (action === 'insert') target.setValue('title', 'new ' + row.code);"));
    entry(map, "code", Map.of("source_column", "code", "match_key", true));
    entry(map, "score", Map.of("value_from", "script", "script", "return Number(row.n) * 2;"));

    String set = upload("code,n\nA,2\nS,1\nR,1\nE,1");
    run(set);
    runJobs();

    assertThat(values(table, "title", "code=A")).containsExactly("new A");
    assertThat(values(table, "score", "code=A")).containsExactly("4");
    assertThat(values(table, "code", "code=S^ORcode=R^ORcode=E")).isEmpty();
    List<Map<String, Object>> rows = rows(set);
    assertThat(rows)
        .extracting(m -> m.get("state"))
        .containsExactly("done", "done", "skipped", "error");
    assertThat((String) rows.get(3).get("error")).contains("bad E");
    MvcTestResult r = get("/api/v1/import/sets/" + set);
    assertThat((Integer) JsonPath.read(body(r), "$.result.skipped")).isEqualTo(1);
  }

  @Test
  void importScriptsCannotCallOutbound() {
    String map = map(table, Map.of());
    entry(map, "title", Map.of("source_column", "code"));
    entry(
        map,
        "code",
        Map.of(
            "value_from",
            "script",
            "script",
            "return new RestMessage('global.nothing', 'get').execute().getErrorCode();"));

    String set = upload("code\nA");
    run(set);
    runJobs();

    assertThat(values(table, "code", "title=A"))
        .as(rows(set).toString())
        .containsExactly("NOT_ALLOWED");
  }

  @Test
  void rowsAreSavedWithTheUploadersPermissions() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));
    String name = "imprun_" + suffix();
    String user =
        create("sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    String role = values("sys_user_role", "sys_id", "name=itil").getFirst();
    create("sys_user_has_role", Map.of("user", user, "role", role));
    call(admin, "PATCH", "/api/v1/table/sys_import_source/" + source, Map.of("roles", "itil"));
    String token = TestLogin.bearer(mvc, DEMO, name, PASSWORD);

    String set = upload(token, "code\nA");
    assertThat(call(token, "POST", "/api/v1/import/sets/" + set + "/run", null))
        .hasStatus(HttpStatus.ACCEPTED);
    runJobs();

    // itil은 이 테이블에 쓸 수 없다: 행 오류이고 권한이 올라가지 않는다
    assertThat(rows(set)).extracting(m -> m.get("state")).containsExactly("error");
    assertThat(values(table, "code", "code=A")).isEmpty();
    // 관리자가 실행해도 올린 사람의 권한으로 저장한다
    String theirs = upload(token, "code\nC");
    assertThat(run(theirs)).hasStatus(HttpStatus.ACCEPTED);
    runJobs();
    assertThat(rows(theirs)).extracting(m -> m.get("state")).containsExactly("error");
    assertThat(values(table, "code", "code=C")).isEmpty();
    // 다른 사람의 가져오기는 실행할 수 없다
    String mine = upload("code\nB");
    assertThat(call(token, "POST", "/api/v1/import/sets/" + mine + "/run", null))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void sameFileTwiceCreatesNothingAndLeavesNoAudit() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code", "match_key", true));
    entry(map, "title", Map.of("source_column", "title"));
    String file = "code,title\nA,one\nB,two";
    run(upload(file));
    runJobs();
    long audits = audits();

    String again = upload(file);
    run(again);
    runJobs();
    MvcTestResult r = get("/api/v1/import/sets/" + again);
    assertThat((Integer) JsonPath.read(body(r), "$.result.inserted")).isZero();
    assertThat((Integer) JsonPath.read(body(r), "$.result.unchanged")).isEqualTo(2);
    assertThat(audits()).isEqualTo(audits);
  }

  @Test
  void applyOnAndOnEmptyRules() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code", "match_key", true));
    entry(map, "title", Map.of("source_column", "title", "apply_on", "insert"));
    entry(map, "score", Map.of("source_column", "score", "on_empty", "clear"));
    entry(map, "sev", Map.of("source_column", "sev"));
    entry(map, "day", Map.of("source_column", "day", "on_empty", "error"));
    create(table, Map.of("code", "A", "title", "keep", "score", 5, "sev", "high"));

    String set =
        upload(
            "code,title,score,sev,day\nA,changed,,,2026-01-01\nB,new,3,low,2026-01-01\nC,x,1,low,");
    run(set);
    runJobs();

    // apply_on=insert: 갱신에서는 쓰지 않는다. on_empty=clear는 비우고, ignore(기본)는 기존 값을 둔다
    assertThat(values(table, "title", "code=A")).containsExactly("keep");
    assertThat(values(table, "score", "code=A")).containsExactly("");
    assertThat(values(table, "sev", "code=A")).containsExactly("high");
    assertThat(values(table, "title", "code=B")).containsExactly("new");
    List<Map<String, Object>> rows = rows(set);
    assertThat(rows).extracting(m -> m.get("state")).containsExactly("done", "done", "error");
    assertThat((String) rows.get(2).get("error")).contains("day");
  }

  @Test
  void businessRuleAbortFailsOnlyItsRow() {
    create(
        "sys_script",
        Map.of(
            "name",
            "abort " + suffix(),
            "collection",
            table,
            "when",
            "before",
            "action_insert",
            true,
            "script",
            "if (current.getValue('code') == 'X') { gs.addErrorMessage('X is not allowed');"
                + " current.setAbortAction(true); }"));
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));

    String set = upload("code\nA\nX\nB");
    run(set);
    runJobs();

    List<Map<String, Object>> rows = rows(set);
    assertThat(rows).extracting(m -> m.get("state")).containsExactly("done", "error", "done");
    assertThat((String) rows.get(1).get("error")).contains("X is not allowed");
    assertThat(values(table, "code", "ORDERBYcode")).containsExactly("A", "B");
  }

  @Test
  void aBatchRunAgainAfterLosingItsLeaseCreatesNoDuplicates() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));
    String set = upload("code\nA\nB");
    run(set);

    // 작업 트랜잭션이 커밋되지 못한 경우 (임대 만료·서버 종료): 저장·행 상태가 함께 되돌아간다
    Map<String, Object> job =
        tenantJdbc
            .inTenant(
                TENANT,
                j ->
                    j.sql(
                            "SELECT sys_id, payload::text AS payload, run_user FROM sys_job"
                                + " WHERE state = 'ready' AND type = ? AND payload ->> 'set' = ?")
                        .param(ImportBatchJob.TYPE)
                        .param(set)
                        .query()
                        .listOfRows())
            .getFirst();
    RecordContext ctx = users.byId(TENANT, (UUID) job.get("run_user"));
    tenantJdbc.inRolledBackTransaction(
        TENANT,
        j -> {
          handler(ImportBatchJob.TYPE)
              .run(
                  ctx,
                  job(
                      (UUID) job.get("sys_id"),
                      ImportBatchJob.TYPE,
                      (String) job.get("payload"),
                      ctx));
          return null;
        });
    assertThat(values(table, "code", "ORDERBYcode")).isEmpty();

    runJobs();
    assertThat(values(table, "code", "ORDERBYcode")).containsExactly("A", "B");
    assertThat(field(get("/api/v1/import/sets/" + set), "state")).isEqualTo("completed");
    assertThat(
            sql("SELECT DISTINCT group_key FROM sys_job WHERE payload ->> 'set' = '" + set + "'"))
        .containsExactly(ImportBatchJob.GROUP);
  }

  @Test
  void integrationTokensRunImportsUnlessATargetIsClosed() {
    String token = integration();
    call(admin, "PATCH", "/api/v1/table/sys_import_source/" + source, Map.of("roles", "itil"));
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));
    String first = upload(token, "code\nA");
    String second = upload(token, "code\nB");
    assertThat(call(token, "POST", "/api/v1/import/sets/" + first + "/run", null))
        .hasStatus(HttpStatus.ACCEPTED);

    String object = values("sys_db_object", "sys_id", "name=" + table).getFirst();
    call(admin, "PATCH", "/api/v1/table/sys_db_object/" + object, Map.of("ws_access", false));
    MvcTestResult r = call(token, "POST", "/api/v1/import/sets/" + second + "/run", null);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(403);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("WS_ACCESS_DENIED");
    assertThat(
            call(token, "POST", "/api/v1/import/sets/" + second + "/preview", Map.of())
                .getResponse()
                .getStatus())
        .isEqualTo(403);
  }

  // ---------------------------------------------------------------- 실행 상태

  @Test
  void stateRulesRerunOfErrorsAndCancel() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code", "match_key", true));
    entry(map, "sev", Map.of("source_column", "sev"));

    StringBuilder csv = new StringBuilder("code,sev\n");
    for (int i = 0; i < 120; i++) {
      csv.append("R").append(i).append(i == 3 ? ",bad\n" : ",low\n");
    }
    String set = upload(csv.toString());
    problem(call(admin, "POST", "/api/v1/import/sets/" + set + "/run", Map.of("only", "error")));
    assertThat(run(set)).hasStatus(HttpStatus.ACCEPTED);
    assertThat(field(get("/api/v1/import/sets/" + set), "state")).isEqualTo("queued");
    problem(run(set));
    assertThat(jobCount(set)).isEqualTo(3);

    // 첫 묶음 뒤 취소: 남은 묶음은 아무것도 하지 않는다
    runJob();
    assertThat(field(get("/api/v1/import/sets/" + set), "state")).isEqualTo("running");
    assertThat(call(admin, "POST", "/api/v1/import/sets/" + set + "/cancel", null)).hasStatusOk();
    runJobs();
    assertThat(field(get("/api/v1/import/sets/" + set), "state")).isEqualTo("cancelled");
    assertThat(values(table, "code", "ORDERBYcode")).hasSize(49);

    // 취소한 가져오기를 실행하면 남은 행만 이어서 처리한다
    run(set);
    assertThat(jobCount(set)).isEqualTo(2);
    runJobs();
    MvcTestResult done = get("/api/v1/import/sets/" + set);
    assertThat(field(done, "state")).isEqualTo("completed_with_errors");
    assertThat((Integer) JsonPath.read(body(done), "$.result.inserted")).isEqualTo(119);
    assertThat((Integer) JsonPath.read(body(done), "$.result.errors")).isEqualTo(1);

    // 오류 행만 다시: 선택 값을 추가하고 다시 실행
    create("sys_choice", Map.of("name", table, "element", "sev", "value", "bad", "label", "bad"));
    assertThat(call(admin, "POST", "/api/v1/import/sets/" + set + "/run", Map.of("only", "error")))
        .hasStatus(HttpStatus.ACCEPTED);
    assertThat(jobCount(set)).isEqualTo(1);
    runJobs();
    done = get("/api/v1/import/sets/" + set);
    assertThat(field(done, "state")).isEqualTo("completed");
    assertThat((Integer) JsonPath.read(body(done), "$.result.inserted")).isEqualTo(120);
    assertThat((Integer) JsonPath.read(body(done), "$.result.errors")).isZero();
    assertThat(
            sql(
                "SELECT parm1 FROM sysevent WHERE name = 'import.completed' AND document::text = '"
                    + set
                    + "' ORDER BY sys_created_on"))
        .containsExactly("cancelled", "completed_with_errors", "completed");
  }

  @Test
  void uploadWithRunQueuesTheImportAndUnfinishedImportsFail() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));
    MvcTestResult r = uploadRaw(admin, "?run=true", "code\nA");
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    String set = JsonPath.read(body(r), "$.result.sys_id");
    assertThat(field(r, "state")).isEqualTo("queued");

    // 작업이 사라졌는데 실행 중이면 실패로 둔다 (마지막 묶음 실패, 서버 종료 뒤 정리)
    tenantJdbc.inTenant(
        TENANT,
        j -> j.sql("UPDATE sys_job SET state = 'failed' WHERE type = 'import.batch'").update());
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          handler(ImportBatchJob.TYPE).reconcile(j);
          return null;
        });
    assertThat(field(get("/api/v1/import/sets/" + set), "state")).isEqualTo("failed");
    assertThat(run(set)).hasStatus(HttpStatus.CONFLICT);
    assertThat(call(admin, "POST", "/api/v1/import/sets/" + set + "/run", Map.of("only", "error")))
        .hasStatus(HttpStatus.ACCEPTED);
    runJobs();
    assertThat(field(get("/api/v1/import/sets/" + set), "state")).isEqualTo("completed");
  }

  @Test
  void mapsAreCheckedAgainWhenRunning() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));
    String set = upload("code\nA");
    call(admin, "PATCH", "/api/v1/table/sys_transform_map/" + map, Map.of("active", false));
    MvcTestResult r = run(set);
    assertThat(r).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("IMPORT_DEFINITION_INVALID");
  }

  @Test
  void sampleReadsColumnsWithoutStoringAndPendingRowsShowProgress() {
    long sets = Long.parseLong(sql("SELECT count(*)::text FROM sys_import_set").getFirst());
    MvcTestResult r =
        mvc.post()
            .uri("/api/v1/import/definitions/" + source + "/sample")
            .header("Authorization", admin)
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .content("code,title\nA,one\nB,\"x\ny\"\nC".getBytes(StandardCharsets.UTF_8))
            .exchange();
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat((List<String>) JsonPath.read(body(r), "$.result.columns"))
        .containsExactly("code", "title");
    assertThat((String) JsonPath.read(body(r), "$.result.rows[1].title")).isEqualTo("x\ny");
    assertThat((Integer) JsonPath.read(body(r), "$.result.total_rows")).isEqualTo(3);
    assertThat((Integer) JsonPath.read(body(r), "$.result.errors[0].row_number")).isEqualTo(3);
    assertThat(sql("SELECT count(*)::text FROM sys_import_set"))
        .containsExactly(String.valueOf(sets));

    // 정의를 고칠 수 없는 사용자는 정의가 없는 것과 같다
    String name = "impsample_" + suffix();
    String user =
        create("sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    String role = values("sys_user_role", "sys_id", "name=itil").getFirst();
    create("sys_user_has_role", Map.of("user", user, "role", role));
    MvcTestResult denied =
        mvc.post()
            .uri("/api/v1/import/definitions/" + source + "/sample")
            .header("Authorization", TestLogin.bearer(mvc, DEMO, name, PASSWORD))
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .content("a\n1".getBytes(StandardCharsets.UTF_8))
            .exchange();
    assertThat(denied.getResponse().getStatus()).isEqualTo(404);

    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));
    String set = upload("code\nA\nB");
    assertThat(
            (Integer)
                JsonPath.read(body(get("/api/v1/import/sets/" + set)), "$.result.pending_rows"))
        .isEqualTo(2);
    run(set);
    runJobs();
    assertThat(
            (Integer)
                JsonPath.read(body(get("/api/v1/import/sets/" + set)), "$.result.pending_rows"))
        .isZero();
  }

  // ---------------------------------------------------------------- 미리 실행·알림·보존

  @Test
  void previewShowsChangesAndLeavesNothing() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code", "match_key", true));
    entry(map, "title", Map.of("source_column", "title"));
    create(table, Map.of("code", "A", "title", "old"));
    String set = upload("code,title\nA,new\nB,x\nC,0123456789ABC");
    long numbers = counter();
    long jobs = Long.parseLong(sql("SELECT count(*)::text FROM sys_job").getFirst());
    long events = Long.parseLong(sql("SELECT count(*)::text FROM sysevent").getFirst());
    long audits = audits();

    MvcTestResult r = call(admin, "POST", "/api/v1/import/sets/" + set + "/preview", Map.of());
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat((List<String>) JsonPath.read(body(r), "$.result.rows[*].state"))
        .containsExactly("done", "done", "error");
    assertThat((String) JsonPath.read(body(r), "$.result.rows[0].maps[0].action"))
        .isEqualTo("update");
    assertThat((String) JsonPath.read(body(r), "$.result.rows[0].maps[0].changes.title.old"))
        .isEqualTo("old");
    assertThat((String) JsonPath.read(body(r), "$.result.rows[0].maps[0].changes.title.new"))
        .isEqualTo("new");
    assertThat((String) JsonPath.read(body(r), "$.result.rows[1].maps[0].action"))
        .isEqualTo("insert");

    MvcTestResult chosen =
        call(admin, "POST", "/api/v1/import/sets/" + set + "/preview", Map.of("rows", List.of(2)));
    assertThat((List<Integer>) JsonPath.read(body(chosen), "$.result.rows[*].sequence"))
        .containsExactly(2);

    assertThat(values(table, "title", "code=A")).containsExactly("old");
    assertThat(values(table, "code", "code=B")).isEmpty();
    assertThat(counter()).isEqualTo(numbers);
    assertThat(sql("SELECT count(*)::text FROM sys_job")).containsExactly(String.valueOf(jobs));
    assertThat(sql("SELECT count(*)::text FROM sysevent")).containsExactly(String.valueOf(events));
    assertThat(audits()).isEqualTo(audits);
    assertThat(rows(set)).extracting(m -> m.get("state")).containsOnly("pending");
    assertThat(field(get("/api/v1/import/sets/" + set), "state")).isEqualTo("loaded");
  }

  @Test
  void recordNotificationsAreNotQueuedForImportedRecords() {
    create(
        "sysevent_email_action",
        Map.of(
            "name",
            "imp " + suffix(),
            "table_name",
            table,
            "send_when",
            "record",
            "action_insert",
            true,
            "recipient_users",
            "admin",
            "send_to_self",
            true,
            "subject",
            "x",
            "body",
            "<p>x</p>"));
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));
    long before = notificationJobs();

    String set = upload("code\nA");
    run(set);
    runJobs();
    assertThat(values(table, "code", "code=A")).hasSize(1);
    assertThat(notificationJobs()).isEqualTo(before);

    create(table, Map.of("code", "manual"));
    assertThat(notificationJobs()).isEqualTo(before + 1);

    // 이벤트 알림은 그대로 (완료 이벤트 → 알림 작업)
    String event =
        create(
            "sysevent_email_action",
            Map.of(
                "name",
                "imp done " + suffix(),
                "table_name",
                "sys_import_set",
                "send_when",
                "event",
                "event_name",
                "import.completed",
                "recipient_fields",
                "requested_by",
                "send_to_self",
                true,
                "subject",
                "done",
                "body",
                "<p>done</p>"));
    String done = upload("code\nB");
    run(done);
    runJobs();
    runJobs("event");
    assertThat(
            sql(
                "SELECT count(*)::text FROM sys_job WHERE type = 'notification' AND payload ->> 'event'"
                    + " IN (SELECT sys_id::text FROM sysevent WHERE document::text = '"
                    + done
                    + "')"))
        .containsExactly("1");
    call(admin, "PATCH", "/api/v1/table/sysevent_email_action/" + event, Map.of("active", false));
  }

  @Test
  void retentionRemovesOldImportsAndTheirRows() {
    String map = map(table, Map.of());
    entry(map, "code", Map.of("source_column", "code"));
    String old = upload("code\nA");
    String unused = upload("code\nB");
    String recent = upload("code\nC");
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                        "UPDATE sys_import_set SET state = 'completed', finished_at = now() - interval '40 days'"
                            + " WHERE sys_id = ?::uuid")
                    .param(old)
                    .update()
                + j.sql(
                        "UPDATE sys_import_set SET sys_created_on = now() - interval '40 days'"
                            + " WHERE sys_id = ?::uuid")
                    .param(unused)
                    .update());

    runHandler("retention_cleanup", "{}");

    assertThat(
            sql(
                "SELECT sys_id::text FROM sys_import_set WHERE sys_id::text IN ('"
                    + old
                    + "','"
                    + unused
                    + "','"
                    + recent
                    + "')"))
        .containsExactly(recent);
    assertThat(
            sql(
                "SELECT count(*)::text FROM sys_import_row WHERE import_set::text IN ('"
                    + old
                    + "','"
                    + unused
                    + "')"))
        .containsExactly("0");
  }

  // ---------------------------------------------------------------- 도우미

  private String map(String target, Map<String, Object> extra) {
    Map<String, Object> v = new HashMap<>(extra);
    v.put("name", "Map " + suffix());
    v.put("source", source);
    v.put("target_table", target);
    return create("sys_transform_map", v);
  }

  private void entry(String map, String field, Map<String, Object> extra) {
    Map<String, Object> v = new HashMap<>(extra);
    v.put("map", map);
    v.put("target_field", field);
    if (v.get("value_map") instanceof Map<?, ?> m) {
      v.put("value_map", JSON.writeValueAsString(m));
    }
    create("sys_transform_entry", v);
  }

  private void field(String element, String type, Map<String, Object> extra) {
    createField(table, element, type, extra);
  }

  private void createField(String t, String element, String type, Map<String, Object> extra) {
    Map<String, Object> v = new HashMap<>(extra);
    v.put("name", t);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    create("sys_dictionary", v);
  }

  private String upload(String content) {
    return upload(admin, content);
  }

  private String upload(String token, String content) {
    MvcTestResult r = uploadRaw(token, "", content);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult uploadRaw(String token, String query, String content) {
    return mvc.post()
        .uri(java.net.URI.create("/api/v1/import/sources/" + api + "/sets" + query))
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .content(content.getBytes(StandardCharsets.UTF_8))
        .exchange();
  }

  private MvcTestResult run(String set) {
    return call(admin, "POST", "/api/v1/import/sets/" + set + "/run", null);
  }

  private List<Map<String, Object>> rows(String set) {
    MvcTestResult r = get("/api/v1/import/sets/" + set + "/rows?limit=100");
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result.rows");
  }

  private JobHandler handler(String type) {
    return handlers.stream().filter(h -> h.type().equals(type)).findFirst().orElseThrow();
  }

  private long jobCount(String set) {
    return Long.parseLong(
        sql("SELECT count(*)::text FROM sys_job WHERE type = 'import.batch' AND state = 'ready'"
                + " AND payload ->> 'set' = '"
                + set
                + "'")
            .getFirst());
  }

  private long notificationJobs() {
    return Long.parseLong(
        sql("SELECT count(*)::text FROM sys_job WHERE type = 'notification'").getFirst());
  }

  private void runJobs() {
    while (runJob()) {}
  }

  /** 다른 종류의 작업 (시스템 사용자) */
  private void runJobs(String type) {
    for (String id :
        sql(
            "SELECT sys_id::text FROM sys_job WHERE state = 'ready' AND type = '"
                + type
                + "' ORDER BY sequence")) {
      String payload =
          sql("SELECT payload::text FROM sys_job WHERE sys_id = '" + id + "'").getFirst();
      execute(type, UUID.fromString(id), payload, RecordContext.system(TENANT));
    }
  }

  private long audits() {
    return Long.parseLong(
        sql("SELECT count(*)::text FROM sys_audit WHERE tablename = '" + table + "'").getFirst());
  }

  private String integration() {
    String name = "impci_" + suffix();
    String user =
        create("sys_user", Map.of("user_name", name, "name", name, "user_type", "integration"));
    String role = values("sys_user_role", "sys_id", "name=itil").getFirst();
    create("sys_user_has_role", Map.of("user", user, "role", role));
    String client = create("sys_oauth_client", Map.of("name", name, "user", user));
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
    String clientId = values("sys_oauth_client", "client_id", "sys_id=" + client).getFirst();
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

  /** 가장 앞의 가져오기 묶음 하나 */
  private boolean runJob() {
    List<Map<String, Object>> ready =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                j.sql(
                        "SELECT sys_id, payload::text AS payload, run_user FROM sys_job"
                            + " WHERE state = 'ready' AND type = ? ORDER BY sequence LIMIT 1")
                    .param(ImportBatchJob.TYPE)
                    .query()
                    .listOfRows());
    if (ready.isEmpty()) {
      return false;
    }
    UUID id = (UUID) ready.getFirst().get("sys_id");
    RecordContext ctx = users.byId(TENANT, (UUID) ready.getFirst().get("run_user"));
    execute(ImportBatchJob.TYPE, id, (String) ready.getFirst().get("payload"), ctx);
    return true;
  }

  private void runHandler(String type, String payload) {
    execute(type, UUID.randomUUID(), payload, RecordContext.system(TENANT));
  }

  private static Job job(UUID id, String type, String payload, RecordContext ctx) {
    return new Job(
        id, type, type, payload, UUID.randomUUID(), 1, 1, null, ctx.actor(), null, 0, null, null);
  }

  private void execute(String type, UUID id, String payload, RecordContext ctx) {
    Job job = job(id, type, payload, ctx);
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          handler(type).run(ctx, job);
          return j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?").param(id).update();
        });
  }

  private List<String> values(String t, String field, String query) {
    MvcTestResult r =
        mvc.get()
            .uri("/api/v1/table/{t}?query={q}&fields={f}&limit=1000", t, query, field)
            .header("Authorization", admin)
            .exchange();
    assertThat(r).as(body(r)).hasStatusOk();
    List<Object> out = JsonPath.read(body(r), "$.result[*]." + field);
    return out.stream().map(o -> o == null ? "" : String.valueOf(o)).toList();
  }

  private List<String> sql(String query) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(query).query(String.class).list());
  }

  private long counter() {
    return Long.parseLong(
        sql("SELECT coalesce(max(number), 0)::text FROM sys_number_counter"
                + " WHERE category = '"
                + table
                + "' OR category = 'sys_import_set'")
            .getFirst());
  }

  private static void problem(MvcTestResult r) {
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("IMPORT_INVALID_STATE");
  }

  private static String field(MvcTestResult r, String name) {
    return JsonPath.read(body(r), "$.result." + name);
  }

  private String create(String t, Map<String, Object> values) {
    MvcTestResult r = call(admin, "POST", "/api/v1/table/" + t, values);
    assertThat(r.getResponse().getStatus()).as(t + " " + body(r)).isEqualTo(201);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult get(String uri) {
    return call(admin, "GET", uri, null);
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
