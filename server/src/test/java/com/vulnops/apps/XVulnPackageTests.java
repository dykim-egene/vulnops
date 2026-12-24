package com.vulnops.apps;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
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
 * A-01 §8 인수 조건: 앱 패키지 {@code apps/x_vuln/x_vuln-1.6.0.json}을 새 테넌트에 Update Set Import → Preview →
 * Commit으로만 설치하고(서버 코드·재기동 없음), 메뉴·리스트·폼·Table API와 업무 규칙(BR·ACL)을 확인한다.
 */
class XVulnPackageTests extends AbstractIntegrationTest {

  private static final Path PACKAGE = Path.of("../apps/x_vuln/x_vuln-1.6.0.json");

  /** 업그레이드 시험용 이전 버전 */
  private static final Path V1_2 = Path.of("src/test/resources/apps/x_vuln-1.2.0.json");

  private static final Path V1_3 = Path.of("src/test/resources/apps/x_vuln-1.3.0.json");

  private static final Path V1_4 = Path.of("src/test/resources/apps/x_vuln-1.4.0.json");

  private static final Path V1_5 = Path.of("src/test/resources/apps/x_vuln-1.5.0.json");

  private static final String TENANT = "xvulnapp";
  private static final String ADMIN_PW = "xvuln-admin-pw-1";
  private static final String USER_PW = "xvuln-user-pw-1";
  private static final String F = "x_vuln_finding";
  private static final String WORKFLOW_JOB = "workflow.step";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static boolean installed;

  @Autowired MockMvcTester mvc;
  @Autowired TenantProvisioner provisioner;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired List<JobHandler> handlers;

  /** 워크플로우 작업을 테스트가 직접 차례로 실행한다 */
  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  private String admin;

  @BeforeEach
  void install() throws Exception {
    if (!installed) {
      provisioner.provision(TenantKey.of(TENANT), "x_vuln app", ADMIN_PW);
      String token = TestLogin.bearer(mvc, TENANT, "admin", ADMIN_PW);
      assertThat(installPackage(token, PACKAGE)).isEmpty();
      installed = true;
    }
    admin = TestLogin.bearer(mvc, TENANT, "admin", ADMIN_PW);
  }

  /** Import → Preview(문제는 모두 accept) → Commit. 문제 목록을 돌려준다 */
  private List<Map<String, Object>> installPackage(String token, Path file) throws Exception {
    MvcTestResult imported =
        mvc.post()
            .uri("/api/v1/updateset/import")
            .header("Authorization", token)
            .contentType(MediaType.APPLICATION_JSON)
            .content(Files.readString(file))
            .exchange();
    assertThat(imported).as(body(imported)).hasStatus(HttpStatus.CREATED);
    String remote = "/api/v1/updateset/remote/" + JsonPath.read(body(imported), "$.result.sysId");
    MvcTestResult preview = call(token, "POST", remote + "/preview", null);
    assertThat(preview).as(body(preview)).hasStatusOk();
    List<Map<String, Object>> problems = JsonPath.read(body(preview), "$.result.problems");
    for (Map<String, Object> problem : problems) {
      MvcTestResult resolved =
          call(
              token,
              "PATCH",
              remote + "/problems/" + problem.get("sysId"),
              Map.of("resolution", "accept"));
      assertThat(resolved).as(body(resolved)).hasStatusOk();
    }
    MvcTestResult commit = call(token, "POST", remote + "/commit", null);
    assertThat(commit).as(body(commit)).hasStatusOk();
    return problems;
  }

  // ---------------------------------------------------------------- 설치 결과 (메뉴·리스트·폼)

  @Test
  void packageProvidesMenusListsAndForms() {
    String viewer = userWithRoles("x_vuln.viewer");
    String nav = body(get("/api/v1/ui/navigator", viewer));
    List<String> titles = JsonPath.read(nav, "$.result.applications[*].title");
    assertThat(titles).contains("Vulnerability Management");
    List<String> tables = JsonPath.read(nav, "$.result.applications[*].modules[*].table");
    assertThat(tables).contains(F, "x_vuln_asset", "x_vuln_cve");
    // 스캔 결과 가져오기 메뉴는 analyst부터 (1.5.0)
    assertThat((List<String>) JsonPath.read(nav, "$.result.applications[*].modules[*].title"))
        .doesNotContain("Import Scan Results");
    String analystNav = body(get("/api/v1/ui/navigator", userWithRoles("x_vuln.analyst")));
    assertThat(
            (List<String>) JsonPath.read(analystNav, "$.result.applications[*].modules[*].title"))
        .contains("Import Scan Results");

    String list = body(get("/api/v1/ui/list/" + F, viewer));
    List<String> columns = JsonPath.read(list, "$.result.columns[*].field");
    assertThat(columns)
        .containsExactly(
            "number",
            "severity",
            "short_description",
            "asset",
            "cve",
            "state",
            "assigned_to",
            "due_date",
            "last_seen");

    String form = body(get("/api/v1/ui/form/" + F, viewer));
    assertThat((String) JsonPath.read(form, "$.result.resolved_from")).isEqualTo(F + "/default");
    String exec = body(get("/api/v1/ui/form/" + F + "?view=executive", viewer));
    assertThat((String) JsonPath.read(exec, "$.result.resolved_from")).isEqualTo(F + "/executive");
    List<String> states = JsonPath.read(form, "$.result.fields.state.choices[*].label");
    assertThat(states).contains("Open", "Verified", "Accepted", "Reopened");
  }

