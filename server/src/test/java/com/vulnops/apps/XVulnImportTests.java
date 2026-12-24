package com.vulnops.apps;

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
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-14 §11 / A-01 1.5.0: 스캐너 결과 가져오기. 실제 형식을 따른 합성 예시 파일({@code src/test/resources/import/})로
 * 자산·CVE·취약점 생성과 다시 가져올 때의 갱신·재개·위험 수용 건 보존을 확인한다.
 */
class XVulnImportTests extends AbstractIntegrationTest {

  private static final Path PACKAGE = Path.of("../apps/x_vuln/x_vuln-1.6.0.json");
  private static final Path NESSUS = Path.of("src/test/resources/import/scan-sample.nessus");
  private static final Path CSV = Path.of("src/test/resources/import/findings-sample.csv");
  private static final String TENANT_NAME = "xvulnimp";
  private static final TenantKey TENANT = TenantKey.of(TENANT_NAME);
  private static final String ADMIN_PW = "xvulnimp-admin-pw-1";
  private static final String USER_PW = "xvulnimp-user-pw-1";
  private static final String PAST = "2020-01-01 00:00:00+00";

  /** 가져오기 묶음 작업 종류 (ImportBatchJob.TYPE) */
  private static final String BATCH_JOB = "import.batch";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static boolean installed;

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired List<JobHandler> handlers;
  @Autowired JobUserResolver users;

  /** 가져오기 묶음 작업을 테스트가 직접 실행한다 */
  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  private String admin;

  @BeforeEach
  void install() throws Exception {
    if (!installed) {
      provisioner.provision(TENANT, "x_vuln import", ADMIN_PW);
      installPackage(TestLogin.bearer(mvc, TENANT_NAME, "admin", ADMIN_PW));
      installed = true;
    }
    admin = TestLogin.bearer(mvc, TENANT_NAME, "admin", ADMIN_PW);
  }

  @Test
  void nessusScanCreatesAssetsCvesAndOneFindingPerCve() throws Exception {
    String file = nessus("first.test");
    Map<String, Object> set = importFile(admin, "x_vuln.nessus", file);

    assertThat(set.get("state")).isEqualTo("completed");
    // web: CVE 3개로 나뉜 항목 3행 + 정보성 1행 + CVE 없는 1행, db: 1행
    assertThat(set.get("total_rows")).isEqualTo(6);
    assertThat(set.get("skipped")).isEqualTo(1);
    assertThat(set.get("errors")).isEqualTo(0);
    assertThat(
            sql(
                "SELECT hostname || ' ' || ip_address FROM x_vuln_asset WHERE hostname LIKE '%.first.test' ORDER BY 1"))
        .containsExactly("db-01.first.test 192.0.2.20", "web-01.first.test 192.0.2.10");
    assertThat(sql("SELECT cve_id FROM x_vuln_cve WHERE cve_id LIKE 'CVE-2099-000%' ORDER BY 1"))
        .containsExactly("CVE-2099-0001", "CVE-2099-0002", "CVE-2099-0003");
    assertThat(
            findings(
                "web-01.first.test",
                "f.source || ' ' || f.severity || ' ' || f.cvss_score || ' ' || f.scanner_ref"))
        .containsExactly(
            "CVE-2099-0001 IMPORT HIGH 8.1 900001:443",
            "CVE-2099-0002 IMPORT HIGH 8.1 900001:443",
            "CVE-2099-0003 IMPORT HIGH 8.1 900001:443",
            "- IMPORT MEDIUM 5.3 900002:22");
    assertThat(findings("db-01.first.test", "f.severity || ' ' || (f.last_seen IS NOT NULL)"))
        .containsExactly("CVE-2099-0001 CRITICAL true");
    assertThat(findings("web-01.first.test", "t.short_description"))
        .first()
        .isEqualTo("CVE-2099-0001 Sample TLS library < 3.2 multiple vulnerabilities");
  }

