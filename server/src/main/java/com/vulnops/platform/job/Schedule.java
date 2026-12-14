package com.vulnops.platform.job;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordData;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.zone.ZoneOffsetTransition;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** 예약 일정 5종과 다음 실행 시각 계산 (P-12 §A.5). */
public sealed interface Schedule {

  int MIN_INTERVAL_MINUTES = 5;
  int MAX_INTERVAL_MINUTES = 525_600;

  /**
   * {@code after}보다 뒤의 첫 실행 시각.
   *
   * @param anchor 간격 일정의 기준 (지난 예정 시각). 처음이면 null
   */
  Optional<Instant> next(Instant after, Instant anchor);

  /** 일정이 바뀌었는지 비교하는 값 */
  String fingerprint();

  record Daily(LocalTime time, ZoneId zone) implements Schedule {
    @Override
    public Optional<Instant> next(Instant after, Instant anchor) {
      return nextDay(after, time, zone, d -> true);
    }

    @Override
    public String fingerprint() {
      return "daily " + time + " " + zone;
    }
  }

  record Weekly(Set<DayOfWeek> days, LocalTime time, ZoneId zone) implements Schedule {
    @Override
    public Optional<Instant> next(Instant after, Instant anchor) {
      return nextDay(after, time, zone, d -> days.contains(d.getDayOfWeek()));
    }

    @Override
    public String fingerprint() {
      return "weekly " + new TreeSet<>(days) + " " + time + " " + zone;
    }
  }

  /** 그 날짜가 없는 달은 말일에 실행한다. 31이면 항상 말일이다. */
  record Monthly(int day, LocalTime time, ZoneId zone) implements Schedule {
    @Override
    public Optional<Instant> next(Instant after, Instant anchor) {
      return nextDay(
          after,
          time,
          zone,
          d -> d.getDayOfMonth() == Math.min(day, YearMonth.from(d).lengthOfMonth()));
    }

    @Override
    public String fingerprint() {
      return "monthly " + day + " " + time + " " + zone;
    }
  }

  record Interval(Duration every) implements Schedule {
    @Override
    public Optional<Instant> next(Instant after, Instant anchor) {
      if (anchor == null) {
        return Optional.of(after.plus(every));
      }
      if (anchor.isAfter(after)) {
        return Optional.of(anchor);
      }
      long passed = Duration.between(anchor, after).dividedBy(every);
      return Optional.of(anchor.plus(every.multipliedBy(passed + 1)));
    }

    @Override
    public String fingerprint() {
      return "interval " + every;
    }
  }

  record Once(Instant at) implements Schedule {
    @Override
    public Optional<Instant> next(Instant after, Instant anchor) {
      return at.isAfter(after) ? Optional.of(at) : Optional.empty();
    }

    @Override
    public String fingerprint() {
      return "once " + at;
    }
  }

  private static Optional<Instant> nextDay(
      Instant after, LocalTime time, ZoneId zone, Predicate<LocalDate> runs) {
    LocalDate day = after.atZone(zone).toLocalDate();
    // 매월 일정도 두 달 안에 반드시 있다
    for (int i = 0; i < 63; i++, day = day.plusDays(1)) {
      if (runs.test(day)) {
        Instant at = instant(day.atTime(time), zone);
        if (at.isAfter(after)) {
          return Optional.of(at);
        }
      }
    }
    return Optional.empty();
  }

  /** 서머타임으로 없는 시각은 건너뛴 직후의 시각, 두 번 있는 시각은 앞의 것 */
  private static Instant instant(LocalDateTime local, ZoneId zone) {
    ZoneOffsetTransition t = zone.getRules().getTransition(local);
    return t != null && t.isGap() ? t.getInstant() : local.atZone(zone).toInstant();
  }

  // ---------------------------------------------------------------- 정의 레코드