  @Test
  void autoNumbersInheritFromTask() {
    String asset = asset();
    String id = finding(admin, asset, Map.of("severity", "LOW"));
    assertThat(value(admin, F, id, "number")).startsWith("VUL");
    assertThat(value(admin, "x_vuln_asset", asset, "number")).startsWith("AST");
    // task를 상속하므로 task 조회에도 포함
    assertThat(get("/api/v1/table/task/" + id, admin)).hasStatusOk();
  }

  // ---------------------------------------------------------------- 심각도·기한 (BR + Script Include)

  @Test
  void cvssScoreSetsSeverityAndDueDate() {
    String id = finding(admin, asset(), Map.of("cvss_score", 9.1));
    assertThat(value(admin, F, id, "severity")).isEqualTo("CRITICAL");
    Instant created = Instant.parse(value(admin, F, id, "sys_created_on"));
    Instant due = Instant.parse(value(admin, F, id, "due_date"));
    assertThat(Duration.between(created, due).minus(Duration.ofDays(7)).abs())
        .isLessThan(Duration.ofMinutes(1));

    // 점수가 바뀌면 심각도·기한 재산출 (생성일 기준)
    assertThat(patch(admin, id, Map.of("cvss_score", 5.0))).hasStatusOk();
    assertThat(value(admin, F, id, "severity")).isEqualTo("MEDIUM");
    Instant due2 = Instant.parse(value(admin, F, id, "due_date"));
    assertThat(Duration.between(created, due2).minus(Duration.ofDays(90)).abs())
        .isLessThan(Duration.ofMinutes(1));
  }

  @Test
  void cvssOutOfRangeIsRejected() {
    MvcTestResult r = post(admin, F, base(asset(), Map.of("cvss_score", 10.5)));
    assertAborted(r, "CVSS score must be between 0.0 and 10.0");
  }

  // ---------------------------------------------------------------- 상태 전이

  @Test
  void invalidTransitionIsRejectedWithMessage() {
    String id = finding(admin, asset(), Map.of("severity", "LOW"));
    assertAborted(
        patch(admin, id, Map.of("state", 4)), "State transition is not allowed: Open → Verified");
    assertThat(value(admin, F, id, "state")).isEqualTo("1");
  }

  @Test
  void fullLifecycleClosesFinding() {
    String id = finding(admin, asset(), Map.of("severity", "HIGH"));
    for (int s : new int[] {2, 3, 7, 2, 3, 4, 5}) {
      assertThat(patch(admin, id, Map.of("state", s))).as("→ " + s).hasStatusOk();
    }
    assertThat(value(admin, F, id, "active")).isEqualTo("false");
    assertThat(value(admin, F, id, "closed_at")).isNotNull();
  }

