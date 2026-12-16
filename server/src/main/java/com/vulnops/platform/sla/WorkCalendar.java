package com.vulnops.platform.sla;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.Year;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 업무 시간 계산 (P-16 §3). 근무 구간은 시간표의 시간대에서 정하고 실제 흐른 시간으로 센다 (서머타임 포함). 휴일은 날짜 단위다.
 *
 * @param hours 요일별 근무 구간. null이면 24시간 365일
 */
record WorkCalendar(ZoneId zone, Map<DayOfWeek, List<Span>> hours, List<Holiday> holidays) {

  /** 업무 시간표를 고르지 않은 SLA */
  static final WorkCalendar ALWAYS = new WorkCalendar(ZoneOffset.UTC, null, List.of());

  /** 이보다 멀리 계산하지 않는다 (업무 시간이 거의 없는 시간표) */
  static final int MAX_YEARS = 20;

  private static final int DAY = 24 * 60;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Map<String, DayOfWeek> DAYS =
      Map.of(
          "mon", DayOfWeek.MONDAY,
          "tue", DayOfWeek.TUESDAY,
          "wed", DayOfWeek.WEDNESDAY,
          "thu", DayOfWeek.THURSDAY,
          "fri", DayOfWeek.FRIDAY,
          "sat", DayOfWeek.SATURDAY,
          "sun", DayOfWeek.SUNDAY);

  /** 자정부터의 분. {@code to}는 1440(24:00)까지 */
  record Span(int from, int to) {}

  /**
   * @param to 마지막 날 (포함)
   * @param yearly 해마다 같은 월·일
   */
  record Holiday(LocalDate from, LocalDate to, boolean yearly) {

    boolean contains(LocalDate date) {
      if (!yearly) {
        return !date.isBefore(from) && !date.isAfter(to);
      }
      // 해를 넘는 연휴(12-31~01-01)는 지난해에 시작한 것도 본다
      long days = to.toEpochDay() - from.toEpochDay();
      for (int year = date.getYear() - 1; year <= date.getYear(); year++) {
        if (from.getMonthValue() == 2 && from.getDayOfMonth() == 29 && !Year.isLeap(year)) {
          continue;
        }
        LocalDate start = from.withYear(year);
        if (!date.isBefore(start) && !date.isAfter(start.plusDays(days))) {
          return true;
        }
      }
      return false;
    }
  }

  static class InvalidHours extends RuntimeException {
    /** {@code server.sla.} 뒤의 문구 키 */
    final String key;

    final String day;

    InvalidHours(String key, String day) {
      super(key);
      this.key = key;
      this.day = day;
    }
  }

  /** 목표 시각이 {@link #MAX_YEARS}년 안에 없다 */
  static class UnreachableException extends RuntimeException {}

  /** {@code {"mon": [["09:00", "18:00"]]}} */
  static Map<DayOfWeek, List<Span>> parseHours(JsonNode node) {
    if (node == null || !node.isObject()) {
      throw new InvalidHours("calendarHours", null);
    }
    Map<DayOfWeek, List<Span>> out = new EnumMap<>(DayOfWeek.class);
    for (Map.Entry<String, JsonNode> e : node.properties()) {
      DayOfWeek day = DAYS.get(e.getKey());
      if (day == null || !e.getValue().isArray()) {
        throw new InvalidHours("calendarHours", e.getKey());
      }
      List<Span> spans = new ArrayList<>();
      for (JsonNode s : e.getValue()) {
        if (!s.isArray() || s.size() != 2) {
          throw new InvalidHours("calendarHours", e.getKey());
        }
        spans.add(new Span(minutes(s.get(0), e.getKey()), minutes(s.get(1), e.getKey())));
      }
      spans.sort(Comparator.comparingInt(Span::from));
      int last = 0;
      for (Span s : spans) {
        if (s.from() < last || s.to() <= s.from()) {
          throw new InvalidHours("calendarOverlap", e.getKey());
        }
        last = s.to();
      }
      if (!spans.isEmpty()) {
        out.put(day, List.copyOf(spans));
      }
    }
    if (out.isEmpty()) {
      throw new InvalidHours("calendarEmpty", null);
    }
    return out;
  }

