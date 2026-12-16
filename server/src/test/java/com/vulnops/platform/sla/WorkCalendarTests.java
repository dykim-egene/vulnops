package com.vulnops.platform.sla;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.platform.sla.WorkCalendar.Holiday;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P-16 §3·§6 업무 시간 계산: 주말·휴일·점심·서머타임, 기준점 시각, 정지 */
class WorkCalendarTests {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final String WEEKDAYS =
      """
      {"mon": [["09:00", "18:00"]], "tue": [["09:00", "18:00"]], "wed": [["09:00", "18:00"]],
       "thu": [["09:00", "18:00"]], "fri": [["09:00", "18:00"]]}
      """;

  private static WorkCalendar calendar(ZoneId zone, String hours, Holiday... holidays) {
    return new WorkCalendar(
        zone, WorkCalendar.parseHours(SlaTerms.JSON.readTree(hours)), List.of(holidays));
  }

  private static Instant seoul(String local) {
    return LocalDateTime.parse(local).atZone(SEOUL).toInstant();
  }

  private static Holiday day(String from, String to, boolean yearly) {
    return new Holiday(LocalDate.parse(from), LocalDate.parse(to), yearly);
  }

  @Test
  void weekendAndHolidaysAreSkipped() {
    // 2026-12-18은 금요일
    Instant friday = seoul("2026-12-18T17:00");
    assertThat(calendar(SEOUL, WEEKDAYS).add(friday, 4 * 3600))
        .isEqualTo(seoul("2026-12-21T12:00"));
    WorkCalendar off = calendar(SEOUL, WEEKDAYS, day("2026-12-21", "2026-12-21", false));
    assertThat(off.add(friday, 4 * 3600)).isEqualTo(seoul("2026-12-22T12:00"));
    assertThat(off.between(friday, seoul("2026-12-22T12:00"))).isEqualTo(4 * 3600);
    assertThat(off.between(seoul("2026-12-19T00:00"), seoul("2026-12-22T09:00"))).isZero();
    // 하루가 끝나는 시각에 딱 맞으면 그날 끝난다
    assertThat(off.add(friday, 3600)).isEqualTo(seoul("2026-12-18T18:00"));
  }

  @Test
  void yearlyHolidaysAndConsecutiveDaysOff() {
    Holiday newYear = day("2020-12-31", "2021-01-01", true);
    assertThat(newYear.contains(LocalDate.parse("2026-12-31"))).isTrue();
    assertThat(newYear.contains(LocalDate.parse("2027-01-01"))).isTrue();
    assertThat(newYear.contains(LocalDate.parse("2027-01-02"))).isFalse();
    Holiday leap = day("2024-02-29", "2024-02-29", true);
    assertThat(leap.contains(LocalDate.parse("2028-02-29"))).isTrue();
    assertThat(leap.contains(LocalDate.parse("2027-02-28"))).isFalse();
    Holiday once = day("2026-09-24", "2026-09-26", false);
    assertThat(once.contains(LocalDate.parse("2026-09-25"))).isTrue();
    assertThat(once.contains(LocalDate.parse("2027-09-25"))).isFalse();
  }

  @Test
  void lunchBreakAndDaylightSaving() {
    WorkCalendar lunch =
        calendar(SEOUL, "{\"mon\": [[\"13:00\", \"18:00\"], [\"09:00\", \"12:00\"]]}");
    assertThat(lunch.add(seoul("2026-12-21T11:00"), 2 * 3600)).isEqualTo(seoul("2026-12-21T14:00"));

    // 2026-03-08 뉴욕: 02시~03시가 없다. 00~06시 근무는 실제로 5시간
    ZoneId ny = ZoneId.of("America/New_York");
    WorkCalendar night =
        calendar(ny, "{\"sun\": [[\"00:00\", \"06:00\"]], \"mon\": [[\"00:00\", \"24:00\"]]}");
    Instant from = LocalDate.parse("2026-03-08").atStartOfDay(ny).toInstant();
    assertThat(night.between(from, LocalDateTime.parse("2026-03-08T12:00").atZone(ny).toInstant()))
        .isEqualTo(5 * 3600);
    assertThat(night.add(from, 29 * 3600))
        .isEqualTo(LocalDate.parse("2026-03-10").atStartOfDay(ny).toInstant());
  }