  Pattern TIME = Pattern.compile("^([01]\\d|2[0-3]):[0-5]\\d$");
  Pattern DAYS = Pattern.compile("^[1-7](\\s*,\\s*[1-7])*$");

  /**
   * {@code sysauto_script} 레코드의 일정.
   *
   * @param errors 잘못된 필드를 더한다
   * @return 잘못된 값이 있으면 null
   */
  static Schedule parse(RecordData r, ZoneId defaultZone, List<FieldError> errors) {
    return parse(r::get, defaultZone, errors);
  }

  /**
   * 필드 이름 → 값으로 받은 일정 ({@code schedule}, {@code run_time}, {@code days_of_week}, {@code
   * day_of_month}, {@code interval_minutes}, {@code run_at}, {@code time_zone}). {@code run_at}은
   * {@link OffsetDateTime} 또는 ISO-8601 글자
   *
   * @param errors 잘못된 필드를 더한다
   * @return 잘못된 값이 있으면 null
   */
  static Schedule parse(
      java.util.function.Function<String, Object> r, ZoneId defaultZone, List<FieldError> errors) {
    int before = errors.size();
    String type = text(r, "schedule");
    ZoneId zone = defaultZone;
    String zoneName = text(r, "time_zone");
    if (!zoneName.isEmpty()) {
      if (ZoneId.getAvailableZoneIds().contains(zoneName)) {
        zone = ZoneId.of(zoneName);
      } else {
        errors.add(new FieldError("time_zone", Msg.of("server.schedule.timeZone")));
      }
    }
    LocalTime time = null;
    if (Set.of("daily", "weekly", "monthly").contains(type)) {
      if (TIME.matcher(text(r, "run_time")).matches()) {
        time = LocalTime.parse(text(r, "run_time"));
      } else {
        errors.add(new FieldError("run_time", Msg.of("server.schedule.runTime")));
      }
    }
    Schedule result = null;
    switch (type) {
      case "daily" -> result = new Daily(time, zone);
      case "weekly" -> {
        Set<DayOfWeek> days = new TreeSet<>();
        if (DAYS.matcher(text(r, "days_of_week")).matches()) {
          for (String d : text(r, "days_of_week").split(",")) {
            days.add(DayOfWeek.of(Integer.parseInt(d.trim())));
          }
        } else {
          errors.add(new FieldError("days_of_week", Msg.of("server.schedule.daysOfWeek")));
        }
        result = new Weekly(days, time, zone);
      }
      case "monthly" -> result = new Monthly(number(r, "day_of_month", 1, 31, errors), time, zone);
      case "interval" ->
          result =
              new Interval(
                  Duration.ofMinutes(
                      number(
                          r,
                          "interval_minutes",
                          MIN_INTERVAL_MINUTES,
                          MAX_INTERVAL_MINUTES,
                          errors)));
      case "once" -> {
        Object runAt = r.apply("run_at");
        if (runAt instanceof String s && !s.isBlank()) {
          try {
            runAt = OffsetDateTime.parse(s.trim());
          } catch (java.time.format.DateTimeParseException e) {
            runAt = null;
          }
        }
        if (runAt instanceof OffsetDateTime at) {
          result = new Once(at.toInstant());
        } else {
          errors.add(new FieldError("run_at", Msg.of("server.field.required")));
        }
      }
      default -> errors.add(new FieldError("schedule", Msg.of("server.field.invalidChoice")));
    }
    return errors.size() == before ? result : null;
  }

  private static int number(
      java.util.function.Function<String, Object> r,
      String field,
      int min,
      int max,
      List<FieldError> errors) {
    if (r.apply(field) instanceof Number n && n.longValue() >= min && n.longValue() <= max) {
      return n.intValue();
    }
    errors.add(new FieldError(field, Msg.of("server.schedule.range", min, max)));
    return min;
  }

  private static String text(java.util.function.Function<String, Object> r, String field) {
    return r.apply(field) instanceof String s ? s.trim() : "";
  }
}