  @Test
  void riskIsAcceptedOnlyThroughTheApproval() {
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    String approverId = newUser("x_vuln.admin");
    String approver = login(approverId);
    String id = finding(admin, asset(), Map.of("severity", "LOW", "assigned_to", analystId));

    // 화면·Table API로는 admin도 수용할 수 없고 결재 결과 필드도 쓸 수 없다
    for (String token : List.of(analyst, approver, admin)) {
      assertAborted(
          patch(token, id, Map.of("state", 6, "accept_reason", "risk ok")), ONLY_APPROVAL);
    }
    assertThat(patch(admin, id, Map.of("approval", "approved"))).hasStatus(HttpStatus.BAD_REQUEST);
    assertAborted(
        post(admin, F, base(asset(), Map.of("severity", "LOW", "state", 6, "accept_reason", "x"))),
        ONLY_APPROVAL);

    // 사유가 없으면 요청할 수 없다
    MvcTestResult noReason = requestAcceptance(analyst, id);
    assertThat(noReason).as(body(noReason)).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(noReason), "$.code")).isEqualTo("WORKFLOW_CONDITION");

    assertThat(patch(analyst, id, Map.of("accept_reason", "보상 통제 적용"))).hasStatusOk();
    assertThat(requestAcceptance(userWithRoles("x_vuln.viewer"), id))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(requestAcceptance(analyst, id)).hasStatus(HttpStatus.CREATED);
    runWorkflows(TENANT);
    assertThat(value(admin, F, id, "approval")).isEqualTo("requested");
    for (Map<String, Object> change :
        List.<Map<String, Object>>of(
            Map.of("state", 2),
            Map.of("accept_reason", "changed"),
            Map.of("severity", "HIGH"),
            Map.of("cvss_score", 9.1))) {
      assertThat(patch(admin, id, change)).as(change.toString()).hasStatus(HttpStatus.CONFLICT);
    }

    // 반려하면 상태는 그대로이고 다시 요청할 수 있다
    decide(approver, approverId, id, "reject");
    runWorkflows(TENANT);
    assertThat(value(admin, F, id, "state")).isEqualTo("1");
    assertThat(value(admin, F, id, "approval")).isEqualTo("rejected");
    assertAborted(patch(admin, id, Map.of("state", 6)), ONLY_APPROVAL);
    assertThat(patch(analyst, id, Map.of("accept_reason", "더 자세한 사유"))).hasStatusOk();
    assertThat(requestAcceptance(analyst, id)).hasStatus(HttpStatus.CREATED);
    runWorkflows(TENANT);

    decide(approver, approverId, id, "approve");
    runWorkflows(TENANT);
    assertThat(value(admin, F, id, "state")).isEqualTo("6");
    assertThat(value(admin, F, id, "approval")).isEqualTo("approved");
    assertThat(value(admin, F, id, "active")).isEqualTo("false");
    assertThat(value(admin, F, id, "closed_at")).isNotNull();
    // 수용한 건은 다시 요청할 수 없고, 상태가 아닌 필드는 고칠 수 있다
    assertThat(requestAcceptance(analyst, id)).hasStatus(HttpStatus.CONFLICT);
    assertThat(patch(admin, id, Map.of("description", "note"))).hasStatusOk();
  }

  @Test
  void requesterCannotApproveOwnRiskAcceptanceAndMayWithdraw() {
    String requesterId = newUser("x_vuln.admin");
    String requester = login(requesterId);
    String otherId = newUser("x_vuln.admin");
    String id = finding(admin, asset(), Map.of("severity", "LOW", "accept_reason", "ok"));
    assertThat(requestAcceptance(requester, id)).hasStatus(HttpStatus.CREATED);
    runWorkflows(TENANT);
    assertThat(approvals(TENANT, id, requesterId)).isEmpty();
    assertThat(approvals(TENANT, id, otherId)).hasSize(1);

    String request =
        sql(TENANT, "SELECT sys_id::text FROM sys_approval_request WHERE document = '" + id + "'")
            .getFirst();
    assertThat(call(requester, "POST", "/api/v1/approval/" + request + "/withdraw", Map.of()))
        .hasStatus(HttpStatus.NO_CONTENT);
    runWorkflows(TENANT);
    assertThat(value(admin, F, id, "state")).isEqualTo("1");
    assertThat(value(admin, F, id, "approval")).isEqualTo("not_requested");
    assertThat(requestAcceptance(requester, id)).hasStatus(HttpStatus.CREATED);
  }

  /** 1.2.0이 설치된 테넌트를 지금 버전으로 올린다: 이미 수용한 건은 그대로이고 새 규칙이 적용된다 */
  @Test
  void upgradesFromTheVersionBeforeRiskApproval() throws Exception {
    String tenant = "xvulnup";
    provisioner.provision(TenantKey.of(tenant), "x_vuln upgrade", ADMIN_PW);
    String token = TestLogin.bearer(mvc, tenant, "admin", ADMIN_PW);
    assertThat(installPackage(token, V1_2)).isEmpty();
    String asset = create(token, "x_vuln_asset", Map.of("name", "old", "asset_type", "host"));
    String accepted = finding(token, asset, Map.of("severity", "LOW"));
    String open = finding(token, asset, Map.of("severity", "LOW"));
    // 1.2.0의 수용은 x_vuln.admin Role을 직접 가진 사용자만 (플랫폼 admin도 거부)
    String user =
        create(
            token,
            "sys_user",
            Map.of("user_name", "old_admin", "name", "old_admin", "password_hash", USER_PW));
    String role =
        JsonPath.read(
            body(get("/api/v1/table/sys_user_role?query=name=x_vuln.admin", token)),
            "$.result[0].sys_id");
    create(token, "sys_user_has_role", Map.of("user", user, "role", role));
    String oldAdmin = TestLogin.bearer(mvc, tenant, "old_admin", USER_PW);
    assertThat(patch(oldAdmin, accepted, Map.of("state", 6, "accept_reason", "old"))).hasStatusOk();

    assertThat(installPackage(token, PACKAGE)).isNotEmpty();
    assertThat(value(token, F, accepted, "state")).isEqualTo("6");
    assertThat(patch(token, accepted, Map.of("description", "still editable"))).hasStatusOk();
    assertAborted(patch(token, open, Map.of("state", 6, "accept_reason", "x")), ONLY_APPROVAL);
    String wf =
        JsonPath.read(
            body(get("/api/v1/table/sys_workflow?query=name=" + WORKFLOW, token)),
            "$.result[0].sys_id");
    assertThat(wf).isNotNull();
  }

  @Test
  void upgradesFromTheVersionBeforeScanImport() throws Exception {
    String tenant = "xvulnimpup";
    provisioner.provision(TenantKey.of(tenant), "x_vuln upgrade", ADMIN_PW);
    String token = TestLogin.bearer(mvc, tenant, "admin", ADMIN_PW);
    assertThat(installPackage(token, V1_4)).isEmpty();
    String asset = create(token, "x_vuln_asset", Map.of("name", "old", "asset_type", "host"));
    String id = finding(token, asset, Map.of("severity", "LOW"));

    assertThat(installPackage(token, PACKAGE)).isNotEmpty();
    assertThat(value(token, F, id, "severity")).isEqualTo("LOW");
    assertThat(patch(token, id, Map.of("scanner_ref", "1:80"))).hasStatusOk();
    List<String> sources =
        JsonPath.read(body(get("/api/v1/import/sources", token)), "$.result[*].api_name");
    assertThat(sources).contains("x_vuln.nessus", "x_vuln.findings_csv");
  }

  @Test
  void upgradesFromTheVersionBeforePortalReports() throws Exception {
    String tenant = "xvulnportup";
    provisioner.provision(TenantKey.of(tenant), "x_vuln upgrade", ADMIN_PW);
    String token = TestLogin.bearer(mvc, tenant, "admin", ADMIN_PW);
    assertThat(installPackage(token, V1_5)).isEmpty();
    String asset = create(token, "x_vuln_asset", Map.of("name", "old", "asset_type", "host"));
    String id = finding(token, asset, Map.of("severity", "LOW"));

    assertThat(installPackage(token, PACKAGE)).isNotEmpty();
    assertThat(value(token, F, id, "asset")).isEqualTo(asset);
    assertThat(patch(token, id, Map.of("short_description", "after upgrade"))).hasStatusOk();
    MvcTestResult forms = get("/api/v1/portal/forms", token);
    assertThat((List<String>) JsonPath.read(body(forms), "$.result[*].form_id"))
        .contains("report_vulnerability");
  }

  // ---------------------------------------------------------------- 기한 초과 알림 (1.4.0)

  @Test
  void overdueFindingNotifiesTheAssigneeOnceUntilItIsResolved() {
    String analystId = reachable("x_vuln.analyst");
    String analyst = login(analystId);
    String id =
        finding(
            admin, asset(), Map.of("severity", "LOW", "assigned_to", analystId, "due_date", PAST));
    runSla(TENANT);
    assertThat(measurements(TENANT, id)).containsExactly("running true");
    String number = value(admin, F, id, "number");
    assertThat(mails(TENANT, analystId))
        .containsExactly("SLA overdue: " + number + " Vulnerability remediation due");
    // 다시 저장해도 또 보내지 않는다
    assertThat(patch(analyst, id, Map.of("state", 2))).hasStatusOk();
    runSla(TENANT);
    assertThat(mails(TENANT, analystId)).hasSize(1);

    // 해결하면 끝나고, 재개하면 다시 측정해 바로 알린다
    assertThat(patch(analyst, id, Map.of("state", 3))).hasStatusOk();
    runSla(TENANT);
    assertThat(measurements(TENANT, id)).containsExactly("completed true");
    assertThat(patch(analyst, id, Map.of("state", 7))).hasStatusOk();
    runSla(TENANT);
    assertThat(measurements(TENANT, id)).containsExactly("completed true", "running true");
    assertThat(mails(TENANT, analystId)).hasSize(2);
  }

  @Test
  void overdueFindingWithoutAssigneeNotifiesTheGroupAndSeverityMovesTheDueDate() {
    String member = reachable("x_vuln.viewer");
    String outsider = reachable();
    String group = create(admin, "sys_user_group", Map.of("name", "grp " + suffix()));
    for (String u : List.of(member, outsider)) {
      create(admin, "sys_user_grmember", Map.of("user", u, "group", group));
    }
    String id =
        finding(
            admin, asset(), Map.of("severity", "LOW", "assignment_group", group, "due_date", PAST));
    runSla(TENANT);
    assertThat(mails(TENANT, member)).hasSize(1);
    assertThat(mails(TENANT, outsider)).as("cannot read findings").isEmpty();

    // 심각도가 바뀌면 기한을 다시 정하므로 초과가 풀린다
    assertThat(patch(admin, id, Map.of("severity", "HIGH"))).hasStatusOk();
    runSla(TENANT);
    assertThat(measurements(TENANT, id)).containsExactly("running false");
    assertThat(
            sql(
                TENANT,
                "SELECT (r.target_at = f.due_date)::text FROM sys_sla_record r JOIN task f ON f.sys_id = r.document WHERE f.sys_id = '"
                    + id
                    + "'"))
        .containsExactly("true");

    // 기본 기한이 없는 INFO는 측정하지 않는다
    String info = finding(admin, asset(), Map.of("severity", "INFO"));
    runSla(TENANT);
    assertThat(measurements(TENANT, info)).isEmpty();
  }

  /** 1.3.0에서 올린다: 이미 기한이 지난 건은 다음에 저장할 때 측정하고 알린다 */
  @Test
  void upgradeNotifiesExistingOverdueFindingsOnTheirNextSave() throws Exception {
    String tenant = "xvulnsla";
    provisioner.provision(TenantKey.of(tenant), "x_vuln upgrade", ADMIN_PW);
    String token = TestLogin.bearer(mvc, tenant, "admin", ADMIN_PW);
    assertThat(installPackage(token, V1_3)).isEmpty();
    String asset = create(token, "x_vuln_asset", Map.of("name", "old", "asset_type", "host"));
    String user =
        create(
            token,
            "sys_user",
            Map.of(
                "user_name",
                "owner",
                "name",
                "owner",
                "password_hash",
                USER_PW,
                "email",
                "owner@example.com"));
    String role =
        JsonPath.read(
            body(get("/api/v1/table/sys_user_role?query=name=x_vuln.analyst", token)),
            "$.result[0].sys_id");
    create(token, "sys_user_has_role", Map.of("user", user, "role", role));
    String id =
        finding(token, asset, Map.of("severity", "LOW", "assigned_to", user, "due_date", PAST));

    installPackage(token, PACKAGE);
    runSla(tenant);
    assertThat(measurements(tenant, id)).isEmpty();
    assertThat(mails(tenant, user)).isEmpty();
    assertThat(patch(token, id, Map.of("description", "touched"))).hasStatusOk();
    runSla(tenant);
    assertThat(measurements(tenant, id)).containsExactly("running true");
    assertThat(mails(tenant, user)).hasSize(1);
  }

  @Test
  void analystChangesStateOnlyOnOwnAssignments() {
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    String mine = finding(analyst, asset(), Map.of("severity", "LOW", "assigned_to", analystId));
    String other = finding(analyst, asset(), Map.of("severity", "LOW"));

    assertThat(patch(analyst, mine, Map.of("state", 2))).hasStatusOk();
    assertThat(patch(analyst, other, Map.of("state", 2))).hasStatus(HttpStatus.FORBIDDEN);
    // 상태 외 필드는 수정 가능
    assertThat(patch(analyst, other, Map.of("short_description", "updated"))).hasStatusOk();
  }

  @Test
  void viewerReadsButCannotWrite() {
    String id = finding(admin, asset(), Map.of("severity", "LOW"));
    String viewer = userWithRoles("x_vuln.viewer");
    assertThat(get("/api/v1/table/" + F + "/" + id, viewer)).hasStatusOk();
    assertThat(post(viewer, F, base(asset(), Map.of("severity", "LOW"))))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(patch(viewer, id, Map.of("short_description", "x"))).hasStatus(HttpStatus.FORBIDDEN);

    String outsider = userWithRoles();
    assertThat(get("/api/v1/table/" + F + "/" + id, outsider)).hasStatus(HttpStatus.NOT_FOUND);
  }

  // ---------------------------------------------------------------- 포털 취약점 신고 (1.6.0, P-15 §C)

  private static final String FORM = "/api/v1/portal/forms/report_vulnerability";

  @Test
  void requesterWithoutRolesReportsOnThePortalAndSeesOnlyOwnReports() {
    String requesterId = newUser();
    String requester = login(requesterId);
    MvcTestResult def = get(FORM, requester);
    assertThat(def).as(body(def)).hasStatusOk();
    assertThat((List<String>) JsonPath.read(body(def), "$.result.questions[*].name"))
        .containsExactly("summary", "affected", "details", "severity");

    MvcTestResult r =
        call(
            requester,
            "POST",
            FORM + "/submit",
            Map.of(
                "answers",
                Map.of(
                    "summary", "Login page leaks stack traces",
                    "affected", "intranet.example.test",
                    "details", "Wrong password shows a stack trace",
                    "severity", "HIGH")));
    assertThat(r).as(body(r)).hasStatusOk();
    String id = JsonPath.read(body(r), "$.result.sys_id");
    assertThat((String) JsonPath.read(body(r), "$.result.number")).startsWith("VUL");

    // 제출 스크립트가 영향받는 시스템을 설명에 넣고 출처를 PORTAL로, 자산 없이 열린 건, 기한은 심각도로 계산
    assertThat(value(admin, F, id, "source")).isEqualTo("PORTAL");
    assertThat(value(admin, F, id, "opened_by")).isEqualTo(requesterId);
    assertThat(value(admin, F, id, "asset")).isNull();
    assertThat(value(admin, F, id, "state")).isEqualTo("1");
    assertThat(value(admin, F, id, "severity")).isEqualTo("HIGH");
    assertThat(value(admin, F, id, "due_date")).isNotNull();
    assertThat(value(admin, F, id, "description"))
        .isEqualTo("Affected system: intranet.example.test\n\nWrong password shows a stack trace");

    // 내 요청·한 건 보기 (portal 뷰, 요청자가 읽을 수 있는 필드만)
    MvcTestResult mine = get("/api/v1/portal/requests", requester);
    assertThat(mine).as(body(mine)).hasStatusOk();
    assertThat((List<String>) JsonPath.read(body(mine), "$.result.rows[*].sys_id")).contains(id);
    MvcTestResult detail = get("/api/v1/portal/requests/" + F + "/" + id, requester);
    assertThat(detail).as(body(detail)).hasStatusOk();
    Map<String, Object> record = JsonPath.read(body(detail), "$.result.record");
    assertThat(record).containsKeys("number", "state", "severity", "short_description");
    assertThat(record).doesNotContainKeys("assigned_to", "cvss_score", "accept_reason", "asset");
    Map<String, Object> self =
        JsonPath.read(body(get("/api/v1/table/" + F + "/" + id, requester)), "$.result");
    assertThat(self).doesNotContainKeys("assigned_to", "remediation", "due_date");

    // 분석가가 다룬 다른 건과 다른 요청자의 신고는 보이지 않는다
    String internal = finding(admin, asset(), Map.of("severity", "LOW"));
    assertThat(get("/api/v1/table/" + F + "/" + internal, requester))
        .hasStatus(HttpStatus.NOT_FOUND);
    String other = userWithRoles();
    assertThat(get("/api/v1/portal/requests/" + F + "/" + id, other))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(get("/api/v1/table/" + F + "/" + id, other)).hasStatus(HttpStatus.NOT_FOUND);

    // viewer는 지금처럼 모든 건의 필드를 읽는다 (필드별 요청자 규칙과 같은 수준의 viewer 규칙)
    String viewer = userWithRoles("x_vuln.viewer");
    assertThat(value(viewer, F, id, "short_description"))
        .isEqualTo("Login page leaks stack traces");
    assertThat(value(viewer, F, internal, "number")).startsWith("VUL");
  }

  @Test
  void requesterCannotCreateOutsideTheirOwnPortalReportOrSetAnalystFields() {
    String requesterId = newUser();
    String requester = login(requesterId);
    String someone = newUser();
    Map<String, Object> ok =
        Map.of(
            "short_description", "direct",
            "severity", "LOW",
            "source", "PORTAL",
            "opened_by", requesterId);
    // 같은 규칙이 Table API에도 적용된다 (포털은 권한을 넓히지 않는다)
    assertThat(post(requester, F, ok)).hasStatus(HttpStatus.CREATED);
    Map<String, Object> asOther = new LinkedHashMap<>(ok);
    asOther.put("opened_by", someone);
    assertThat(post(requester, F, asOther)).hasStatus(HttpStatus.FORBIDDEN);
    Map<String, Object> manual = new LinkedHashMap<>(ok);
    manual.put("source", "MANUAL");
    assertThat(post(requester, F, manual)).hasStatus(HttpStatus.FORBIDDEN);
    Map<String, Object> assigned = new LinkedHashMap<>(ok);
    assigned.put("assigned_to", requesterId);
    MvcTestResult r = post(requester, F, assigned);
    assertThat(r).as(body(r)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat((List<String>) JsonPath.read(body(r), "$.errors[*].field")).contains("assigned_to");

    String id = JsonPath.read(body(post(requester, F, ok)), "$.result.sys_id");
    assertThat(patch(requester, id, Map.of("short_description", "changed")))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void assetIsRequiredExceptForAnOpenPortalReport() {
    // 앱에서 만드는 건과 가져오기는 지금처럼 자산이 필요하다
    MvcTestResult manual =
        post(admin, F, Map.of("short_description", "no asset", "severity", "LOW"));
    assertAborted(manual, "An asset is required");

    String requesterId = newUser();
    String id =
        create(
            login(requesterId),
            F,
            Map.of(
                "short_description", "report",
                "severity", "LOW",
                "source", "PORTAL",
                "opened_by", requesterId));
    // 열린 채로 다른 필드는 고칠 수 있지만, 자산 없이 진행 중으로 넘길 수 없다
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    assertThat(patch(analyst, id, Map.of("assigned_to", analystId))).hasStatusOk();
    assertAborted(patch(analyst, id, Map.of("state", 2)), "An asset is required");
    assertThat(patch(analyst, id, Map.of("asset", asset(), "state", 2))).hasStatusOk();
    assertAborted(patch(analyst, id, Map.of("asset", "")), "An asset is required");
  }

  @Test
  void koreanRequesterSeesTheReportFormInKorean() {
    String requester = userWithRoles();
    assertThat(call(requester, "PATCH", "/api/v1/auth/me", Map.of("language", "ko"))).hasStatusOk();
    String def = body(get(FORM, requester));
    assertThat((String) JsonPath.read(def, "$.result.title")).isEqualTo("취약점 신고");
    assertThat((List<String>) JsonPath.read(def, "$.result.questions[*].label"))
        .containsExactly("요약", "영향받는 시스템", "상세 내용", "얼마나 심각한가요?");
    assertThat((List<String>) JsonPath.read(def, "$.result.questions[3].choices[*].label"))
        .containsExactly("심각", "높음", "중간", "낮음");
    String home = body(get("/api/v1/portal/home", requester));
    assertThat(home).contains("보안");
  }

  // ---------------------------------------------------------------- Import 중복 (P-14 연동 준비)

  @Test
  void importDuplicateOfOpenFindingIsRejected() {
    String asset = asset();
    String cve = create(admin, "x_vuln_cve", Map.of("cve_id", "CVE-2026-" + suffix()));
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("cve", cve);
    extra.put("source", "IMPORT");
    extra.put("cvss_score", 5.0);
    String first = finding(admin, asset, extra);

    extra.put("cvss_score", 9.8);
    String number = value(admin, F, first, "number");
    assertAborted(
        post(admin, F, base(asset, extra)),
        "Not created because open finding "
            + number
            + " already exists for the same asset and CVE");
    assertThat(count("asset=" + asset)).isEqualTo(1);

    // 수동 등록은 중복 검사 대상이 아니다
    extra.put("source", "MANUAL");
    finding(admin, asset, extra);
    assertThat(count("asset=" + asset)).isEqualTo(2);
  }

  // ---------------------------------------------------------------- 메뉴 필터의 동적 값

  @Test
  void myAssignmentsFilterResolvesCurrentUser() {
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    finding(admin, asset(), Map.of("severity", "LOW", "assigned_to", analystId));
    MvcTestResult r =
        get(
            "/api/v1/table/" + F + "?query=assigned_to=javascript:gs.getUserID()^active=true",
            analyst);
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat((List<?>) JsonPath.read(body(r), "$.result")).hasSize(1);
  }

  @Test
  void overdueFilterComparesWithNow() {
    String asset = asset();
    String late =
        finding(admin, asset, Map.of("severity", "LOW", "due_date", "2020-01-01T00:00:00Z"));
    finding(admin, asset, Map.of("severity", "LOW"));
    MvcTestResult r =
        get(
            "/api/v1/table/"
                + F
                + "?query=due_date<javascript:gs.nowDateTime()^active=true^asset="
                + asset,
            admin);
    assertThat(r).as(body(r)).hasStatusOk();
    List<String> ids = JsonPath.read(body(r), "$.result[*].sys_id");
    assertThat(ids).containsExactly(late);
  }

  @Test
  void otherJavascriptInQueryIsRejected() {
    MvcTestResult r =
        get("/api/v1/table/" + F + "?query=short_description=javascript:gs.getUserName()", admin);
    assertThat(r).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("INVALID_QUERY");
  }

  // ---------------------------------------------------------------- Scripted REST 전이 API (1.1.0,
  // A-01 §7)

  @Test
  void transitionApiAppliesSameRulesAsTableApi() {
    String analystId = newUser("x_vuln.analyst");
    String analyst = login(analystId);
    String id = finding(admin, asset(), Map.of("severity", "LOW", "assigned_to", analystId));
    String url = "/api/v1/x/x_vuln/findings/" + id + "/transition";

    MvcTestResult ok = call(analyst, "POST", url, Map.of("state", 2));
    assertThat(ok).as(body(ok)).hasStatusOk();
    assertThat((Integer) JsonPath.read(body(ok), "$.result.state")).isEqualTo(2);
    assertThat((String) JsonPath.read(body(ok), "$.result.number")).startsWith("VUL");

    // 전이 규칙 위반: BR abort가 그대로 409
    assertAborted(
        call(analyst, "POST", url, Map.of("state", 5)),
        "State transition is not allowed: In Progress → Closed");
    // accepted는 결재로만
    assertAborted(
        call(analyst, "POST", url, Map.of("state", 6, "accept_reason", "x")), ONLY_APPROVAL);
    // 본문 검사
    MvcTestResult missing = call(analyst, "POST", url, Map.of());
    assertThat(missing).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(missing), "$.code")).isEqualTo("SCRIPTED_REST_ERROR");
    assertThat(
            call(
                analyst,
                "POST",
                "/api/v1/x/x_vuln/findings/" + UUID.randomUUID() + "/transition",
                Map.of("state", 2)))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void transitionApiRequiresAnalystRoleAndOwnAssignment() {
    String id = finding(admin, asset(), Map.of("severity", "LOW"));
    String url = "/api/v1/x/x_vuln/findings/" + id + "/transition";
    // operation roles = x_vuln.analyst
    assertThat(call(userWithRoles("x_vuln.viewer"), "POST", url, Map.of("state", 2)))
        .hasStatus(HttpStatus.FORBIDDEN);
    // 본인 할당이 아니면 state field ACL로 거부
    assertThat(call(userWithRoles("x_vuln.analyst"), "POST", url, Map.of("state", 2)))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(value(admin, F, id, "state")).isEqualTo("1");
  }

  // ---------------------------------------------------------------- 다국어 (P-19)

  @Test
  void koreanUserSeesTheAppInKorean() {
    String id = finding(admin, asset(), Map.of("severity", "LOW"));
    String ko = userWithRoles("x_vuln.admin");
    assertThat(call(ko, "PATCH", "/api/v1/auth/me", Map.of("language", "ko"))).hasStatusOk();

    String nav = body(get("/api/v1/ui/navigator", ko));
    assertThat((List<String>) JsonPath.read(nav, "$.result.applications[*].title"))
        .contains("취약점 관리");
    assertThat((List<String>) JsonPath.read(nav, "$.result.applications[*].modules[*].title"))
        .contains("내 할당", "기한 초과", "자산");

    String form = body(get("/api/v1/ui/form/" + F, ko));
    assertThat((String) JsonPath.read(form, "$.result.label")).isEqualTo("취약점");
    // 앱 필드, task에서 상속한 필드, 표준 컬럼
    assertThat((String) JsonPath.read(form, "$.result.fields.severity.label")).isEqualTo("심각도");
    assertThat((String) JsonPath.read(form, "$.result.fields.number.label")).isEqualTo("번호");
    assertThat((String) JsonPath.read(form, "$.result.fields.sys_created_on.label"))
        .isEqualTo("생성 일시");
    assertThat((List<String>) JsonPath.read(form, "$.result.fields.state.choices[*].label"))
        .containsExactly("열림", "진행 중", "해결됨", "검증됨", "종료", "위험 수용", "재개됨");
    assertThat((List<String>) JsonPath.read(form, "$.result.layout.sections[*].title"))
        .contains("상세");

    assertAborted(patch(ko, id, Map.of("state", 4)), "허용되지 않는 상태 전이입니다: 열림 → 검증됨");
  }

  // ---------------------------------------------------------------- helpers

  private static final String ONLY_APPROVAL =
      "A risk can be accepted only through the risk acceptance approval";
  private static final String WORKFLOW = "Request risk acceptance";

  private MvcTestResult requestAcceptance(String token, String id) {
    return call(
        token,
        "POST",
        "/api/v1/workflow/" + sysIdOf("sys_workflow", WORKFLOW) + "/start",
        Map.of("table", F, "sys_id", id));
  }

  private void decide(String token, String approverId, String id, String decision) {
    MvcTestResult r =
        call(
            token,
            "POST",
            "/api/v1/approval/" + approvals(TENANT, id, approverId).getFirst() + "/" + decision,
            Map.of("comments", "reviewed"));
    assertThat(r).as(body(r)).hasStatus(HttpStatus.NO_CONTENT);
  }

  private List<String> approvals(String tenant, String id, String approverId) {
    return sql(
        tenant,
        "SELECT a.sys_id::text FROM sys_approval a JOIN sys_approval_request r ON r.sys_id ="
            + " a.request WHERE a.state = 'requested' AND r.document = '"
            + id
            + "' AND a.approver = '"
            + approverId
            + "'");
  }

  private List<String> sql(String tenant, String query) {
    return tenantJdbc.inTenant(TenantKey.of(tenant), j -> j.sql(query).query(String.class).list());
  }

  private static final String PAST = "2020-01-01T00:00:00Z";

  /** 메일을 받을 수 있는 사용자 */
  private String reachable(String... roles) {
    String id = newUser(roles);
    assertThat(
            call(
                admin,
                "PATCH",
                "/api/v1/table/sys_user/" + id,
                Map.of("email", "u" + suffix() + "@example.com")))
        .hasStatusOk();
    return id;
  }

  /** 측정(저장 반영)과 기준점 알림 */
  private void runSla(String tenant) {
    runJobs(tenant, "sla.evaluate");
    runJobs(tenant, "sla.notify");
  }

  /** "상태 초과여부", 시작한 순서 */
  private List<String> measurements(String tenant, String id) {
    return sql(
        tenant,
        "SELECT state || ' ' || breached FROM sys_sla_record WHERE document = '"
            + id
            + "' ORDER BY started_at");
  }

  private List<String> mails(String tenant, String user) {
    return sql(tenant, "SELECT subject FROM sys_email WHERE recipient = '" + user + "'");
  }

  private void runWorkflows(String tenant) {
    runJobs(tenant, WORKFLOW_JOB);
  }

  /** 등록된 작업을 차례로 실행한다 */
  private void runJobs(String tenant, String type) {
    TenantKey key = TenantKey.of(tenant);
    JobHandler handler =
        handlers.stream().filter(h -> h.type().equals(type)).findFirst().orElseThrow();
    for (int guard = 0; guard < 100; guard++) {
      List<Map<String, Object>> ready =
          tenantJdbc.inTenant(
              key,
              j ->
                  j.sql(
                          "SELECT sys_id, payload::text AS payload, sys_created_by AS actor FROM"
                              + " sys_job WHERE state = 'ready' AND type = ? ORDER BY sequence LIMIT 1")
                      .param(type)
                      .query()
                      .listOfRows());
      if (ready.isEmpty()) {
        return;
      }
      Map<String, Object> row = ready.getFirst();
      String actor = (String) row.get("actor");
      Job job =
          new Job(
              (UUID) row.get("sys_id"),
              type,
              type,
              (String) row.get("payload"),
              UUID.randomUUID(),
              1,
              1,
              null,
              actor,
              null,
              0,
              null);
      tenantJdbc.inTenant(
          key,
          j -> {
            handler.run(RecordContext.system(key, actor), job);
            return j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?")
                .param(row.get("sys_id"))
                .update();
          });
    }
    throw new AssertionError("jobs did not finish");
  }

  private void assertAborted(MvcTestResult r, String message) {
    assertThat(r).as(body(r)).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("RECORD_ABORTED");
    assertThat((String) JsonPath.read(body(r), "$.detail")).isEqualTo(message);
  }

  private String asset() {
    return create(admin, "x_vuln_asset", Map.of("name", "srv-" + suffix(), "asset_type", "host"));
  }

  private Map<String, Object> base(String asset, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("short_description", "finding " + suffix());
    v.put("asset", asset);
    v.putAll(extra);
    return v;
  }

  private String finding(String token, String asset, Map<String, Object> extra) {
    return create(token, F, base(asset, extra));
  }

  private int count(String query) {
    return ((List<?>)
            JsonPath.read(body(get("/api/v1/table/" + F + "?query=" + query, admin)), "$.result"))
        .size();
  }

  private String newUser(String... roles) {
    String name = "u_" + suffix();
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", USER_PW));
    for (String role : roles) {
      create(
          admin, "sys_user_has_role", Map.of("user", id, "role", sysIdOf("sys_user_role", role)));
    }
    return id;
  }

  private String login(String userId) {
    String name = value(admin, "sys_user", userId, "user_name");
    return TestLogin.bearer(mvc, TENANT, name, USER_PW);
  }

  private String userWithRoles(String... roles) {
    return login(newUser(roles));
  }

  private String sysIdOf(String table, String name) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=name=" + name, admin)), "$.result[0].sys_id");
  }

  private String value(String token, String table, String id, String field) {
    MvcTestResult r = get("/api/v1/table/" + table + "/" + id, token);
    assertThat(r).as(body(r)).hasStatusOk();
    Object v = JsonPath.read(body(r), "$.result." + field);
    return v == null ? null : String.valueOf(v);
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = post(token, table, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult post(String token, String table, Map<String, Object> values) {
    return call(token, "POST", "/api/v1/table/" + table, values);
  }

  private MvcTestResult patch(String token, String id, Map<String, Object> values) {
    return call(token, "PATCH", "/api/v1/table/" + F + "/" + id, values);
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