  @Test
  void invalidHoursAreRefusedAndFarTargetsStop() {
    for (String bad :
        List.of(
            "{}",
            "[]",
            "{\"mon\": []}",
            "{\"xxx\": [[\"09:00\", \"10:00\"]]}",
            "{\"mon\": [[\"09:00\"]]}",
            "{\"mon\": [[\"9:00\", \"10:00\"]]}",
            "{\"mon\": [[\"10:00\", \"09:00\"]]}",
            "{\"mon\": [[\"09:00\", \"12:00\"], [\"11:00\", \"13:00\"]]}")) {
      assertThatThrownBy(() -> WorkCalendar.parseHours(SlaTerms.JSON.readTree(bad)))
          .as(bad)
          .isInstanceOf(WorkCalendar.InvalidHours.class);
    }
    WorkCalendar minute = calendar(SEOUL, "{\"mon\": [[\"09:00\", \"09:01\"]]}");
    assertThatThrownBy(() -> minute.add(Instant.now(), 365L * 86400))
        .isInstanceOf(WorkCalendar.UnreachableException.class);
  }

  @Test
  void pausedTimeMovesTheDueTimeAndTheCopyKeepsEverything() {
    WorkCalendar cal = calendar(SEOUL, WEEKDAYS, day("2026-12-25", "2026-12-25", true));
    SlaTerms terms = new SlaTerms("a", "resolution", false, 8 * 3600, List.of(50, 75), cal);
    SlaTerms copy = SlaTerms.fromJson(terms.toJson());
    assertThat(copy).isEqualTo(terms);

    Instant start = seoul("2026-12-21T09:00");
    SlaClock clock = new SlaClock(copy, start, null, 2 * 3600, null);
    assertThat(clock.due()).isEqualTo(seoul("2026-12-22T10:00"));
    assertThat(clock.at(50)).isEqualTo(seoul("2026-12-21T15:00"));
    assertThat(clock.percent(seoul("2026-12-21T15:00"))).isEqualTo(50);
    assertThat(clock.remaining(seoul("2026-12-22T11:00"))).isEqualTo(-3600);

    SlaClock paused = new SlaClock(copy, start, null, 0, seoul("2026-12-21T10:00"));
    assertThat(paused.elapsed(seoul("2026-12-30T10:00"))).isEqualTo(3600);
    assertThat(paused.passed(100, seoul("2026-12-30T10:00"))).isFalse();
    assertThat(terms.checkpoints()).containsExactly(50, 75, 100);
  }

  @Test
  void dateFieldTargetUsesTheFieldAsTheDueTime() {
    SlaTerms terms = new SlaTerms("a", "other", true, 0, List.of(50), WorkCalendar.ALWAYS);
    Instant start = seoul("2026-12-21T09:00");
    Instant due = seoul("2026-12-21T19:00");
    SlaClock clock = new SlaClock(terms, start, due, 0, null);
    assertThat(clock.at(50)).isEqualTo(seoul("2026-12-21T14:00"));
    assertThat(clock.due()).isEqualTo(due);
    assertThat(clock.remaining(seoul("2026-12-21T20:00"))).isEqualTo(-3600);
    // 시작할 때 이미 지난 기한
    SlaClock late = new SlaClock(terms, due, start, 0, null);
    assertThat(late.percent(due)).isEqualTo(100);
    assertThat(late.late(due)).isTrue();
  }

  @Test
  void thresholdTextIsChecked() {
    assertThat(SlaTerms.parseThresholds(" 75,50, 100,50")).containsExactly(50, 75, 100);
    assertThat(SlaTerms.parseThresholds("")).isEmpty();
    for (String bad : List.of("0", "201", "a", "50,", "1,2,3,4,5,6,7,8,9,10,11")) {
      assertThat(SlaTerms.parseThresholds(bad)).as(bad).isNull();
    }
  }
}