  private static int minutes(JsonNode n, String day) {
    String v = n.isString() ? n.asString() : "";
    if ("24:00".equals(v)) {
      return DAY;
    }
    if (!v.matches("([01]\\d|2[0-3]):[0-5]\\d")) {
      throw new InvalidHours("calendarHours", day);
    }
    return LocalTime.parse(v).toSecondOfDay() / 60;
  }

  /** 두 시각 사이의 업무 시간(초). {@code to}가 앞이면 0 */
  long between(Instant from, Instant to) {
    if (!to.isAfter(from)) {
      return 0;
    }
    if (hours == null) {
      return Duration.between(from, to).toSeconds();
    }
    Duration total = Duration.ZERO;
    LocalDate last = to.atZone(zone).toLocalDate();
    for (LocalDate d = from.atZone(zone).toLocalDate(); !d.isAfter(last); d = d.plusDays(1)) {
      for (Span s : spans(d)) {
        Instant a = max(from, at(d, s.from()));
        Instant b = min(to, at(d, s.to()));
        if (b.isAfter(a)) {
          total = total.plus(Duration.between(a, b));
        }
      }
    }
    return total.toSeconds();
  }

  /** 시작 시각에 업무 시간을 더한 시각 */
  Instant add(Instant from, long seconds) {
    if (hours == null || seconds <= 0) {
      return from.plusSeconds(Math.max(0, seconds));
    }
    Duration left = Duration.ofSeconds(seconds);
    LocalDate first = from.atZone(zone).toLocalDate();
    LocalDate limit = first.plusYears(MAX_YEARS);
    for (LocalDate d = first; d.isBefore(limit); d = d.plusDays(1)) {
      for (Span s : spans(d)) {
        Instant a = max(from, at(d, s.from()));
        Instant b = at(d, s.to());
        if (!b.isAfter(a)) {
          continue;
        }
        Duration span = Duration.between(a, b);
        if (span.compareTo(left) >= 0) {
          return a.plus(left);
        }
        left = left.minus(span);
      }
    }
    throw new UnreachableException();
  }

  private List<Span> spans(LocalDate date) {
    List<Span> spans = hours.get(date.getDayOfWeek());
    return spans == null || holidays.stream().anyMatch(h -> h.contains(date)) ? List.of() : spans;
  }

  private Instant at(LocalDate date, int minutes) {
    return minutes == DAY
        ? date.plusDays(1).atStartOfDay(zone).toInstant()
        : date.atTime(minutes / 60, minutes % 60).atZone(zone).toInstant();
  }

  private static Instant max(Instant a, Instant b) {
    return a.isAfter(b) ? a : b;
  }

  private static Instant min(Instant a, Instant b) {
    return a.isBefore(b) ? a : b;
  }

  // ---------------------------------------------------------------- 시작할 때의 사본 (§5)

  ObjectNode toJson() {
    ObjectNode n = JSON.createObjectNode();
    n.put("zone", zone.getId());
    ObjectNode h = n.putObject("hours");
    DAYS.forEach((name, day) -> {
      List<Span> spans = hours.get(day);
      if (spans != null) {
        ArrayNode list = h.putArray(name);
        spans.forEach(s -> list.addArray().add(time(s.from())).add(time(s.to())));
      }
    });
    ArrayNode days = n.putArray("holidays");
    for (Holiday d : holidays) {
      days.addObject()
          .put("from", d.from().toString())
          .put("to", d.to().toString())
          .put("yearly", d.yearly());
    }
    return n;
  }

  static WorkCalendar fromJson(JsonNode n) {
    if (n == null || !n.isObject()) {
      return ALWAYS;
    }
    List<Holiday> days = new ArrayList<>();
    for (JsonNode d : n.path("holidays")) {
      days.add(
          new Holiday(
              LocalDate.parse(d.path("from").asString()),
              LocalDate.parse(d.path("to").asString()),
              d.path("yearly").asBoolean()));
    }
    return new WorkCalendar(
        ZoneId.of(n.path("zone").asString()), parseHours(n.path("hours")), List.copyOf(days));
  }

  private static String time(int minutes) {
    return "%02d:%02d".formatted(minutes / 60, minutes % 60);
  }
}