  @Test
  void importingAgainUpdatesReopensAndKeepsAcceptedAndVerifiedFindings() throws Exception {
    String file = nessus("again.test");
    importFile(admin, "x_vuln.nessus", file);
    String resolved = finding("web-01.again.test", "CVE-2099-0001");
    String accepted = finding("web-01.again.test", "CVE-2099-0002");
    String closed = finding("web-01.again.test", "CVE-2099-0003");
    String verified = finding("web-01.again.test", null);
    String open = finding("db-01.again.test", "CVE-2099-0001");
    move(resolved, 2, 3);
    move(closed, 2, 3, 4, 5);
    move(verified, 2, 3, 4);
    // 결재 승인으로만 수용되므로 시험에서는 승인 결과를 직접 둔다 (결재는 XVulnPackageTests)
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "UPDATE task SET state = 6, active = false, approval = 'approved',"
                        + " short_description = 'kept' WHERE sys_id = ?::uuid")
                .param(accepted)
                .update());
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "UPDATE x_vuln_finding SET accept_reason = 'compensating control'"
                        + " WHERE sys_id = ?::uuid")
                .param(accepted)
                .update());
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "UPDATE x_vuln_finding SET last_seen = '"
                        + PAST
                        + "' WHERE sys_id IN (?::uuid, ?::uuid)")
                .param(accepted)
                .param(verified)
                .update());

    // 다시 스캔: db의 점수가 9.8 → 7.5로 내려갔다
    Map<String, Object> set =
        importFile(
            admin,
            "x_vuln.nessus",
            file.replace("<cvss3_base_score>9.8<", "<cvss3_base_score>7.5<"));

    assertThat(set.get("state")).as(errors(set)).isEqualTo("completed");
    assertThat(set.get("inserted")).isEqualTo(1);
    assertThat(state(resolved)).isEqualTo("7 true");
    assertThat(state(accepted)).isEqualTo("6 false");
    assertThat(field(accepted, "short_description")).isEqualTo("kept");
    assertThat(field(accepted, "(last_seen > '" + PAST + "')::text")).isEqualTo("true");
    assertThat(state(verified)).isEqualTo("4 true");
    assertThat(field(verified, "(last_seen > '" + PAST + "')::text")).isEqualTo("true");
    assertThat(field(open, "severity || ' ' || cvss_score")).isEqualTo("HIGH 7.5");
    // 종료한 건은 일치 대상이 아니라 새로 생긴다. 수용·검증한 건은 새로 생기지 않는다
    assertThat(findings("web-01.again.test", "t.state"))
        .containsExactly(
            "CVE-2099-0001 7", "CVE-2099-0002 6", "CVE-2099-0003 1", "CVE-2099-0003 5", "- 4");
    assertThat(sql("SELECT count(*) FROM x_vuln_asset WHERE hostname LIKE '%.again.test'"))
        .containsExactly("2");
  }

  @Test
  void analystCannotReopenAResolvedFindingAssignedToSomeoneElse() throws Exception {
    String file = nessus("analyst.test");
    importFile(admin, "x_vuln.nessus", file);
    String db = finding("db-01.analyst.test", "CVE-2099-0001");
    move(db, 2, 3);
    String analyst = login(newUser("x_vuln.analyst"));

    Map<String, Object> set = importFile(analyst, "x_vuln.nessus", file);

    assertThat(set.get("state")).isEqualTo("completed_with_errors");
    assertThat(set.get("errors")).isEqualTo(1);
    assertThat(state(db)).isEqualTo("3 true");
    List<Map<String, Object>> rows =
        JsonPath.read(
            body(get("/api/v1/import/sets/" + set.get("sys_id") + "/rows?state=error", analyst)),
            "$.result.rows");
    assertThat(rows)
        .singleElement()
        .satisfies(r -> assertThat((String) r.get("error")).contains("state"));
  }

  @Test
  void csvLayoutSplitsCvesAndUsesThePluginWithoutCve() throws Exception {
    String analyst = login(newUser("x_vuln.analyst"));
    MvcTestResult sources = get("/api/v1/import/sources", analyst);
    assertThat((List<String>) JsonPath.read(body(sources), "$.result[*].api_name"))
        .containsExactlyInAnyOrder("x_vuln.nessus", "x_vuln.findings_csv");

    Map<String, Object> set = importFile(analyst, "x_vuln.findings_csv", Files.readString(CSV));

    assertThat(set.get("state")).isEqualTo("completed_with_errors");
    assertThat(set.get("errors")).isEqualTo(1);
    assertThat(findings("app-01.example.test", "f.severity || ' ' || coalesce(f.scanner_ref, '')"))
        .containsExactly("CVE-2099-0101 HIGH ", "CVE-2099-0102 HIGH ", "- MEDIUM H-01:443");
    // 행 오류는 앞 맵(자산)의 변경까지 되돌린다
    assertThat(sql("SELECT count(*) FROM x_vuln_asset WHERE hostname = 'app-02.example.test'"))
        .containsExactly("0");

    Map<String, Object> again = importFile(analyst, "x_vuln.findings_csv", Files.readString(CSV));
    assertThat(again.get("inserted")).isEqualTo(0);
    assertThat(findings("app-01.example.test", "t.state")).hasSize(3);
  }

  // ---------------------------------------------------------------- 도우미

  private static String nessus(String domain) throws Exception {
    return Files.readString(NESSUS).replace("example.test", domain);
  }

  /** 올리고 실행해 묶음 작업까지 끝낸 가져오기 */
  private Map<String, Object> importFile(String token, String source, String content) {
    MvcTestResult up =
        mvc.post()
            .uri(java.net.URI.create("/api/v1/import/sources/" + source + "/sets?file_name=scan"))
            .header("Authorization", token)
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .content(content.getBytes(StandardCharsets.UTF_8))
            .exchange();
    assertThat(up).as(body(up)).hasStatus(HttpStatus.CREATED);
    String set = JsonPath.read(body(up), "$.result.sys_id");
    MvcTestResult run = call(token, "POST", "/api/v1/import/sets/" + set + "/run", Map.of());
    assertThat(run).as(body(run)).hasStatus(HttpStatus.ACCEPTED);
    while (runJob()) {}
    MvcTestResult done = get("/api/v1/import/sets/" + set, token);
    assertThat(done).as(body(done)).hasStatusOk();
    return JsonPath.read(body(done), "$.result");
  }

  /** 실패한 행의 번호와 오류 (assertion 메시지용) */
  private String errors(Map<String, Object> set) {
    return body(get("/api/v1/import/sets/" + set.get("sys_id") + "/rows?state=error", admin));
  }

  private boolean runJob() {
    List<Map<String, Object>> ready =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                j.sql(
                        "SELECT sys_id, payload::text AS payload, run_user FROM sys_job"
                            + " WHERE state = 'ready' AND type = ? ORDER BY sequence LIMIT 1")
                    .param(BATCH_JOB)
                    .query()
                    .listOfRows());
    if (ready.isEmpty()) {
      return false;
    }
    UUID id = (UUID) ready.getFirst().get("sys_id");
    RecordContext ctx = users.byId(TENANT, (UUID) ready.getFirst().get("run_user"));
    Job job =
        new Job(
            id,
            BATCH_JOB,
            BATCH_JOB,
            (String) ready.getFirst().get("payload"),
            UUID.randomUUID(),
            1,
            1,
            null,
            ctx.actor(),
            null,
            0,
            null,
            null);
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          handlers.stream()
              .filter(h -> h.type().equals(BATCH_JOB))
              .findFirst()
              .orElseThrow()
              .run(ctx, job);
          return j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?").param(id).update();
        });
    return true;
  }

  /** 자산의 취약점을 CVE 순서로 ("CVE 값" 또는 CVE가 없으면 "- 값") */
  private List<String> findings(String host, String expr) {
    return sql(
        "SELECT coalesce(c.cve_id, '-') || ' ' || "
            + expr
            + " FROM x_vuln_finding f JOIN task t ON t.sys_id = f.sys_id"
            + " JOIN x_vuln_asset a ON a.sys_id = f.asset"
            + " LEFT JOIN x_vuln_cve c ON c.sys_id = f.cve WHERE a.hostname = '"
            + host
            + "' ORDER BY c.cve_id NULLS LAST, t.state");
  }

  private String finding(String host, String cve) {
    return sql("SELECT f.sys_id FROM x_vuln_finding f JOIN x_vuln_asset a ON a.sys_id = f.asset"
            + " LEFT JOIN x_vuln_cve c ON c.sys_id = f.cve WHERE a.hostname = '"
            + host
            + "' AND "
            + (cve == null ? "f.cve IS NULL" : "c.cve_id = '" + cve + "'"))
        .getFirst();
  }

  private String state(String id) {
    return field(id, "state || ' ' || active");
  }

  private String field(String id, String expr) {
    return sql("SELECT "
            + expr
            + " FROM x_vuln_finding f JOIN task t ON t.sys_id = f.sys_id"
            + " WHERE f.sys_id = '"
            + id
            + "'")
        .getFirst();
  }

  /** 상태를 차례로 옮긴다 (admin, 전이 규칙을 지킨다) */
  private void move(String id, int... states) {
    for (int s : states) {
      MvcTestResult r =
          call(admin, "PATCH", "/api/v1/table/x_vuln_finding/" + id, Map.of("state", s));
      assertThat(r).as(body(r)).hasStatusOk();
    }
  }

  private List<String> sql(String query) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(query).query(String.class).list());
  }

  private String newUser(String... roles) {
    String name = "u_" + UUID.randomUUID().toString().substring(0, 8);
    String id =
        create("sys_user", Map.of("user_name", name, "name", name, "password_hash", USER_PW));
    for (String role : roles) {
      String roleId =
          JsonPath.read(
              body(get("/api/v1/table/sys_user_role?query=name=" + role, admin)),
              "$.result[0].sys_id");
      create("sys_user_has_role", Map.of("user", id, "role", roleId));
    }
    return name;
  }

  private String login(String userName) {
    return TestLogin.bearer(mvc, TENANT_NAME, userName, USER_PW);
  }

  private String create(String table, Map<String, Object> values) {
    MvcTestResult r = call(admin, "POST", "/api/v1/table/" + table, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void installPackage(String token) throws Exception {
    MvcTestResult imported =
        mvc.post()
            .uri("/api/v1/updateset/import")
            .header("Authorization", token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(Files.readString(PACKAGE))
            .exchange();
    assertThat(imported).as(body(imported)).hasStatus(HttpStatus.CREATED);
    String remote = "/api/v1/updateset/remote/" + JsonPath.read(body(imported), "$.result.sysId");
    MvcTestResult preview = call(token, "POST", remote + "/preview", null);
    assertThat(preview).as(body(preview)).hasStatusOk();
    assertThat((List<Object>) JsonPath.read(body(preview), "$.result.problems")).isEmpty();
    MvcTestResult commit = call(token, "POST", remote + "/commit", null);
    assertThat(commit).as(body(commit)).hasStatusOk();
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

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
