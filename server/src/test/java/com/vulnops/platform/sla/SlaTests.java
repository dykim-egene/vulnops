package com.vulnops.platform.sla;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.common.MailRedirect;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-16 M8.5a: 저장에서 측정까지(시작·정지·재개·완료·취소·다시 시작), 기준점과 초과, 정의 고정과 다시 계산, 날짜 필드 기한, 저장 검사, 권한, 롤백, 이관,
 * 테넌트 격리
 */
class SlaTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "sla-test-password-1";
  private static final String OTHER = "slaother";

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;
  @Autowired RecordService records;
  @Autowired SlaEngine engine;
  @Autowired List<JobHandler> handlers;

  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_sla_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "SLA test"));
    field("st", "string");
    field("prio", "string");
    field("opened", "glide_date_time");
    field("due", "glide_date_time");
  }

  /** 다른 테스트의 저장에 이 정의가 쓰이지 않게 끈다 */
  @AfterEach
  void turnOff() {
    sql("UPDATE sys_sla SET active = false WHERE table_name = '" + table + "'");
  }

  @Test
  void measuresFromTheSaveTimeThroughPauseAndCompletion() {
    String sla = sla(Map.of("pause_condition", "st=wait", "duration_minutes", 60));
    String doc = create(table, Map.of("st", "new"));
    assertThat(measurements(doc)).isEmpty(); // 작업이 돌기 전
    // 작업이 늦게 실행돼도 저장한 시각부터 센다
    String saved =
        text("SELECT sys_updated_on::text FROM " + table + " WHERE sys_id='" + doc + "'");
    runJobs();
    String id = one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + doc + "'");
    assertThat(column(id, "started_at")).isEqualTo(saved);
    assertThat(column(id, "state")).isEqualTo("running");
    assertThat(column(id, "sla")).isEqualTo(sla);
    assertThat(column(id, "target_at - started_at")).isEqualTo("01:00:00");

    // 빠르게 정지·재개해도 순서대로 반영한다
    patch(doc, Map.of("st", "wait"));
    patch(doc, Map.of("st", "work"));
    patch(doc, Map.of("st", "wait"));
    runJobs();
    assertThat(column(id, "state")).isEqualTo("paused");
    assertThat((Integer) JsonPath.read(column(id, "pauses"), "$.length()")).isEqualTo(1);
    Map<String, Object> m = measurements(doc).getFirst();
    assertThat(m).doesNotContainKey("target_at").containsKey("paused_at");

    // 2시간 멈춘 것으로 만든다: 기한이 그만큼 밀리고 초과가 아니다
    shift(id, Duration.ofHours(2));
    patch(doc, Map.of("st", "work"));
    runJobs();
    assertThat(column(id, "state")).isEqualTo("running");
    assertThat(Long.parseLong(column(id, "paused_seconds"))).isBetween(7200L, 7320L);
    assertThat(column(id, "breached")).isEqualTo("false");
    assertThat(Long.parseLong(column(id, "extract(epoch FROM target_at - started_at)::bigint")))
        .isBetween(10800L, 10920L);

    patch(doc, Map.of("st", "done"));
    runJobs();
    assertThat(column(id, "state")).isEqualTo("completed");
    assertThat(column(id, "breached")).isEqualTo("false");
    assertThat(Long.parseLong(column(id, "elapsed_seconds"))).isLessThan(120);

    // 다시 열면 새 기록
    patch(doc, Map.of("st", "work"));
    runJobs();
    assertThat(measurements(doc))
        .extracting(x -> x.get("state"))
        .containsExactly("running", "completed");
  }

  @Test
  void thresholdsAreRecordedOnceAndLateCompletionIsBreached() {
    sla(Map.of("duration_minutes", 100, "thresholds", "50,75"));
    String doc = create(table, Map.of("st", "new"));
    runJobs();
    String id = one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + doc + "'");
    Instant start = instant(id, "started_at");
    UUID uuid = UUID.fromString(id);
    // 다음 기준점(50%) 작업 하나만 예약된다
    assertThat(timers(id)).isEqualTo(1);

    engine.timer(TENANT, uuid, revision(id), start.plus(49, ChronoUnit.MINUTES));
    assertThat(column(id, "reached")).isEqualTo("0");
    engine.timer(TENANT, uuid, revision(id) + 1, start.plus(60, ChronoUnit.MINUTES));
    assertThat(column(id, "reached")).as("stale revision").isEqualTo("0");
    engine.timer(TENANT, uuid, revision(id), start.plus(50, ChronoUnit.MINUTES));
    assertThat(column(id, "reached")).isEqualTo("50");
    assertThat(column(id, "breached")).isEqualTo("false");
    // 서버가 꺼져 있던 동안 75%와 100%를 지났다: 가장 높은 것만
    engine.timer(TENANT, uuid, revision(id), start.plus(101, ChronoUnit.MINUTES));
    assertThat(column(id, "reached")).isEqualTo("100");
    assertThat(column(id, "breached")).isEqualTo("true");

    // 기한 전에 저장한 완료가 늦게 반영되면 초과가 아니다
    patch(doc, Map.of("st", "done"));
    runJobs();
    assertThat(column(id, "state")).isEqualTo("completed");
    assertThat(column(id, "breached")).isEqualTo("false");

    // 기준점 작업이 돌지 않았어도 늦게 완료하면 초과다
    String late = create(table, Map.of("st", "new"));
    runJobs();
    String lateId = one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + late + "'");
    shift(lateId, Duration.ofHours(3));
    patch(late, Map.of("st", "done"));
    runJobs();
    assertThat(column(lateId, "breached")).isEqualTo("true");
  }

  @Test
  void pendingSaveDelaysTheTimer() {
    sla(Map.of("duration_minutes", 10));
    String doc = create(table, Map.of("st", "new"));
    runJobs();
    String id = one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + doc + "'");
    patch(doc, Map.of("st", "done"));
    engine.timer(
        TENANT,
        UUID.fromString(id),
        revision(id),
        instant(id, "started_at").plus(11, ChronoUnit.MINUTES));
    assertThat(column(id, "breached")).isEqualTo("false");
    assertThat(timers(id)).isEqualTo(2);
    runJobs();
    assertThat(column(id, "state")).isEqualTo("completed");
  }

  @Test
  void changingPriorityCancelsAndStartsTheNewTargetFromTheSameTime() {
    Map<String, Object> base = Map.of("start_field", "opened");
    String p1 = sla(with(base, "start_condition", "prio=1", "duration_minutes", 240));
    String p2 = sla(with(base, "start_condition", "prio=2", "duration_minutes", 480));
    OffsetDateTime opened =
        OffsetDateTime.now(ZoneOffset.UTC).minusHours(5).truncatedTo(ChronoUnit.SECONDS);
    String doc = create(table, Map.of("st", "new", "prio", "2", "opened", opened.toString()));
    runJobs();
    patch(doc, Map.of("prio", "1"));
    runJobs();
    assertThat(stateOf(doc, p2)).isEqualTo("cancelled");
    assertThat(stateOf(doc, p1)).isEqualTo("running");
    String id =
        one(
            "SELECT sys_id::text FROM sys_sla_record WHERE document='"
                + doc
                + "' AND sla='"
                + p1
                + "'");
    assertThat(instant(id, "started_at")).isEqualTo(opened.toInstant());
    // 처음 시각부터 5시간이 지나 4시간 목표는 시작하자마자 초과다
    assertThat(column(id, "breached")).isEqualTo("true");
  }

  @Test
  void dateFieldTargetFollowsTheField() {
    sla(Map.of("target_type", "field", "target_field", "due"));
    String doc = create(table, Map.of("st", "new"));
    runJobs();
    assertThat(measurements(doc)).as("no due date").isEmpty();

    OffsetDateTime due =
        OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).truncatedTo(ChronoUnit.SECONDS);
    patch(doc, Map.of("due", due.toString()));
    runJobs();
    String id = one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + doc + "'");
    assertThat(instant(id, "target_at")).isEqualTo(due.toInstant());

    patch(doc, Map.of("due", due.minusDays(3).toString()));
    runJobs();
    assertThat(column(id, "breached")).isEqualTo("true");
    patch(doc, Map.of("due", due.plusDays(3).toString()));
    runJobs();
    assertThat(column(id, "breached")).isEqualTo("false");
    assertThat(column(id, "reached")).isEqualTo("0");

    Map<String, Object> empty = new HashMap<>();
    empty.put("due", null);
    patch(doc, empty);
    runJobs();
    assertThat(column(id, "state")).isEqualTo("cancelled");
  }

  @Test
  void definitionIsFixedAtStartUntilRecalculated() {
    String holidays = create("sys_holiday_calendar", Map.of("name", unique("hol")));
    String calendar = calendar(null);
    String second = calendar(null);
    for (String c : List.of(calendar, second)) {
      create(
          "sys_work_calendar_holidays", Map.of("work_calendar", c, "holiday_calendar", holidays));
    }
    String sla = sla(Map.of("duration_minutes", 60, "calendar", calendar));
    String doc = create(table, Map.of("st", "new"));
    runJobs();
    String id = one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + doc + "'");
    assertThat(column(id, "target_at - started_at")).isEqualTo("01:00:00");

    // 오늘과 내일을 임시 휴일로, 목표는 2시간으로 바꿔도 진행 중인 측정은 그대로
    String today = OffsetDateTime.now(ZoneOffset.UTC).toLocalDate().toString();
    create(
        "sys_holiday",
        Map.of(
            "calendar",
            holidays,
            "name",
            "Temporary",
            "start_date",
            today,
            "end_date",
            OffsetDateTime.now(ZoneOffset.UTC).toLocalDate().plusDays(1).toString()));
    assertStatus(
        send("PATCH", "/api/v1/table/sys_sla/" + sla, Map.of("duration_minutes", 120), admin), 200);
    patch(doc, Map.of("prio", "9"));
    runJobs();
    assertThat(column(id, "target_at - started_at")).isEqualTo("01:00:00");

    String viewer = login(user("viewer"));
    assertStatus(send("POST", "/api/v1/sla/record/" + id + "/recalculate", null, viewer), 403);
    assertStatus(send("POST", "/api/v1/sla/record/" + id + "/recalculate", null, admin), 200);
    // 모레 00시부터 2시간
    assertThat(instant(id, "target_at"))
        .isEqualTo(
            OffsetDateTime.now(ZoneOffset.UTC)
                .toLocalDate()
                .plusDays(2)
                .atTime(2, 0)
                .toInstant(ZoneOffset.UTC));
    assertThat(
            one(
                "SELECT count(*)::text FROM sys_audit WHERE documentkey='"
                    + id
                    + "' AND fieldname='target_at' AND sys_created_by='admin'"))
        .isEqualTo("1");

    // 쓰고 있는 정의·시간표·휴일 달력은 지울 수 없다
    for (String path :
        List.of(
            "sys_sla/" + sla,
            "sys_work_calendar/" + calendar,
            "sys_holiday_calendar/" + holidays)) {
      assertStatus(send("DELETE", "/api/v1/table/" + path, null, admin), 409);
    }
    // 쓰지 않는 시간표는 연결과 함께 지워진다
    assertStatus(send("DELETE", "/api/v1/table/sys_work_calendar/" + second, null, admin), 204);
    assertThat(
            one(
                "SELECT count(*)::text FROM sys_work_calendar_holidays WHERE work_calendar='"
                    + second
                    + "'"))
        .isEqualTo("0");

    patch(doc, Map.of("st", "done"));
    runJobs();
    assertStatus(send("POST", "/api/v1/sla/record/" + id + "/recalculate", null, admin), 409);
  }

  @Test
  void inactiveDefinitionFinishesOpenMeasurementsOnlyAndDeleteCancels() {
    String sla = sla(Map.of("duration_minutes", 60));
    String open = create(table, Map.of("st", "new"));
    String deleted = create(table, Map.of("st", "new"));
    runJobs();
    assertStatus(
        send("PATCH", "/api/v1/table/sys_sla/" + sla, Map.of("active", false), admin), 200);
    String later = create(table, Map.of("st", "new"));
    patch(open, Map.of("st", "done"));
    assertStatus(send("DELETE", "/api/v1/table/" + table + "/" + deleted, null, admin), 204);
    runJobs();
    assertThat(stateOf(open, sla)).isEqualTo("completed");
    assertThat(stateOf(deleted, sla)).isEqualTo("cancelled");
    assertThat(measurements(later)).isEmpty();
  }

  @Test
  void notStartedByRolledBackOrPackageWritesAndExistingRecordsStartOnTheNextSave() {
    String existing = create(table, Map.of("st", "new"));
    sla(Map.of("duration_minutes", 60));
    long before = evaluations();
    records.insert(SYSTEM.withCaptureMode(CaptureMode.NONE), table, Map.of("st", "new"));
    records.insert(RecordContext.packageLoader(TENANT), table, Map.of("st", "new"));
    assertThatThrownBy(() ->
            tenantJdbc.inTenant(
                TENANT,
                j -> {
                  records.insert(SYSTEM, table, Map.of("st", "new"));
                  throw new IllegalStateException("rollback");
                }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(evaluations()).isEqualTo(before);

    patch(existing, Map.of("prio", "1"));
    runJobs();
    assertThat(measurements(existing)).hasSize(1);
    // 바뀐 것이 없는 저장은 작업을 만들지 않는다
    long after = evaluations();
    patch(existing, Map.of("prio", "2"));
    assertThat(evaluations()).isEqualTo(after);
  }

  @Test
  void invalidDefinitionsAreRefused() {
    for (Map<String, Object> bad :
        List.<Map<String, Object>>of(
            Map.of("table_name", "sys_user"),
            Map.of("table_name", "c_missing"),
            Map.of("start_condition", "nope=1"),
            Map.of("stop_condition", "st=javascript:gs.getUserID()"),
            Map.of("start_field", "st"),
            Map.of("duration_minutes", 0),
            Map.of("thresholds", "0,50"),
            Map.of("target_type", "field"),
            Map.of("target_type", "field", "target_field", "prio"))) {
      MvcTestResult r = send("POST", "/api/v1/table/sys_sla", definition(bad), admin);
      assertThat(r.getResponse().getStatus()).as(bad + " " + body(r)).isEqualTo(400);
    }
    for (Map<String, Object> bad :
        List.<Map<String, Object>>of(
            Map.of("hours", "{}"),
            Map.of("hours", "{\"mon\": [[\"10:00\", \"09:00\"]]}"),
            Map.of("hours", "{\"mon\": [[\"09:00\", \"10:00\"]]}", "time_zone", "Mars/Base"))) {
      assertStatus(
          send("POST", "/api/v1/table/sys_work_calendar", with(bad, "name", unique("bad")), admin),
          400);
    }
    String holidays = create("sys_holiday_calendar", Map.of("name", unique("hol")));
    assertStatus(
        send(
            "POST",
            "/api/v1/table/sys_holiday",
            Map.of(
                "calendar",
                holidays,
                "name",
                "Bad",
                "start_date",
                "2026-12-25",
                "end_date",
                "2026-12-24"),
            admin),
        400);
  }

  @Test
  void readingNeedsTheRecordAndOnlyTheEngineWrites() {
    sla(Map.of("duration_minutes", 60));
    String doc = create(table, Map.of("st", "new"));
    runJobs();
    assertThat(measurements(doc)).hasSize(1);
    String viewer = login(user("viewer"));
    // 새 테이블은 admin만 읽는다
    assertThat(
            send("GET", "/api/v1/sla/record/" + table + "/" + doc, null, viewer)
                .getResponse()
                .getStatus())
        .isIn(403, 404);
    String id = one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + doc + "'");
    assertStatus(
        send("PATCH", "/api/v1/table/sys_sla_record/" + id, Map.of("breached", true), admin), 403);
    // 정의 목록은 admin에게만 보인다 (권한이 없으면 빈 목록)
    MvcTestResult hidden = send("GET", "/api/v1/table/sys_sla", null, viewer);
    assertThat((List<?>) JsonPath.read(body(hidden), "$.result")).isEmpty();
    assertStatus(send("POST", "/api/v1/table/sys_sla", definition(Map.of()), viewer), 403);
  }

  @Test
  void listShowsTheMostUrgentOpenMeasurementOfReadableRecords() {
    String before = body(send("GET", "/api/v1/ui/list/" + table, null, admin));
    assertThat((List<?>) JsonPath.read(before, "$.result.available_fields[?(@.field=='$sla')]"))
        .isEmpty();
    sla(Map.of("name", "Long", "duration_minutes", 600));
    sla(Map.of("name", "Short", "duration_minutes", 60));
    String doc = create(table, Map.of("st", "new"));
    String done = create(table, Map.of("st", "new"));
    patch(done, Map.of("st", "done"));
    runJobs();

    MvcTestResult r =
        send("POST", "/api/v1/sla/list", Map.of("table", table, "ids", List.of(doc, done)), admin);
    assertStatus(r, 200);
    Map<String, Map<String, Object>> found = JsonPath.read(body(r), "$.result.records");
    assertThat(found).containsOnlyKeys(doc);
    assertThat(found.get(doc)).containsEntry("name", "Short").containsEntry("state", "running");

    // 정지한 측정은 진행 중인 측정 뒤로 간다
    sql(
        "UPDATE sys_sla_record SET state = 'paused', paused_at = started_at WHERE document = '"
            + doc
            + "' AND target_at - started_at < interval '2 hours'");
    r = send("POST", "/api/v1/sla/list", Map.of("table", table, "ids", List.of(doc)), admin);
    assertThat((String) JsonPath.read(body(r), "$.result.records['" + doc + "'].name"))
        .isEqualTo("Long");

    MvcTestResult hidden =
        send(
            "POST",
            "/api/v1/sla/list",
            Map.of("table", table, "ids", List.of(doc)),
            login(user("viewer")));
    if (hidden.getResponse().getStatus() != 403) {
      Map<String, Object> none = JsonPath.read(body(hidden), "$.result.records");
      assertThat(none).isEmpty();
    }

    // 폼과 목록은 SLA 정의가 있는 테이블에서만 SLA를 보인다
    assertThat(
            (Boolean)
                JsonPath.read(
                    body(send("GET", "/api/v1/ui/form/" + table + "?sys_id=" + doc, null, admin)),
                    "$.result.tabs.sla"))
        .isTrue();
    assertThat(
            (List<?>)
                JsonPath.read(
                    body(send("GET", "/api/v1/ui/list/" + table, null, admin)),
                    "$.result.available_fields[?(@.field=='$sla')]"))
        .hasSize(1);
    assertStatus(
        send(
            "POST",
            "/api/v1/table/sys_ui_list",
            Map.of(
                "table",
                table,
                "view",
                defaultView(),
                "columns",
                List.of(Map.of("field", "st"), Map.of("field", "$sla"))),
            admin),
        201);
    assertThat(
            (List<?>)
                JsonPath.read(
                    body(send("GET", "/api/v1/ui/list/" + table, null, admin)),
                    "$.result.columns[?(@.field=='$sla')]"))
        .hasSize(1);
  }

  private String defaultView() {
    return one("SELECT sys_id::text FROM sys_ui_view WHERE name = 'default'");
  }

  @Test
  void holidaysAreCheckedBeforeSavingAndSavedAllOrNothing() {
    String calendar = create("sys_holiday_calendar", Map.of("name", unique("hol")));
    String path = "/api/v1/sla/holiday-calendar/" + calendar;
    create(
        "sys_holiday",
        Map.of(
            "calendar",
            calendar,
            "name",
            "Xmas",
            "start_date",
            "2020-12-25",
            "end_date",
            "2020-12-25",
            "repeat_yearly",
            true));

    String csv =
        "2031-01-23,New year\n2031-12-25,Again\n2031-01-23,Same file\nbad 1,Broken\n2031-02-01,";
    MvcTestResult r = send("POST", path + "/check", Map.of("format", "csv", "content", csv), admin);
    assertStatus(r, 200);
    assertThat((List<?>) JsonPath.read(body(r), "$.result.items[*].status"))
        .isEqualTo(List.of("new", "duplicate", "duplicate", "error"));
    assertThat((List<?>) JsonPath.read(body(r), "$.result.errors[*].line")).isEqualTo(List.of(4));
    assertThat(holidays(calendar)).as("nothing is saved by the check").isEqualTo(1);

    Map<String, Object> good = Map.of("name", "New year", "start_date", "2031-01-23");
    Map<String, Object> bad =
        Map.of("name", "Long", "start_date", "2031-01-01", "end_date", "2031-06-01");
    r = send("POST", path + "/holidays", Map.of("items", List.of(good, bad)), admin);
    assertStatus(r, 400);
    assertThat((String) JsonPath.read(body(r), "$.errors[0].field")).isEqualTo("items[1]");
    assertThat(holidays(calendar)).isEqualTo(1);
    r = send("POST", path + "/holidays", Map.of("items", List.of(good)), admin);
    assertStatus(r, 200);
    assertThat(holidays(calendar)).isEqualTo(2);
    // 가져온 휴일도 Update Set에 기록된다
    assertThat(
            one(
                "SELECT count(*)::text FROM sys_update_entry WHERE target_sys_id IN (SELECT sys_id"
                    + " FROM sys_holiday WHERE calendar='"
                    + calendar
                    + "')"))
        .isEqualTo("2");

    for (Map<String, Object> refused :
        List.<Map<String, Object>>of(
            Map.of("format", "csv", "content", ""),
            Map.of("format", "ics", "content", "not a calendar"),
            Map.of("format", "xlsx", "content", "x"),
            Map.of("format", "csv", "content", "x".repeat(1024 * 1024 + 1)),
            Map.of("format", "csv", "content", "2031-01-01,A\n".repeat(1001)))) {
      assertStatus(send("POST", path + "/check", refused, admin), 400);
    }
    String viewer = login(user("viewer"));
    assertStatus(
        send("POST", path + "/check", Map.of("format", "csv", "content", csv), viewer), 403);
    assertStatus(send("POST", path + "/holidays", Map.of("items", List.of(good)), viewer), 403);
    assertStatus(send("GET", path + "/recalculate", null, viewer), 403);
    assertStatus(send("POST", path + "/recalculate", null, viewer), 403);

    provisioner.provision(TenantKey.of("slaholiday"), "SLA isolation", PASSWORD);
    String other = TestLogin.bearer(mvc, "slaholiday", "admin", PASSWORD);
    assertStatus(send("POST", path + "/holidays", Map.of("items", List.of(good)), other), 404);
    assertStatus(send("POST", path + "/recalculate", null, other), 404);
  }

  @Test
  void openMeasurementsOfTheCalendarAreRecalculatedByTheJob() {
    String holidays = create("sys_holiday_calendar", Map.of("name", unique("hol")));
    String calendar = calendar(null);
    create(
        "sys_work_calendar_holidays",
        Map.of("work_calendar", calendar, "holiday_calendar", holidays));
    sla(Map.of("name", "Shared", "duration_minutes", 60, "calendar", calendar));
    sla(Map.of("name", "Unrelated", "duration_minutes", 60));
    String open = create(table, Map.of("st", "new"));
    String closing = create(table, Map.of("st", "new"));
    String done = create(table, Map.of("st", "new"));
    patch(done, Map.of("st", "done"));
    runJobs();
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    create(
        "sys_holiday",
        Map.of(
            "calendar",
            holidays,
            "name",
            "Temporary",
            "start_date",
            now.toLocalDate().toString(),
            "end_date",
            now.toLocalDate().plusDays(1).toString()));

    String path = "/api/v1/sla/holiday-calendar/" + holidays + "/recalculate";
    MvcTestResult r = send("GET", path, null, admin);
    assertThat((Integer) JsonPath.read(body(r), "$.result.count")).isEqualTo(2);
    r = send("POST", path, null, admin);
    assertStatus(r, 200);
    assertThat((Integer) JsonPath.read(body(r), "$.result.count")).isEqualTo(2);
    // 등록한 뒤 끝난 측정은 건너뛰고 나머지를 막지 않는다
    patch(closing, Map.of("st", "done"));
    runJobs();
    runJobs(SlaRecalculateJob.TYPE);

    assertThat(instant(measurementOf(open, "Shared"), "target_at"))
        .isEqualTo(now.toLocalDate().plusDays(2).atTime(1, 0).toInstant(ZoneOffset.UTC));
    assertThat(column(measurementOf(open, "Unrelated"), "target_at - started_at"))
        .isEqualTo("01:00:00");
    assertThat(column(measurementOf(closing, "Shared"), "state")).isEqualTo("completed");
    assertThat(
            one(
                "SELECT sys_created_by FROM sys_audit WHERE documentkey='"
                    + measurementOf(open, "Shared")
                    + "' AND fieldname='target_at' ORDER BY sys_created_on DESC LIMIT 1"))
        .isEqualTo("admin");
  }

  private long holidays(String calendar) {
    return Long.parseLong(
        one("SELECT count(*)::text FROM sys_holiday WHERE calendar='" + calendar + "'"));
  }

  private String measurementOf(String doc, String name) {
    return one(
        "SELECT r.sys_id::text FROM sys_sla_record r JOIN sys_sla s ON s.sys_id = r.sla WHERE"
            + " r.document='"
            + doc
            + "' AND s.name='"
            + name
            + "'");
  }

  @Test
  void previewShowsTheDueTimeAndThresholds() {
    String calendar =
        calendar("{\"fri\": [[\"09:00\", \"18:00\"]], \"mon\": [[\"09:00\", \"18:00\"]]}");
    MvcTestResult r =
        send(
            "POST",
            "/api/v1/sla/preview",
            Map.of(
                "start",
                "2026-12-18T17:00:00Z",
                "duration_minutes",
                240,
                "calendar",
                calendar,
                "thresholds",
                "25,100"),
            admin);
    assertStatus(r, 200);
    assertThat(OffsetDateTime.parse(JsonPath.read(body(r), "$.result.target_at")).toInstant())
        .isEqualTo(Instant.parse("2026-12-21T12:00:00Z"));
    assertThat(OffsetDateTime.parse(JsonPath.read(body(r), "$.result.points[0].at")).toInstant())
        .isEqualTo(Instant.parse("2026-12-18T18:00:00Z"));
    assertStatus(send("POST", "/api/v1/sla/preview", Map.of("duration_minutes", 5), admin), 400);
  }

  @Test
  void definitionsAreCapturedButMeasurementsAreNotAndTenantsAreSeparate() {
    String sla = sla(Map.of("duration_minutes", 60));
    String doc = create(table, Map.of("st", "new"));
    runJobs();
    String id = one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + doc + "'");
    assertThat(one("SELECT count(*)::text FROM sys_update_entry WHERE target_sys_id='" + sla + "'"))
        .isEqualTo("1");
    assertThat(one("SELECT count(*)::text FROM sys_update_entry WHERE target_sys_id='" + id + "'"))
        .isEqualTo("0");

    provisioner.provision(TenantKey.of(OTHER), "SLA isolation", PASSWORD);
    String other = TestLogin.bearer(mvc, OTHER, "admin", PASSWORD);
    assertStatus(send("POST", "/api/v1/sla/record/" + id + "/recalculate", null, other), 404);
    assertStatus(send("GET", "/api/v1/sla/record/" + table + "/" + doc, null, other), 404);
  }

  // ---------------------------------------------------------------- 도우미

  // ---------------------------------------------------------------- 기준점 알림과 워크플로우 (M8.5c-1)

  @Test
  void thresholdMailGoesOnceToThePeopleOfTheDefinitionWhoCanReadTheRecord() {
    ownerFields();
    String assignee = person(true);
    String member = person(true);
    String outsider = person(false);
    String manager = person(true);
    String group = create("sys_user_group", Map.of("name", unique("grp"), "manager", manager));
    create("sys_user_grmember", Map.of("user", member, "group", group));
    create("sys_user_grmember", Map.of("user", outsider, "group", group));
    String name = unique("sla");
    String sla =
        sla(
            with(
                Map.of("name", name, "duration_minutes", 100, "thresholds", "50,75"),
                "assignee_field",
                "owner",
                "group_field",
                "team",
                "notify_assignee",
                true,
                "notify_group",
                true));

    // 담당자가 있으면 담당자에게만
    String doc = create(table, Map.of("st", "new", "owner", assignee, "team", group));
    String id = measured(doc);
    reach(id, 50);
    assertThat(mails(name)).containsExactly(assignee + " SLA 50% used:  " + name);
    // 같은 기준점은 다시 보내지 않고, 75%와 100%를 한꺼번에 지나면 초과만 보낸다
    reach(id, 60);
    reach(id, 101);
    assertThat(mails(name))
        .containsExactly(assignee + " SLA 50% used:  " + name, assignee + " SLA overdue:  " + name);

    // 담당자가 없으면 그룹 구성원 가운데 레코드를 읽을 수 있는 사람에게만. 설정은 진행 중인 측정에도 적용된다
    String unassigned = create(table, Map.of("st", "new", "team", group));
    String second = measured(unassigned);
    sql("DELETE FROM sys_email WHERE subject LIKE '%" + name + "'");
    assertStatus(
        send("PATCH", "/api/v1/table/sys_sla/" + sla, Map.of("notify_manager", true), admin), 200);
    reach(second, 50);
    assertThat(mails(name))
        .containsExactlyInAnyOrder(
            member + " SLA 50% used:  " + name, manager + " SLA 50% used:  " + name);

    // 메일을 만들기 전에 끝난 측정은 보내지 않는다
    sql("DELETE FROM sys_email WHERE subject LIKE '%" + name + "'");
    tick(second, 76);
    patch(unassigned, Map.of("st", "done"));
    runJobs();
    runJobs(SlaNotifyJob.TYPE);
    assertThat(mails(name)).isEmpty();
  }

  @Test
  void recalculationAndLateCompletionDoNotNotifyAndUnsetDefinitionsSendNothing() {
    ownerFields();
    String assignee = person(true);
    String name = unique("sla");
    Map<String, Object> notify =
        Map.of(
            "name",
            name,
            "duration_minutes",
            60,
            "thresholds",
            "50",
            "assignee_field",
            "owner",
            "notify_assignee",
            true);
    sla(notify);
    String doc = create(table, Map.of("st", "new", "owner", assignee));
    String id = measured(doc);
    shift(id, Duration.ofHours(3));
    assertStatus(send("POST", "/api/v1/sla/record/" + id + "/recalculate", null, admin), 200);
    assertThat(column(id, "reached")).isEqualTo("100");
    String late = create(table, Map.of("st", "new", "owner", assignee));
    shift(measured(late), Duration.ofHours(3));
    patch(late, Map.of("st", "done"));
    runJobs();
    assertThat(count("sys_job WHERE type = 'sla.notify' AND name LIKE '%" + name + "%'")).isZero();

    // 받을 사람을 정하지 않은 정의는 기록만 한다
    String silent = unique("sla");
    sla(Map.of("name", silent, "start_condition", "st=quiet", "duration_minutes", 100));
    sql("UPDATE sys_sla SET active = false WHERE name = '" + name + "'");
    String quiet = create(table, Map.of("st", "quiet"));
    String quietId = measured(quiet);
    reach(quietId, 101);
    assertThat(column(quietId, "breached")).isEqualTo("true");
    assertThat(count("sys_job WHERE type = 'sla.notify' AND name LIKE '%" + silent + "%'"))
        .isZero();
  }

  @Test
  void mailOfALiveTestGoesToTheTester() {
    ownerFields();
    String assignee = person(true);
    String tester = person(true);
    String name = unique("sla");
    sla(
        Map.of(
            "name",
            name,
            "duration_minutes",
            100,
            "assignee_field",
            "owner",
            "notify_assignee",
            true));
    String[] id = new String[1];
    MailRedirect.run(
        UUID.fromString(tester),
        () -> id[0] = measured(create(table, Map.of("st", "new", "owner", assignee))));
    tick(id[0], 101);
    // 측정에서 이어진 작업은 시험하는 사람을 이어받는다
    assertThat(
            text(
                "SELECT mail_to::text FROM sys_job WHERE type = 'sla.timer' AND payload::text LIKE '%"
                    + id[0]
                    + "%' ORDER BY sequence LIMIT 1"))
        .isEqualTo(tester);
    MailRedirect.run(UUID.fromString(tester), () -> runJobs(SlaNotifyJob.TYPE));
    assertThat(mails(name)).hasSize(1);
    assertThat(mails(name).getFirst()).startsWith(tester + " [Live test to ");
  }

  @Test
  void notificationFieldsAreChecked() {
    ownerFields();
    for (Map<String, Object> wrong :
        List.<Map<String, Object>>of(
            Map.of("notify_assignee", true),
            Map.of("notify_manager", true),
            Map.of("assignee_field", "st"),
            Map.of("assignee_field", "team"),
            Map.of("group_field", "nope"))) {
      MvcTestResult r =
          send(
              "POST",
              "/api/v1/table/sys_sla",
              definition(with(wrong, "duration_minutes", 60)),
              admin);
      assertStatus(r, 400);
      assertThat(body(r)).containsPattern("assignee_field|group_field");
    }
  }

  @Test
  void slaTriggerStartsTheWorkflowOfTheHighestThresholdOnce() {
    String name = unique("sla");
    sla(Map.of("name", name, "duration_minutes", 100, "thresholds", "50,75"));
    String runAs = person(false);
    String half = workflow(name, 50, "", runAs);
    String threeQuarters = workflow(name, 75, "", runAs);
    String breached = workflow(name, 100, "", runAs);
    String other = workflow(name, 100, "st=other", runAs);

    String doc = create(table, Map.of("st", "new"));
    String id = measured(doc);
    reach(id, 50);
    reach(id, 60);
    assertThat(runs(half)).isEqualTo(1);
    String context =
        text("SELECT context::text FROM sys_workflow_run WHERE workflow='" + half + "'");
    assertThat((String) JsonPath.read(context, "$.trigger.sla.name")).isEqualTo(name);
    assertThat((Integer) JsonPath.read(context, "$.trigger.sla.percent")).isEqualTo(50);
    assertThat((Boolean) JsonPath.read(context, "$.trigger.sla.breached")).isFalse();
    assertThat((String) JsonPath.read(context, "$.run.document")).isEqualTo(doc);
    assertThat(text("SELECT run_as::text FROM sys_workflow_run WHERE workflow='" + half + "'"))
        .isEqualTo(runAs);

    // 75%와 100%를 한꺼번에 지났다: 높은 것만. 조건에 맞지 않는 워크플로우는 시작하지 않는다
    reach(id, 101);
    assertThat(runs(threeQuarters)).isZero();
    assertThat(runs(breached)).isEqualTo(1);
    assertThat(runs(other)).isZero();
    assertThat(runs(half)).isEqualTo(1);
  }

  @Test
  void slaTriggerIsCheckedBeforePublishingAndCanBeSimulated() {
    String name = unique("sla");
    sla(Map.of("name", name, "duration_minutes", 100, "thresholds", "50"));
    String wf = create("sys_workflow", Map.of("name", unique("wf"), "table_name", table));
    assertThat(body(publish(wf, trigger(name, 60, table, ""))))
        .contains("trigger.at")
        .contains("trigger.type")
        .contains("needs a Run as user");
    assertThat(body(publish(wf, trigger("missing", 100, table, "")))).contains("trigger.sla");
    assertThat(body(publish(wf, trigger(name, 100, "sys_user", "")))).contains("trigger.table");

    String doc = create(table, Map.of("st", "new"));
    MvcTestResult sim =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/simulate",
            Map.of("definition", JSON.readTree(trigger(name, 100, table, "")), "sys_id", doc),
            admin);
    assertStatus(sim, 200);
    assertThat(body(sim)).contains("reached " + name + " 100 true");
  }

  // ---------------------------------------------------------------- 다른 기능의 기한 (M8.5c-2)

  @Test
  void workflowTaskAndWaitCountWorkingHoursAndUsedCalendarsCannotBeDeleted() {
    String name = unique("cal");
    String calendar = closedTomorrow(name);
    String runAs = person(false);
    String timed =
        """
        {"trigger": {"type": "record_created", "table": "%s", "condition": "st=%s"},
         "stages": [{"id": "s", "label": "S", "steps": [%s]}]}
        """;
    String wait =
        "{\"id\": \"pause\", \"type\": \"wait\", \"mode\": \"duration\", \"seconds\": 7200,"
            + " \"calendar\": \"%s\"}";
    String task =
        """
        {"id": "fix", "type": "user_task", "label": "Fix",
         "assignee": {"type": "user", "value": "%s", "fallback_group": "%s"},
         "outcomes": [{"id": "ok", "label": "OK"}],
         "due": {"after_hours": 4, "calendar": "%s", "action": "go_to_stage", "stage": "s"}}
        """;
    String group = unique("grp");
    create("sys_user_group", Map.of("name", group));
    String user = one("SELECT user_name FROM sys_user WHERE sys_id='" + runAs + "'");

    // 없는 시간표로는 게시할 수 없다
    String waiting = create("sys_workflow", Map.of("name", unique("wf"), "run_as", runAs));
    assertThat(body(publish(waiting, timed.formatted(table, "w", wait.formatted("missing")))))
        .contains("stages[0].steps[0].calendar")
        .contains("The work calendar missing does not exist");
    assertStatus(
        send(
            "DELETE",
            "/api/v1/table/sys_work_calendar/" + closedTomorrow(unique("cal")),
            null,
            admin),
        204);
    assertStatus(publish(waiting, timed.formatted(table, "w", wait.formatted(name))), 201);
    String tasks = create("sys_workflow", Map.of("name", unique("wf"), "run_as", runAs));
    assertStatus(
        publish(tasks, timed.formatted(table, "t", task.formatted(user, group, name))), 201);

    String first = create(table, Map.of("st", "w"));
    String second = create(table, Map.of("st", "t"));
    runJobs("workflow.step");
    String run = one("SELECT sys_id::text FROM sys_workflow_run WHERE document='" + first + "'");
    assertThat(
            text(
                "SELECT (run_at = "
                    + afterTomorrow(2)
                    + ")::text FROM sys_job WHERE type='workflow.wake' AND payload::text LIKE '%"
                    + run
                    + "%'"))
        .isEqualTo("true");
    assertThat(
            text(
                "SELECT (due_on = "
                    + afterTomorrow(4)
                    + ")::text FROM sys_workflow_task WHERE document='"
                    + second
                    + "'"))
        .isEqualTo("true");

    MvcTestResult used = send("DELETE", "/api/v1/table/sys_work_calendar/" + calendar, null, admin);
    assertStatus(used, 409);
    assertThat(body(used)).contains("published workflow");

    // 이름을 바꿔 찾을 수 없게 되면 멈추지 않고 24시간 기준으로 계산하고 로그를 남긴다
    assertStatus(
        send(
            "PATCH",
            "/api/v1/table/sys_work_calendar/" + calendar,
            Map.of("name", unique("renamed")),
            admin),
        200);
    String third = create(table, Map.of("st", "t"));
    runJobs("workflow.step");
    assertThat(
            text(
                "SELECT (due_on < now() + interval '5 hours')::text FROM sys_workflow_task WHERE document='"
                    + third
                    + "'"))
        .isEqualTo("true");
    assertThat(count("syslog WHERE message LIKE '%work calendar " + name + " was not found%'"))
        .isEqualTo(1);
  }

  /** 하루 종일 일하지만 오늘과 내일(UTC)은 쉬는 시간표 */
  private String closedTomorrow(String name) {
    String calendar = calendar(null);
    assertStatus(
        send("PATCH", "/api/v1/table/sys_work_calendar/" + calendar, Map.of("name", name), admin),
        200);
    String holidays = create("sys_holiday_calendar", Map.of("name", unique("hol")));
    create(
        "sys_work_calendar_holidays",
        Map.of("work_calendar", calendar, "holiday_calendar", holidays));
    var today = OffsetDateTime.now(ZoneOffset.UTC).toLocalDate();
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
    return calendar;
  }

  /** 모레 00시(UTC)부터 {@code hours}시간 */
  private static String afterTomorrow(int hours) {
    return "TIMESTAMPTZ '"
        + OffsetDateTime.now(ZoneOffset.UTC).toLocalDate().plusDays(2)
        + " 00:00:00+00' + interval '"
        + hours
        + " hours'";
  }

  private void ownerFields() {
    for (Map.Entry<String, String> e :
        Map.of("owner", "sys_user", "team", "sys_user_group").entrySet()) {
      create(
          "sys_dictionary",
          Map.of(
              "name",
              table,
              "element",
              e.getKey(),
              "column_label",
              e.getKey(),
              "internal_type",
              "reference",
              "reference",
              e.getValue()));
    }
  }

  /** 메일을 받을 수 있는 사용자. 새 테이블은 admin만 읽는다 */
  private String person(boolean reader) {
    String name = unique("person");
    String id =
        create(
            "sys_user",
            Map.of(
                "user_name",
                name,
                "name",
                name,
                "email",
                name + "@example.com",
                "password_hash",
                PASSWORD));
    if (reader) {
      create(
          "sys_user_has_role",
          Map.of(
              "user",
              id,
              "role",
              one("SELECT sys_id::text FROM sys_user_role WHERE name='admin'")));
    }
    return id;
  }

  private String measured(String doc) {
    runJobs();
    return one("SELECT sys_id::text FROM sys_sla_record WHERE document='" + doc + "'");
  }

  /** 시작하고 {@code minutes}분 뒤의 기준점 작업 */
  private void tick(String id, int minutes) {
    engine.timer(
        TENANT,
        UUID.fromString(id),
        revision(id),
        instant(id, "started_at").plus(minutes, ChronoUnit.MINUTES));
  }

  private void reach(String id, int minutes) {
    tick(id, minutes);
    runJobs(SlaNotifyJob.TYPE);
    runJobs("workflow.sla");
  }

  /** "받는 사람 제목" */
  private List<String> mails(String sla) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "SELECT recipient::text || ' ' || subject FROM sys_email WHERE subject LIKE ?"
                        + " ORDER BY sys_created_on, sys_id")
                .param("%" + sla)
                .query(String.class)
                .list());
  }

  private long count(String from) {
    return Long.parseLong(text("SELECT count(*)::text FROM " + from));
  }

  private long runs(String workflow) {
    return count("sys_workflow_run WHERE workflow='" + workflow + "'");
  }

  private static String trigger(String sla, int at, String table, String condition) {
    return """
    {"trigger": {"type": "sla", "sla": "%s", "at": %d, "table": "%s", "condition": "%s"},
     "stages": [{"id": "s", "label": "S", "steps": [
       {"id": "say", "type": "action", "action": "log", "inputs": {"message":
        "reached {{trigger.sla.name}} {{trigger.sla.percent}} {{trigger.sla.breached}}"}}]}]}
    """
        .formatted(sla, at, table, condition);
  }

  private String workflow(String sla, int at, String condition, String runAs) {
    String wf =
        create("sys_workflow", Map.of("name", unique("wf"), "table_name", table, "run_as", runAs));
    assertStatus(publish(wf, trigger(sla, at, table, condition)), 201);
    return wf;
  }

  private MvcTestResult publish(String wf, String definition) {
    MvcTestResult d = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    int mod = JsonPath.read(body(d), "$.result.mod_count");
    assertStatus(
        send(
            "PUT",
            "/api/v1/workflow/" + wf + "/draft",
            Map.of("definition", JSON.readTree(definition), "mod_count", mod),
            admin),
        200);
    return send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "v1"), admin);
  }

  private static Map<String, Object> with(Map<String, Object> base, Object... pairs) {
    Map<String, Object> out = new HashMap<>(base);
    for (int i = 0; i < pairs.length; i += 2) {
      out.put((String) pairs[i], pairs[i + 1]);
    }
    return out;
  }

  private Map<String, Object> definition(Map<String, Object> values) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", unique("sla"));
    v.put("table_name", table);
    v.put("start_condition", "st!=done");
    v.put("stop_condition", "st=done");
    v.put("duration_minutes", 60);
    v.putAll(values);
    return v;
  }

  private String sla(Map<String, Object> values) {
    return create("sys_sla", definition(values));
  }

  /** 매일 24시간 (시간대 UTC) 또는 주어진 시간 */
  private String calendar(String hours) {
    StringBuilder all = new StringBuilder();
    for (String d : List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun")) {
      all.append(all.isEmpty() ? "" : ",").append("\"" + d + "\": [[\"00:00\", \"24:00\"]]");
    }
    return create(
        "sys_work_calendar",
        Map.of(
            "name",
            unique("cal"),
            "time_zone",
            "UTC",
            "hours",
            hours == null ? "{" + all + "}" : hours));
  }

  /** 측정을 그만큼 일찍 시작(또는 정지)한 것으로 바꾼다 */
  private void shift(String id, Duration by) {
    String interval = "interval '" + by.toSeconds() + " seconds'";
    sql(
        "UPDATE sys_sla_record SET started_at = started_at - "
            + interval
            + ", target_at = target_at - "
            + interval
            + ", paused_at = paused_at - "
            + interval
            + " WHERE sys_id = '"
            + id
            + "'");
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, Object>> measurements(String doc) {
    MvcTestResult r = send("GET", "/api/v1/sla/record/" + table + "/" + doc, null, admin);
    assertStatus(r, 200);
    return JsonPath.read(body(r), "$.result.records");
  }

  private String stateOf(String doc, String sla) {
    return one(
        "SELECT state FROM sys_sla_record WHERE document='" + doc + "' AND sla='" + sla + "'");
  }

  private long evaluations() {
    return Long.parseLong(
        one("SELECT count(*)::text FROM sys_job WHERE type='" + SlaJob.TYPE + "'"));
  }

  private long timers(String id) {
    return Long.parseLong(
        one(
            "SELECT count(*)::text FROM sys_job WHERE type='"
                + SlaTimerJob.TYPE
                + "' AND state='ready' AND payload::text LIKE '%"
                + id
                + "%'"));
  }

  private int revision(String id) {
    return Integer.parseInt(column(id, "revision"));
  }

  private Instant instant(String id, String column) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT " + column + " FROM sys_sla_record WHERE sys_id = ?::uuid")
                .param(id)
                .query(OffsetDateTime.class)
                .single()
                .toInstant());
  }

  private String column(String id, String expression) {
    return text("SELECT (" + expression + ")::text FROM sys_sla_record WHERE sys_id='" + id + "'");
  }

  private String one(String sql) {
    return text(sql);
  }

  private String text(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).single());
  }

  private void sql(String sql) {
    tenantJdbc.inTenant(TENANT, j -> j.sql(sql).update());
  }

  private void runJobs() {
    runJobs(SlaJob.TYPE);
  }

  private void runJobs(String type) {
    JobHandler handler =
        handlers.stream().filter(h -> h.type().equals(type)).findFirst().orElseThrow();
    while (true) {
      List<Map<String, Object>> ready =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql(
                          "SELECT sys_id, payload::text AS payload FROM sys_job WHERE state = 'ready'"
                              + " AND type = ? ORDER BY sequence LIMIT 1")
                      .param(type)
                      .query()
                      .listOfRows());
      if (ready.isEmpty()) {
        return;
      }
      UUID id = (UUID) ready.getFirst().get("sys_id");
      Job job =
          new Job(
              id,
              type,
              type,
              (String) ready.getFirst().get("payload"),
              UUID.randomUUID(),
              1,
              1,
              null,
              "admin",
              null,
              0,
              null,
              null);
      tenantJdbc.inTenant(
          TENANT,
          j -> {
            handler.run(SYSTEM, job);
            return j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?").param(id).update();
          });
    }
  }

  private void field(String element, String type) {
    create(
        "sys_dictionary",
        type.equals("string")
            ? Map.of(
                "name",
                table,
                "element",
                element,
                "column_label",
                element,
                "internal_type",
                type,
                "max_length",
                100)
            : Map.of(
                "name", table, "element", element, "column_label", element, "internal_type", type));
  }

  private String user(String prefix) {
    String name = unique(prefix);
    return create("sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
  }

  private String login(String user) {
    return TestLogin.bearer(
        mvc, DEMO, one("SELECT user_name FROM sys_user WHERE sys_id='" + user + "'"), PASSWORD);
  }

  private static String unique(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private String create(String target, Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/" + target, values, admin);
    assertStatus(r, 201);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String doc, Map<String, Object> values) {
    assertStatus(send("PATCH", "/api/v1/table/" + table + "/" + doc, values, admin), 200);
  }

  private static void assertStatus(MvcTestResult r, int status) {
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(status);
  }

  private MvcTestResult send(String method, String uri, Object body, String token) {
    var req = mvc.method(HttpMethod.valueOf(method)).uri(uri).header("Authorization", token);
    if (body != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(body));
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
