package com.vulnops.platform.approval;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-23 결재 엔진 (M8.3a 1단계): 결재선 진행, 규칙, 결정 권한, 필드 잠금, 동시 결정, 결과 전달 */
@Import(ApprovalTests.Listener.class)
class ApprovalTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "approval-user-pw-1";

  /** 워크플로우 대신 결과를 받는 쪽 */
  @TestConfiguration
  static class Listener {
    static final List<ApprovalResult> RESULTS = Collections.synchronizedList(new ArrayList<>());
    static volatile boolean fail;

    @Bean
    ApprovalListener testWorkflowListener() {
      return new ApprovalListener() {
        @Override
        public String source() {
          return ApprovalService.SOURCE_WORKFLOW;
        }

        @Override
        public void onResult(RecordContext ctx, ApprovalResult result) {
          if (fail) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST, "TEST_LISTENER", Msg.of("server.approval.closed"));
          }
          RESULTS.add(result);
        }
      };
    }
  }

  /** 알림 작업은 테스트가 직접 실행한다. 링크를 만들 주소 */
  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
    r.add("vulnops.site.public-url", () -> "https://vulnops.example");
  }

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired ApprovalService approvals;
  @Autowired List<com.vulnops.platform.job.JobHandler> handlers;

  private String admin;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    Listener.fail = false;
  }

  @Test
  void stepsRunInOrderAndFollowTheirRules() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID b = user("b", "admin");
    UUID c = user("c", "admin");
    UUID d = user("d", "admin");
    UUID e = user("e", "admin");
    String group = group(c, d);
    String template = template("description");
    line(template, 1, "approve", "user", userName(a) + "," + userName(b), "all", null);
    line(template, 2, "approve", "group", group, "one", null);
    line(template, 3, "cc", "user", userName(e), "one", null);
    UUID doc = document("desc");

    String token = login(requester);
    String request = request(template, doc, token);
    Map<String, Object> view = document(request, token);
    assertThat((String) JsonPath.read(view, "$.number")).startsWith("APR");
    assertThat((String) JsonPath.read(view, "$.snapshot.description.value")).isEqualTo("desc");
    assertThat(states(request)).containsExactly("requested", "requested");

    decide(a, request, true, null);
    assertThat(lineState(request, 1)).isEqualTo("pending"); // 모두 승인해야 한다
    decide(b, request, true, null);
    assertThat(lineState(request, 1)).isEqualTo("approved");
    assertThat(approverStates(request, 2)).containsOnly("requested").hasSize(2);
    // 내 결재함
    MvcTestResult todo = send("GET", "/api/v1/approval/inbox?box=todo", null, login(c));
    assertThat(JsonPath.<List<String>>read(body(todo), "$.result.items[*].request"))
        .contains(request);

    decide(c, request, true, "ok");
    assertThat(approverStates(request, 2))
        .containsExactlyInAnyOrder("approved", "no_longer_required");
    assertThat(approverStates(request, 3)).containsExactly("cc");
    assertThat(requestState(request)).isEqualTo("approved");
    MvcTestResult cc = send("GET", "/api/v1/approval/inbox?box=cc", null, login(e));
    assertThat(JsonPath.<List<String>>read(body(cc), "$.result.items[*].request"))
        .contains(request);
  }

  @Test
  void rejectionFollowsTheRejectRuleAndNeedsAComment() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID b = user("b", "admin");
    UUID c = user("c", "admin");
    String template = template(null);
    String line =
        line(
            template,
            1,
            "approve",
            "user",
            userName(a) + "," + userName(b) + "," + userName(c),
            "count",
            2);
    patch("sys_approval_template_line/" + line, Map.of("reject_rule", "impossible"));
    String request = request(template, document("x"), login(requester));

    MvcTestResult noComment =
        send("POST", "/api/v1/approval/" + mine(a, request) + "/reject", Map.of(), login(a));
    assertThat(noComment.getResponse().getStatus()).isEqualTo(400);
    decide(a, request, false, "no");
    assertThat(requestState(request)).isEqualTo("pending"); // 아직 2명이 승인할 수 있다
    decide(b, request, false, "no");
    assertThat(requestState(request)).isEqualTo("rejected");
    assertThat(approverStates(request, 1))
        .containsExactlyInAnyOrder("rejected", "rejected", "no_longer_required");
  }

  @Test
  void onlyTheApproverDecidesAndOnlyWhenTheyCanReadTheRecord() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID plain = user("plain", null);
    String template = template(null);
    line(template, 1, "approve", "user", userName(requester) + "," + userName(a), "all", null);
    String request = request(template, document("x"), login(requester));
    // 요청자는 명단에서 빠진다
    assertThat(approverStates(request, 1)).hasSize(1);
    String approval = mine(a, request);

    // admin도 대신 결재할 수 없다
    assertThat(
            send("POST", "/api/v1/approval/" + approval + "/approve", Map.of(), admin)
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    // 가장 중에는 결재할 수 없다
    MvcTestResult imp =
        send("POST", "/api/v1/auth/impersonate", Map.of("user", a.toString()), admin);
    assertThat(imp).hasStatusOk();
    String impersonated = "Bearer " + JsonPath.read(body(imp), "$.result.access_token");
    assertThat(
            send("POST", "/api/v1/approval/" + approval + "/approve", Map.of(), impersonated)
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD); // 가장하면 admin 세션이 바뀐다
    // 결정은 Table API로 바꿀 수 없다
    assertThat(
            send(
                    "PATCH",
                    "/api/v1/table/sys_approval/" + approval,
                    Map.of("state", "approved"),
                    admin)
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(
            send("POST", "/api/v1/table/sys_approval_request", Map.of("template", template), admin)
                .getResponse()
                .getStatus())
        .isEqualTo(403);

    // 읽을 수 없는 사람은 결재자가 되지 않는다: 첫 차수가 비면 요청 거부
    String other = template(null);
    line(other, 1, "approve", "user", userName(plain), "one", null);
    MvcTestResult refused =
        send(
            "POST",
            "/api/v1/approval",
            Map.of("template", other, "table", "sys_user_group", "document", document("y")),
            login(requester));
    assertThat(refused.getResponse().getStatus()).as(body(refused)).isEqualTo(400);
    assertThat(body(refused)).contains("APPROVAL_NO_APPROVERS");

    // 결정할 때 읽을 수 없으면 거부
    removeRoles(a);
    assertThat(
            send("POST", "/api/v1/approval/" + approval + "/approve", Map.of(), login(a))
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(requestState(request)).isEqualTo("pending");
  }

  @Test
  void fieldsUnderApprovalAreLockedUntilWithdrawn() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    String template = template("description");
    line(template, 1, "approve", "user", userName(a), "one", null);
    UUID doc = document("before");
    String token = login(requester);
    String request = request(template, doc, token);

    MvcTestResult locked =
        send("PATCH", "/api/v1/table/sys_user_group/" + doc, Map.of("description", "after"), admin);
    assertThat(locked.getResponse().getStatus()).as(body(locked)).isEqualTo(409);
    assertThat(body(locked)).contains("APPROVAL_LOCKED").contains("description");
    patch("sys_user_group/" + doc, Map.of("name", unique("renamed"))); // 보이지 않는 필드는 바꿀 수 있다

    // 같은 양식으로 두 번 요청할 수 없다
    MvcTestResult again =
        send(
            "POST",
            "/api/v1/approval",
            Map.of("template", template, "table", "sys_user_group", "document", doc),
            token);
    assertThat(again.getResponse().getStatus()).isEqualTo(409);

    assertThat(
            send("POST", "/api/v1/approval/" + request + "/withdraw", null, login(a))
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(
            send("POST", "/api/v1/approval/" + request + "/withdraw", null, token)
                .getResponse()
                .getStatus())
        .isEqualTo(204);
    assertThat(requestState(request)).isEqualTo("withdrawn");
    assertThat(approverStates(request, 1)).containsExactly("cancelled");
    patch("sys_user_group/" + doc, Map.of("description", "after"));
  }

  @Test
  void onlyTheFirstOfConcurrentDecisionsCounts() throws Exception {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID b = user("b", "admin");
    String template = template(null);
    line(template, 1, "approve", "user", userName(a) + "," + userName(b), "one", null);
    String request = request(template, document("x"), login(requester));
    UUID approvalA = UUID.fromString(mine(a, request));
    UUID approvalB = UUID.fromString(mine(b, request));

    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Integer>> results = new ArrayList<>();
      for (var pair : List.of(Map.entry(a, approvalA), Map.entry(b, approvalB))) {
        results.add(
            pool.submit(() -> {
              start.await();
              try {
                approvals.decide(context(pair.getKey()), pair.getValue(), true, null);
                return 204;
              } catch (ApiException ex) {
                return ex.status().value();
              }
            }));
      }
      start.countDown();
      List<Integer> codes = new ArrayList<>();
      for (Future<Integer> f : results) {
        codes.add(f.get());
      }
      assertThat(codes).containsExactlyInAnyOrder(204, 409);
    } finally {
      pool.shutdownNow();
    }
    assertThat(approverStates(request, 1))
        .containsExactlyInAnyOrder("approved", "no_longer_required");
    assertThat(requestState(request)).isEqualTo("approved");
  }

  @Test
  void resultIsPassedInTheSameTransaction() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    String template = template(null);
    patch("sys_approval_template/" + template, Map.of("manual", false));
    line(template, 1, "approve", "user", userName(a), "one", null);
    UUID doc = document("x");
    // 워크플로우 전용 양식은 화면에서 요청할 수 없다
    MvcTestResult manual =
        send(
            "POST",
            "/api/v1/approval",
            Map.of("template", template, "table", "sys_user_group", "document", doc),
            login(requester));
    assertThat(manual.getResponse().getStatus()).isEqualTo(400);

    UUID ref = UUID.randomUUID();
    UUID request =
        approvals.request(
            context(requester),
            new ApprovalService.NewRequest(
                UUID.fromString(template),
                "sys_user_group",
                doc,
                null,
                ApprovalService.SOURCE_WORKFLOW,
                ref));
    Listener.fail = true;
    MvcTestResult failed =
        send(
            "POST",
            "/api/v1/approval/" + mine(a, request.toString()) + "/approve",
            Map.of(),
            login(a));
    assertThat(failed.getResponse().getStatus()).isEqualTo(400);
    assertThat(approverStates(request.toString(), 1)).containsExactly("requested");
    assertThat(requestState(request.toString())).isEqualTo("pending");

    Listener.fail = false;
    decide(a, request.toString(), true, "fine");
    ApprovalResult result =
        Listener.RESULTS.stream()
            .filter(r -> r.request().equals(request))
            .findFirst()
            .orElseThrow();
    assertThat(result.state()).isEqualTo("approved");
    assertThat(result.sourceRef()).isEqualTo(ref);
    assertThat(result.lastApprover()).isEqualTo(a);
    assertThat(result.comments()).isEqualTo("fine");
  }

  @Test
  void emptyLaterStepWaitsForAdminAndDeletingTheRecordCancels() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID b = user("b", "admin");
    String template = template(null);
    line(template, 1, "approve", "user", userName(a), "one", null);
    line(template, 2, "approve", "field", "manager", "one", null);
    UUID doc = document("x");
    String request = request(template, doc, login(requester));
    decide(a, request, true, null);
    assertThat(lineState(request, 2)).isEqualTo("no_approvers");
    assertThat(requestState(request)).isEqualTo("pending");

    String line2 = lineId(request, 2);
    MvcTestResult assigned =
        send(
            "POST",
            "/api/v1/approval/line/" + line2 + "/assign",
            Map.of("approvers", List.of(b.toString())),
            admin);
    assertThat(assigned.getResponse().getStatus()).as(body(assigned)).isEqualTo(204);
    assertThat(approverStates(request, 2)).containsExactly("requested");

    records.delete(SYSTEM, "sys_user_group", doc, null);
    assertThat(requestState(request)).isEqualTo("cancelled");
    assertThat(approverStates(request, 2)).containsExactly("cancelled");
  }

  @Test
  void templatesAreValidatedCapturedAndProtected() {
    String template = template(null);
    MvcTestResult bad =
        send(
            "POST",
            "/api/v1/table/sys_approval_template_line",
            Map.of(
                "template",
                template,
                "order",
                1,
                "approver_type",
                "user",
                "approvers",
                "nobody-" + unique("x")),
            admin);
    assertThat(bad.getResponse().getStatus()).isEqualTo(400);
    assertThat(body(bad)).contains("approvers");
    MvcTestResult badField =
        send(
            "POST",
            "/api/v1/table/sys_approval_template",
            Map.of("name", unique("t"), "table_name", "sys_user_group", "fields", "nope"),
            admin);
    assertThat(badField.getResponse().getStatus()).isEqualTo(400);
    assertThat(count("sys_update_entry WHERE target_sys_id = '" + template + "'")).isPositive();

    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    line(template, 1, "approve", "user", userName(a), "one", null);
    request(template, document("x"), login(requester));
    assertThat(
            send("DELETE", "/api/v1/table/sys_approval_template/" + template, null, admin)
                .getResponse()
                .getStatus())
        .isEqualTo(409);
  }

  // ---------------------------------------------------------------- 도우미

  // ---------------------------------------------------------------- 2단계: 알림, 기한, 결재 탭

  @Test
  void defaultNotificationsGoOutAfterEachStepAndOnlyAfterCommit() {
    runJobs(); // 앞 테스트가 남긴 알림
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID b = user("b", "admin");
    UUID e = user("e", "admin");
    String template = template(null);
    line(template, 1, "approve", "user", userName(a), "one", null);
    line(template, 2, "cc", "user", userName(e), "one", null);
    String request = request(template, document("n"), login(requester));
    runJobs();
    String number =
        text("SELECT number FROM sys_approval_request WHERE sys_id = '" + request + "'");
    assertThat(mails(a, "approval.requested")).singleElement().asString().contains(number);
    assertThat(
            list(
                "SELECT m.body_html FROM sys_email m JOIN sysevent_email_action n ON n.sys_id ="
                    + " m.notification WHERE m.recipient = '"
                    + a
                    + "' AND n.name = 'approval.requested'"))
        .singleElement()
        .asString()
        .contains("https://vulnops.example/app/approvals/" + request);

    decide(a, request, true, "fine");
    runJobs();
    assertThat(mails(e, "approval.cc")).hasSize(1);
    assertThat(mails(requester, "approval.approved")).singleElement().asString().contains(number);

    // 회수하면 아직 결정하지 않은 결재자에게 간다
    String all = template(null);
    line(all, 1, "approve", "user", userName(a) + "," + userName(b), "all", null);
    String second = request(all, document("w"), login(requester));
    decide(a, second, true, null);
    MvcTestResult withdrawn =
        send("POST", "/api/v1/approval/" + second + "/withdraw", null, login(requester));
    assertThat(withdrawn.getResponse().getStatus()).as(body(withdrawn)).isEqualTo(204);
    runJobs();
    assertThat(mails(b, "approval.withdrawn")).hasSize(1);
    assertThat(mails(a, "approval.withdrawn")).isEmpty();

    // 반려 알림에는 의견이 들어간다
    String third = request(template, document("r"), login(requester));
    decide(a, third, false, "need more detail");
    runJobs();
    assertThat(mails(requester, "approval.rejected")).hasSize(1);
    assertThat(
            list(
                "SELECT m.body_html FROM sys_email m JOIN sysevent_email_action n ON n.sys_id ="
                    + " m.notification WHERE m.recipient = '"
                    + requester
                    + "' AND n.name = 'approval.rejected'"))
        .singleElement()
        .asString()
        .contains("need more detail");

    // 거부된 요청은 알림 작업도 남기지 않는다 (같은 트랜잭션)
    long jobs = count("sys_job WHERE type = 'approval_notify'");
    String empty = template(null);
    line(empty, 1, "approve", "field", "manager", "one", null);
    MvcTestResult refused =
        send(
            "POST",
            "/api/v1/approval",
            Map.of("template", empty, "table", "sys_user_group", "document", document("x")),
            login(requester));
    assertThat(refused).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(count("sys_job WHERE type = 'approval_notify'")).isEqualTo(jobs);
  }

  @Test
  void overdueStepIsRemindedOnceAndNeverDecidedAutomatically() {
    runJobs();
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    String template = template(null);
    String l = line(template, 1, "approve", "user", userName(a), "one", null);
    patch("sys_approval_template_line/" + l, Map.of("due_hours", 2));
    String request = request(template, document("d"), login(requester));
    assertThat(text("SELECT due_on::text FROM sys_approval_line WHERE request = '" + request + "'"))
        .isNotNull();
    // 기한을 과거로 (테스트용 직접 SQL)
    tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "UPDATE sys_approval_line SET due_on = now() - interval '1 minute' WHERE"
                        + " request = ?::uuid")
                .param(request)
                .update());
    runDue();
    runDue();
    runJobs();
    assertThat(mails(a, "approval.overdue")).hasSize(1);
    assertThat(lineState(request, 1)).isEqualTo("pending");
    assertThat(requestState(request)).isEqualTo("pending");
    MvcTestResult todo = send("GET", "/api/v1/approval/inbox?box=todo", null, login(a));
    assertThat(
            JsonPath.<List<Boolean>>read(
                body(todo), "$.result.items[?(@.request == '" + request + "')].overdue"))
        .containsExactly(true);
    assertThat((Object) JsonPath.read(document(request, login(requester)), "$.lines[0].overdueOn"))
        .isNotNull();
  }

  @Test
  void dueTimeCountsWorkingHoursAndStaysWhenTheHolidayChanges() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    String hours =
        java.util.stream.Stream.of("mon", "tue", "wed", "thu", "fri", "sat", "sun")
            .map(d -> "\"" + d + "\": [[\"00:00\", \"24:00\"]]")
            .collect(java.util.stream.Collectors.joining(",", "{", "}"));
    String key = UUID.randomUUID().toString();
    String calendar =
        create(
            "sys_work_calendar", Map.of("name", "cal " + key, "time_zone", "UTC", "hours", hours));
    String holidays = create("sys_holiday_calendar", Map.of("name", "hol " + key));
    create(
        "sys_work_calendar_holidays",
        Map.of("work_calendar", calendar, "holiday_calendar", holidays));
    var today = OffsetDateTime.now(ZoneOffset.UTC).toLocalDate();
    String holiday =
        create(
            "sys_holiday",
            Map.of(
                "calendar",
                holidays,
                "name",
                "Closed",
                "start_date",
                today.toString(),
                "end_date",
                today.plusDays(1).toString()));
    String template = template(null);
    String l = line(template, 1, "approve", "user", userName(a), "one", null);
    patch("sys_approval_template_line/" + l, Map.of("due_hours", 3, "calendar", calendar));

    String request = request(template, document("d"), login(requester));
    String due =
        "SELECT (due_on = TIMESTAMPTZ '"
            + today.plusDays(2)
            + " 03:00:00+00')::text FROM sys_approval_line WHERE request = '"
            + request
            + "'";
    assertThat(text(due)).isEqualTo("true");
    // 이미 정한 기한은 휴일을 바꿔도 그대로다
    patch("sys_holiday/" + holiday, Map.of("end_date", today.toString()));
    assertThat(text(due)).isEqualTo("true");

    MvcTestResult used = send("DELETE", "/api/v1/table/sys_work_calendar/" + calendar, null, admin);
    assertThat(used).hasStatus(HttpStatus.CONFLICT);
    assertThat(body(used)).contains("approval template");
  }

  @Test
  void recordTabShowsTemplatesAndOnlyDocumentsIAmPartOf() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID other = user("other", "itil");
    String fixed = template("description");
    line(fixed, 1, "approve", "user", userName(a), "one", null);
    String choose = template(null);
    line(choose, 1, "approve", "requester", null, "one", null);
    UUID doc = document("before");
    String token = login(requester);

    MvcTestResult tab = send("GET", "/api/v1/approval/record/sys_user_group/" + doc, null, token);
    assertThat(tab).as(body(tab)).hasStatusOk();
    assertThat(JsonPath.<List<String>>read(body(tab), "$.result.templates[*].sysId"))
        .contains(fixed, choose);
    assertThat(
            JsonPath.<List<Integer>>read(
                body(tab), "$.result.templates[?(@.sysId == '" + choose + "')].choose[0]"))
        .containsExactly(1);
    String request = request(fixed, doc, token);
    tab = send("GET", "/api/v1/approval/record/sys_user_group/" + doc, null, token);
    assertThat(JsonPath.<List<String>>read(body(tab), "$.result.documents[*].request"))
        .containsExactly(request);
    tab = send("GET", "/api/v1/approval/record/sys_user_group/" + doc, null, login(a));
    assertThat(JsonPath.<List<String>>read(body(tab), "$.result.documents[*].approval"))
        .containsExactly(mine(a, request));
    // 대상 레코드를 읽을 수 없는 사람에게는 탭이 없다 (있는지도 알리지 않는다)
    assertThat(send("GET", "/api/v1/approval/record/sys_user_group/" + doc, null, login(other)))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(
            send("GET", "/api/v1/approval/record/sys_user_group/" + UUID.randomUUID(), null, token))
        .hasStatus(HttpStatus.NOT_FOUND);

    // 폼 번들의 결재 탭
    MvcTestResult form = send("GET", "/api/v1/ui/form/sys_user_group?sys_id=" + doc, null, token);
    assertThat((Boolean) JsonPath.read(body(form), "$.result.tabs.approval")).isTrue();
    form = send("GET", "/api/v1/ui/form/sys_user_group", null, token);
    assertThat((Boolean) JsonPath.read(body(form), "$.result.tabs.approval")).isFalse();
    form = send("GET", "/api/v1/ui/form/sys_user?sys_id=" + a, null, admin);
    assertThat((Boolean) JsonPath.read(body(form), "$.result.tabs.approval")).isFalse();

    // 결재 문서는 요청 시점 값과 지금 값을 함께 보여 준다
    send("POST", "/api/v1/approval/" + request + "/withdraw", null, token);
    patch("sys_user_group/" + doc, Map.of("description", "after"));
    Map<String, Object> view = document(request, token);
    assertThat((String) JsonPath.read(view, "$.snapshot.description.value")).isEqualTo("before");
    assertThat((String) JsonPath.read(view, "$.current.description.value")).isEqualTo("after");
    assertThat((Boolean) JsonPath.read(view, "$.recordReadable")).isTrue();
  }

  @Test
  void usersWithoutRolesCanUseTheirInbox() {
    UUID plain = user("plain", null);
    String token = login(plain);
    for (String box : List.of("todo", "requested", "done", "cc")) {
      assertThat(send("GET", "/api/v1/approval/inbox?box=" + box, null, token)).hasStatusOk();
    }
    assertThat(send("GET", "/api/v1/approval/inbox/count", null, token)).hasStatusOk();
  }

  /** 받은 사람의 알림 메일 제목 */
  @Test
  void delegationRulesAreEnforcedWhenSaving() {
    UUID owner = user("own", null);
    UUID other = user("oth", null);
    UUID delegate = user("dlg", null);
    String token = login(owner);
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

    // user를 비우면 본인 위임
    MvcTestResult ok =
        send(
            "POST",
            "/api/v1/table/sys_approval_delegate",
            delegation(null, delegate, now.minusHours(1), now.plusHours(1)),
            token);
    assertThat(ok.getResponse().getStatus()).as(body(ok)).isEqualTo(201);
    String id = JsonPath.read(body(ok), "$.result.sys_id");
    assertThat(text("SELECT \"user\"::text FROM sys_approval_delegate WHERE sys_id = '" + id + "'"))
        .isEqualTo(owner.toString());

    // 다른 사람 것은 만들 수 없다 (admin은 된다)
    MvcTestResult forOther =
        send(
            "POST",
            "/api/v1/table/sys_approval_delegate",
            delegation(other, delegate, now, now.plusHours(1)),
            token);
    assertThat(forOther.getResponse().getStatus()).isEqualTo(403);
    MvcTestResult byAdmin =
        send(
            "POST",
            "/api/v1/table/sys_approval_delegate",
            delegation(other, delegate, now, now.plusHours(1)),
            admin);
    assertThat(byAdmin.getResponse().getStatus()).as(body(byAdmin)).isEqualTo(201);

    // 자기 자신에게, 끝이 시작보다 앞이면 거부
    MvcTestResult self =
        send(
            "POST",
            "/api/v1/table/sys_approval_delegate",
            delegation(null, owner, now, now.plusHours(1)),
            token);
    assertThat(self.getResponse().getStatus()).isEqualTo(400);
    MvcTestResult backwards =
        send(
            "POST",
            "/api/v1/table/sys_approval_delegate",
            delegation(null, delegate, now, now.minusHours(1)),
            token);
    assertThat(backwards.getResponse().getStatus()).isEqualTo(400);

    // 위임받은 사람은 읽고, 관계없는 사람은 읽지 못한다
    String path = "/api/v1/table/sys_approval_delegate/" + id;
    assertThat(send("GET", path, null, login(delegate))).hasStatusOk();
    assertThat(send("GET", path, null, login(other)).getResponse().getStatus()).isEqualTo(404);
    // 위임받은 사람은 고치지 못한다
    MvcTestResult hijack =
        send("PATCH", path, Map.of("ends", now.plusDays(30).toString()), login(delegate));
    assertThat(hijack.getResponse().getStatus()).isIn(403, 404);
    // 업무 데이터라 Update Set에 캡처되지 않는다
    assertThat(count("sys_update_entry WHERE name LIKE '%" + id + "%'")).isZero();
  }

  @Test
  void delegateDecidesOnlyDuringThePeriodAndTheOriginalApproverIsKept() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID d = user("d", "admin");
    UUID e = user("e", "admin");
    String template = template(null);
    line(template, 1, "approve", "user", userName(a), "one", null);
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    // 지난 위임은 효력이 없다
    String expired =
        create("sys_approval_delegate", delegation(a, e, now.minusHours(3), now.minusHours(1)));
    assertThat(expired).isNotNull();
    create("sys_approval_delegate", delegation(a, d, now.minusHours(1), now.plusHours(1)));
    // 위임을 다시 위임해도 넘어가지 않는다 (한 단계만)
    create("sys_approval_delegate", delegation(d, e, now.minusHours(1), now.plusHours(1)));

    String request = request(template, document("x"), login(requester));
    String approval = mine(a, request);
    // 결재 요청 알림은 대결자에게도 간다
    runJobs();
    assertThat(mails(d, "approval.requested")).isNotEmpty();

    MvcTestResult todo = send("GET", "/api/v1/approval/inbox?box=todo", null, login(d));
    assertThat(JsonPath.<List<String>>read(body(todo), "$.result.items[*].approval"))
        .contains(approval);
    assertThat(
            JsonPath.<List<String>>read(
                body(todo), "$.result.items[?(@.approval == '" + approval + "')].onBehalfOf"))
        .containsExactly("a-user");
    assertThat((String) JsonPath.read(document(request, login(d)), "$.myApproval"))
        .isEqualTo(approval);

    MvcTestResult byE =
        send("POST", "/api/v1/approval/" + approval + "/approve", Map.of(), login(e));
    assertThat(byE.getResponse().getStatus()).isEqualTo(403);

    MvcTestResult byD =
        send("POST", "/api/v1/approval/" + approval + "/approve", Map.of(), login(d));
    assertThat(byD.getResponse().getStatus()).as(body(byD)).isEqualTo(204);
    assertThat(requestState(request)).isEqualTo("approved");
    assertThat(text("SELECT approver::text FROM sys_approval WHERE sys_id = '" + approval + "'"))
        .isEqualTo(a.toString());
    assertThat(text("SELECT decided_by::text FROM sys_approval WHERE sys_id = '" + approval + "'"))
        .isEqualTo(d.toString());
    Map<String, Object> view = document(request, login(requester));
    assertThat((String) JsonPath.read(view, "$.lines[0].approvers[0].decidedByName"))
        .isEqualTo("d-user");
    MvcTestResult done = send("GET", "/api/v1/approval/inbox?box=done", null, login(d));
    assertThat(JsonPath.<List<String>>read(body(done), "$.result.items[*].request"))
        .contains(request);
  }

  @Test
  void delegateCannotDecideAfterThePeriodEnds() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID d = user("d", "admin");
    String template = template(null);
    line(template, 1, "approve", "user", userName(a), "one", null);
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    String delegation =
        create("sys_approval_delegate", delegation(a, d, now.minusHours(1), now.plusHours(1)));
    String request = request(template, document("x"), login(requester));
    String approval = mine(a, request);
    // 기간을 끝낸다
    patch("sys_approval_delegate/" + delegation, Map.of("ends", now.minusMinutes(1).toString()));

    MvcTestResult late =
        send("POST", "/api/v1/approval/" + approval + "/approve", Map.of(), login(d));
    assertThat(late.getResponse().getStatus()).isEqualTo(403);
    MvcTestResult todo = send("GET", "/api/v1/approval/inbox?box=todo", null, login(d));
    assertThat(JsonPath.<List<String>>read(body(todo), "$.result.items[*].approval"))
        .doesNotContain(approval);
    decide(a, request, true, null);
    assertThat(requestState(request)).isEqualTo("approved");
  }

  @Test
  void finalApprovalOnlyOnStepsThatAllowIt() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID b = user("b", "admin");
    UUID c = user("c", "admin");
    UUID e = user("e", "admin");
    String template = template(null);
    line(template, 1, "approve", "user", userName(a), "one", null);
    String second = line(template, 2, "approve", "user", userName(b), "one", null);
    patch("sys_approval_template_line/" + second, Map.of("allow_final", true));
    line(template, 3, "approve", "user", userName(c), "one", null);
    line(template, 4, "cc", "user", userName(e), "one", null);
    // 전결은 결재 칸에서만
    String agree = line(template, 5, "agree", "user", userName(c), "one", null);
    MvcTestResult invalid =
        send(
            "PATCH",
            "/api/v1/table/sys_approval_template_line/" + agree,
            Map.of("allow_final", true),
            admin);
    assertThat(invalid.getResponse().getStatus()).isEqualTo(400);

    String request = request(template, document("x"), login(requester));
    MvcTestResult notAllowed =
        send("POST", "/api/v1/approval/" + mine(a, request) + "/final_approve", Map.of(), login(a));
    assertThat(notAllowed.getResponse().getStatus()).isEqualTo(400);
    assertThat((Boolean) JsonPath.read(document(request, login(a)), "$.canFinal")).isFalse();
    decide(a, request, true, null);

    assertThat((Boolean) JsonPath.read(document(request, login(b)), "$.canFinal")).isTrue();
    String approval = mine(b, request);
    MvcTestResult fin =
        send("POST", "/api/v1/approval/" + approval + "/final_approve", Map.of(), login(b));
    assertThat(fin.getResponse().getStatus()).as(body(fin)).isEqualTo(204);
    assertThat(requestState(request)).isEqualTo("approved");
    assertThat(approverStates(request, 2)).containsExactly("final_approved");
    assertThat(lineState(request, 3)).isEqualTo("skipped");
    assertThat(approverStates(request, 3)).isEmpty();
    // 참조 칸은 그대로 알린다
    assertThat(lineState(request, 4)).isEqualTo("notified");
    assertThat(lineState(request, 5)).isEqualTo("skipped");
  }

  @Test
  void agreementObjectionRejectsOrContinuesAsTheTemplateSays() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID b = user("b", "admin");
    // 기본: 반대하면 반려
    String rejecting = template(null);
    line(rejecting, 1, "agree", "user", userName(a), "one", null);
    line(rejecting, 2, "approve", "user", userName(b), "one", null);
    String first = request(rejecting, document("x"), login(requester));
    MvcTestResult noComment =
        send("POST", "/api/v1/approval/" + mine(a, first) + "/reject", Map.of(), login(a));
    assertThat(noComment.getResponse().getStatus()).isEqualTo(400);
    decide(a, first, false, "disagree");
    assertThat(requestState(first)).isEqualTo("rejected");
    assertThat(lineState(first, 2)).isEqualTo("cancelled");

    // 반대해도 진행
    String continuing = template(null);
    String agree = line(continuing, 1, "agree", "user", userName(a), "one", null);
    patch("sys_approval_template_line/" + agree, Map.of("agree_continue", true));
    line(continuing, 2, "approve", "user", userName(b), "one", null);
    String second = request(continuing, document("y"), login(requester));
    decide(a, second, false, "disagree, but go ahead");
    assertThat(lineState(second, 1)).isEqualTo("opposed");
    assertThat(requestState(second)).isEqualTo("pending");
    decide(b, second, true, null);
    assertThat(requestState(second)).isEqualTo("approved");
    Map<String, Object> view = document(second, login(requester));
    assertThat((String) JsonPath.read(view, "$.lines[0].approvers[0].comments"))
        .isEqualTo("disagree, but go ahead");

    // "반대해도 진행"은 합의 칸에서만
    String approveLine = line(continuing, 3, "approve", "user", userName(b), "one", null);
    MvcTestResult invalid =
        send(
            "PATCH",
            "/api/v1/table/sys_approval_template_line/" + approveLine,
            Map.of("agree_continue", true),
            admin);
    assertThat(invalid.getResponse().getStatus()).isEqualTo(400);
  }

  @Test
  void bulkApprovalProcessesEachAndReportsFailures() {
    UUID requester = user("req", "admin");
    UUID a = user("a", "admin");
    UUID b = user("b", "admin");
    String template = template(null);
    line(template, 1, "approve", "user", userName(a) + "," + userName(b), "one", null);
    String first = request(template, document("x"), login(requester));
    String second = request(template, document("y"), login(requester));
    String mine1 = mine(a, first);
    String mine2 = mine(a, second);
    String notMine = mine(b, second);
    // b가 먼저 승인한 문서의 a 요청은 이미 끝났다
    String third = request(template, document("z"), login(requester));
    String closed = mine(a, third);
    decide(b, third, true, null);

    MvcTestResult r =
        send(
            "POST",
            "/api/v1/approval/bulk_approve",
            Map.of("approvals", List.of(mine1, closed, mine2, notMine)),
            login(a));
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat(JsonPath.<List<Boolean>>read(body(r), "$.result.results[*].ok"))
        .containsExactly(true, false, true, false);
    assertThat((String) JsonPath.read(body(r), "$.result.results[1].code"))
        .isEqualTo("APPROVAL_DECIDED");
    assertThat((String) JsonPath.read(body(r), "$.result.results[1].message")).isNotBlank();
    assertThat(requestState(first)).isEqualTo("approved");
    assertThat(requestState(second)).isEqualTo("approved");

    MvcTestResult empty =
        send("POST", "/api/v1/approval/bulk_approve", Map.of("approvals", List.of()), login(a));
    assertThat(empty.getResponse().getStatus()).isEqualTo(400);
  }

  private static Map<String, Object> delegation(
      UUID user, UUID delegate, OffsetDateTime starts, OffsetDateTime ends) {
    Map<String, Object> v = new HashMap<>();
    if (user != null) {
      v.put("user", user);
    }
    v.put("delegate", delegate);
    v.put("starts", starts.toString());
    v.put("ends", ends.toString());
    return v;
  }

  private List<String> mails(UUID recipient, String notification) {
    return list(
        "SELECT m.subject FROM sys_email m JOIN sysevent_email_action n ON n.sys_id ="
            + " m.notification WHERE m.recipient = '"
            + recipient
            + "' AND n.name = '"
            + notification
            + "'");
  }

  private void runDue() {
    run(ApprovalDueJob.TYPE, "{}", "system");
  }

  /** 테스트에는 작업 실행기가 돌지 않으므로 결재 알림 작업을 직접 실행한다 */
  private void runJobs() {
    List<Map<String, Object>> ready =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                j.sql(
                        "SELECT sys_id, payload::text AS payload, sys_created_by AS actor FROM"
                            + " sys_job WHERE state = 'ready' AND type = ? ORDER BY sequence")
                    .param(ApprovalNotifyJob.TYPE)
                    .query()
                    .listOfRows());
    for (Map<String, Object> row : ready) {
      run(ApprovalNotifyJob.TYPE, (String) row.get("payload"), (String) row.get("actor"));
      tenantJdbc.inTenant(
          TENANT,
          j ->
              j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?")
                  .param(row.get("sys_id"))
                  .update());
    }
  }

  private void run(String type, String payload, String actor) {
    com.vulnops.platform.job.JobHandler handler =
        handlers.stream().filter(h -> h.type().equals(type)).findFirst().orElseThrow();
    com.vulnops.platform.job.Job job =
        new com.vulnops.platform.job.Job(
            UUID.randomUUID(),
            type,
            type,
            payload,
            UUID.randomUUID(),
            1,
            3,
            null,
            actor,
            null,
            0,
            null);
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          handler.run(RecordContext.system(TENANT, actor), job);
          return null;
        });
  }

  private String template(String fields) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", unique("tpl"));
    v.put("table_name", "sys_user_group");
    v.put("subject", "Approve ${name}");
    if (fields != null) {
      v.put("fields", fields);
    }
    return create("sys_approval_template", v);
  }

  private String line(
      String template,
      int order,
      String kind,
      String type,
      String approvers,
      String rule,
      Integer value) {
    Map<String, Object> v = new HashMap<>();
    v.put("template", template);
    v.put("order", order);
    v.put("kind", kind);
    v.put("approver_type", type);
    v.put("approvers", approvers);
    v.put("rule", rule);
    if (value != null) {
      v.put("rule_value", value);
    }
    return create("sys_approval_template_line", v);
  }

  private String group(UUID... members) {
    String name = unique("grp");
    UUID g = records.insert(SYSTEM, "sys_user_group", Map.of("name", name)).sysId();
    for (UUID m : members) {
      records.insert(SYSTEM, "sys_user_grmember", Map.of("user", m, "group", g));
    }
    return name;
  }

  private UUID document(String description) {
    return records
        .insert(SYSTEM, "sys_user_group", Map.of("name", unique("doc"), "description", description))
        .sysId();
  }

  private String request(String template, UUID doc, String token) {
    MvcTestResult r =
        send(
            "POST",
            "/api/v1/approval",
            Map.of("template", template, "table", "sys_user_group", "document", doc),
            token);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(201);
    return JsonPath.read(body(r), "$.result.sysId");
  }

  private Map<String, Object> document(String request, String token) {
    MvcTestResult r = send("GET", "/api/v1/approval/" + request, null, token);
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result");
  }

  private void decide(UUID who, String request, boolean approve, String comments) {
    Map<String, Object> in = new HashMap<>();
    in.put("comments", comments);
    MvcTestResult r =
        send(
            "POST",
            "/api/v1/approval/" + mine(who, request) + (approve ? "/approve" : "/reject"),
            in,
            login(who));
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(204);
  }

  /** 이 사람의 결정 대기 요청 */
  private String mine(UUID who, String request) {
    return text(
        "SELECT sys_id::text FROM sys_approval WHERE request = '"
            + request
            + "' AND approver = '"
            + who
            + "' AND state = 'requested'");
  }

  private List<String> states(String request) {
    return list(
        "SELECT state FROM sys_approval WHERE request = '" + request + "' ORDER BY sys_created_on");
  }

  private List<String> approverStates(String request, int order) {
    return list(
        "SELECT a.state FROM sys_approval a JOIN sys_approval_line l ON l.sys_id = a.line"
            + " WHERE a.request = '"
            + request
            + "' AND l.\"order\" = "
            + order);
  }

  private String lineState(String request, int order) {
    return text(
        "SELECT state FROM sys_approval_line WHERE request = '"
            + request
            + "' AND \"order\" = "
            + order);
  }

  private String lineId(String request, int order) {
    return text(
        "SELECT sys_id::text FROM sys_approval_line WHERE request = '"
            + request
            + "' AND \"order\" = "
            + order);
  }

  private String requestState(String request) {
    return text("SELECT state FROM sys_approval_request WHERE sys_id = '" + request + "'");
  }

  private UUID user(String prefix, String role) {
    String name = prefix + "-" + unique("u");
    Map<String, Object> v = new HashMap<>();
    v.put("user_name", name);
    v.put("name", prefix + "-user");
    v.put("password_hash", PASSWORD);
    v.put("email", name + "@example.com");
    UUID id = records.insert(SYSTEM, "sys_user", v).sysId();
    if (role != null) {
      UUID roleId =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql("SELECT sys_id FROM sys_user_role WHERE name = ?")
                      .param(role)
                      .query(UUID.class)
                      .single());
      records.insert(SYSTEM, "sys_user_has_role", Map.of("user", id, "role", roleId));
    }
    return id;
  }

  private void removeRoles(UUID user) {
    for (RecordData r :
        records
            .query(
                SYSTEM,
                "sys_user_has_role",
                com.vulnops.platform.record.query.EncodedQuery.parse("user=" + user),
                100,
                0,
                com.vulnops.platform.record.DisplayMode.FALSE)
            .rows()) {
      records.delete(SYSTEM, "sys_user_has_role", r.sysId(), null);
    }
  }

  private RecordContext context(UUID user) {
    return new RecordContext(
        TENANT,
        user,
        userName(user),
        Set.of("admin"),
        false,
        CaptureMode.CURRENT,
        false,
        null,
        "en",
        null);
  }

  private String login(UUID user) {
    return TestLogin.bearer(mvc, DEMO, userName(user), PASSWORD);
  }

  private String userName(UUID id) {
    return text("SELECT user_name FROM sys_user WHERE sys_id = '" + id + "'");
  }

  private String create(String table, Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/" + table, values, admin);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(201);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String path, Map<String, Object> values) {
    MvcTestResult r = send("PATCH", "/api/v1/table/" + path, values, admin);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private MvcTestResult send(String method, String uri, Object payload, String token) {
    return mvc.method(HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(payload == null ? "" : JSON.writeValueAsString(payload))
        .exchange();
  }

  private long count(String from) {
    return tenantJdbc.inTenant(
        TENANT, j -> j.sql("SELECT count(*) FROM " + from).query(Long.class).single());
  }

  private String text(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).single());
  }

  private List<String> list(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).list());
  }

  private static String unique(String prefix) {
    return prefix + UUID.randomUUID().toString().substring(0, 8);
  }

  private static String body(MvcTestResult r) {
    return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }
}
