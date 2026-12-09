package com.vulnops.platform.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.vulnops.platform.job.Schedule.Daily;
import com.vulnops.platform.job.Schedule.Interval;
import com.vulnops.platform.job.Schedule.Monthly;
import com.vulnops.platform.job.Schedule.Once;
import com.vulnops.platform.job.Schedule.Weekly;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P-12 §A.5 다음 실행 시각 계산 */
class ScheduleTest {

  private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  @Test
  void dailyUsesTheTimeZone() {
    Schedule s = new Daily(LocalTime.of(3, 0), SEOUL);
    assertNext(s, "2026-12-08T17:59:59Z", "2026-12-08T18:00:00Z");
    // 정확히 그 시각이면 다음 날
    assertNext(s, "2026-12-08T18:00:00Z", "2026-12-09T18:00:00Z");
  }

  @Test
  void weeklyRunsOnTheChosenDays() {
    // 2026-12-08은 화요일
    Schedule s = new Weekly(Set.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), LocalTime.of(9, 0), SEOUL);
    assertNext(s, "2026-12-08T00:00:00Z", "2026-12-11T00:00:00Z");
    assertNext(s, "2026-12-11T00:00:00Z", "2026-12-14T00:00:00Z");
  }

  @Test
  void monthlyUsesTheLastDayOfShortMonths() {
    Schedule s = new Monthly(31, LocalTime.NOON, ZoneId.of("UTC"));
    assertNext(s, "2027-01-31T12:00:00Z", "2027-02-28T12:00:00Z");
    assertNext(s, "2027-02-28T12:00:00Z", "2027-03-31T12:00:00Z");
    assertNext(s, "2028-02-01T00:00:00Z", "2028-02-29T12:00:00Z");
    Schedule first = new Monthly(1, LocalTime.NOON, ZoneId.of("UTC"));
    assertNext(first, "2027-01-01T12:00:00Z", "2027-02-01T12:00:00Z");
  }

  @Test
  void daylightSavingRunsOncePerDay() {
    // 2027-03-14 02:00 → 03:00: 02:30은 없으므로 03:00(EDT)에 실행
    Schedule gap = new Daily(LocalTime.of(2, 30), NEW_YORK);
    assertNext(gap, "2027-03-13T12:00:00Z", "2027-03-14T07:00:00Z");
    assertNext(gap, "2027-03-14T07:00:00Z", "2027-03-15T06:30:00Z");
    // 2027-11-07 01:30은 두 번: 앞의 것만
    Schedule overlap = new Daily(LocalTime.of(1, 30), NEW_YORK);
    assertNext(overlap, "2027-11-06T12:00:00Z", "2027-11-07T05:30:00Z");
    assertNext(overlap, "2027-11-07T05:30:00Z", "2027-11-08T06:30:00Z");
  }

  @Test
  void intervalKeepsItsRhythmAndSkipsOverlappedRounds() {
    Schedule s = new Interval(Duration.ofMinutes(5));
    Instant anchor = Instant.parse("2026-12-08T10:00:00Z");
    assertThat(s.next(anchor, null)).contains(Instant.parse("2026-12-08T10:05:00Z"));
    // 12분 걸린 실행: 10:05·10:10은 건너뛴다
    assertThat(s.next(Instant.parse("2026-12-08T10:12:00Z"), anchor))
        .contains(Instant.parse("2026-12-08T10:15:00Z"));
    // 앞당겨 실행한 경우 원래 예정 시각이 남는다
    assertThat(s.next(Instant.parse("2026-12-08T09:58:00Z"), anchor)).contains(anchor);
  }

  @Test
  void onceRunsOnlyOnce() {
    Instant at = Instant.parse("2026-12-08T10:00:00Z");
    assertThat(new Once(at).next(at.minusSeconds(1), null)).contains(at);
    assertThat(new Once(at).next(at, null)).isEmpty();
  }

  private static void assertNext(Schedule s, String after, String expected) {
    assertThat(s.next(Instant.parse(after), null)).contains(Instant.parse(expected));
  }
}
