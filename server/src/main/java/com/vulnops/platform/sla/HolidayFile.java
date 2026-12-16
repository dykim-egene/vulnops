package com.vulnops.platform.sla;

import com.vulnops.common.Msg;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 휴일 파일 해석 (P-16 §3.1). CSV는 {@code 날짜,이름[,종료일][,매년 반복]}, iCalendar는 종일 일정만. 해석할 수 없는 항목은 버리지 않고
 * 이유와 함께 돌려준다.
 */
final class HolidayFile {

  /**
   * @param line CSV는 줄 번호, iCalendar는 일정 순번
   * @param error null이 아니면 가져올 수 없는 항목
   */
  record Entry(int line, String name, LocalDate start, LocalDate end, boolean yearly, Msg error) {

    static Entry failed(int line, String name, Msg error) {
      return new Entry(line, name, null, null, false, error);
    }
  }

  /** 파일 전체를 읽을 수 없다 */
  static final class UnreadableException extends RuntimeException {}

  /** 구분자는 {@code - / .}와 한글 연월일 */
  private static final Pattern DATE =
      Pattern.compile(
          "(\\d{4})\\s*[-/.\\uB144]\\s*(\\d{1,2})\\s*[-/.\\uC6D4]\\s*(\\d{1,2})\\s*[.\\uC77C]?");

  private static final Pattern DAYS = Pattern.compile("P(\\d{1,3})([DW])");
  private static final Set<String> YES = Set.of("y", "yes", "true", "1", "o");

  private HolidayFile() {}

  /** {@code 2026-01-01}, {@code 2026/1/1}, {@code 2026. 1. 1.}, {@code 20260101}. 아니면 null */
  static LocalDate date(String text) {
    String v = text == null ? "" : text.trim();
    try {
      if (v.matches("\\d{8}")) {
        return LocalDate.parse(v, DateTimeFormatter.BASIC_ISO_DATE);
      }
      Matcher m = DATE.matcher(v);
      return m.matches()
          ? LocalDate.of(
              Integer.parseInt(m.group(1)),
              Integer.parseInt(m.group(2)),
              Integer.parseInt(m.group(3)))
          : null;
    } catch (DateTimeException e) {
      return null;
    }
  }

  // ---------------------------------------------------------------- CSV

  private record Row(int line, List<String> cells) {}

  static List<Entry> csv(String content) {
    List<Row> rows = rows(content.startsWith("﻿") ? content.substring(1) : content);
    List<Entry> out = new ArrayList<>();
    for (int i = 0; i < rows.size(); i++) {
      Row r = rows.get(i);
      String first = cell(r, 0);
      // 첫 줄의 첫 칸에 숫자가 없으면 제목 줄
      if (i == 0 && first.chars().noneMatch(Character::isDigit)) {
        continue;
      }
      String name = cell(r, 1);
      LocalDate start = date(first);
      String last = cell(r, 2);
      LocalDate end = last.isEmpty() ? start : date(last);
      if (start == null || end == null) {
        out.add(
            Entry.failed(
                r.line(), name, Msg.of("server.sla.import.date", start == null ? first : last)));
      } else {
        boolean yearly = YES.contains(cell(r, 3).toLowerCase(Locale.ROOT));
        out.add(new Entry(r.line(), name, start, end, yearly, null));
      }
    }
    return out;
  }

  private static String cell(Row r, int i) {
    return i < r.cells().size() ? r.cells().get(i).trim() : "";
  }

  /** 따옴표 안의 구분자·줄바꿈을 지킨다. 구분자는 첫 줄에 나온 쉼표·탭·세미콜론 */
  private static List<Row> rows(String text) {
    String head = text.lines().filter(l -> !l.isBlank()).findFirst().orElse("");
    char separator = head.indexOf('\t') >= 0 ? '\t' : head.indexOf(',') >= 0 ? ',' : ';';
    List<Row> out = new ArrayList<>();
    List<String> cells = new ArrayList<>();
    StringBuilder cell = new StringBuilder();
    boolean quoted = false;
    int line = 1;
    int start = 1;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '\n') {
        line++;
      }
      if (quoted) {
        if (c != '"') {
          cell.append(c);
        } else if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
          cell.append('"');
          i++;
        } else {
          quoted = false;
        }
      } else if (c == '"' && cell.toString().isBlank()) {
        cell.setLength(0);
        quoted = true;
      } else if (c == separator) {
        cells.add(cell.toString());
        cell.setLength(0);
      } else if (c == '\n') {
        add(out, start, cells, cell);
        cells = new ArrayList<>();
        start = line;
      } else if (c != '\r') {
        cell.append(c);
      }
    }
    add(out, start, cells, cell);
    return out;
  }

  private static void add(List<Row> out, int line, List<String> cells, StringBuilder cell) {
    cells.add(cell.toString());
    cell.setLength(0);
    if (cells.stream().anyMatch(v -> !v.isBlank())) {
      out.add(new Row(line, cells));
    }
  }

  // ---------------------------------------------------------------- iCalendar

  private record Property(String name, String params, String value) {}

  static List<Entry> ics(String content) {
    // 이어진 줄(RFC 5545 §3.1)을 붙인다
    List<String> lines = content.replace("﻿", "").replaceAll("\r?\n[ \t]", "").lines().toList();
    if (lines.stream().noneMatch(l -> l.trim().equalsIgnoreCase("BEGIN:VCALENDAR"))) {
      throw new UnreadableException();
    }
    List<Entry> out = new ArrayList<>();
    List<Property> event = null;
    int nested = 0;
    int number = 0;
    for (String l : lines) {
      String line = l.trim();
      String upper = line.toUpperCase(Locale.ROOT);
      if (upper.equals("BEGIN:VEVENT")) {
        event = new ArrayList<>();
        nested = 0;
        number++;
      } else if (event == null) {
        continue;
      } else if (upper.equals("END:VEVENT")) {
        Entry e = event(number, event);
        if (e != null) {
          out.add(e);
        }
        event = null;
      } else if (upper.startsWith("BEGIN:")) {
        nested++; // VALARM
      } else if (upper.startsWith("END:")) {
        nested--;
      } else if (nested == 0) {
        property(line, event);
      }
    }
    if (event != null) {
      throw new UnreadableException(); // 잘린 파일
    }
    return out;
  }

  private static void property(String line, List<Property> event) {
    boolean quoted = false;
    int params = -1;
    for (int i = 0; i < line.length(); i++) {
      char c = line.charAt(i);
      if (c == '"') {
        quoted = !quoted;
      } else if (!quoted && c == ';' && params < 0) {
        params = i;
      } else if (!quoted && c == ':') {
        String name = line.substring(0, params < 0 ? i : params).toUpperCase(Locale.ROOT);
        String p = params < 0 ? "" : line.substring(params, i).toUpperCase(Locale.ROOT);
        event.add(new Property(name, p, line.substring(i + 1).trim()));
        return;
      }
    }
  }

  private static Property find(List<Property> event, String name) {
    return event.stream().filter(p -> p.name().equals(name)).findFirst().orElse(null);
  }

  /** 취소된 일정은 null */
  private static Entry event(int number, List<Property> event) {
    Property status = find(event, "STATUS");
    if (status != null && status.value().equalsIgnoreCase("CANCELLED")) {
      return null;
    }
    Property summary = find(event, "SUMMARY");
    String name = summary == null ? "" : unescape(summary.value());
    Property from = find(event, "DTSTART");
    LocalDate start = from == null ? null : allDay(from);
    if (start == null) {
      boolean timed = from != null && from.value().contains("T");
      return Entry.failed(
          number,
          name,
          timed
              ? Msg.of("server.sla.import.timed")
              : Msg.of("server.sla.import.date", from == null ? "" : from.value()));
    }
    LocalDate end = start;
    Property to = find(event, "DTEND");
    Property duration = find(event, "DURATION");
    if (to != null) {
      end = allDay(to);
      if (end == null) {
        return Entry.failed(number, name, Msg.of("server.sla.import.date", to.value()));
      }
      // DTEND는 마지막 날의 다음 날
      end = end.isAfter(start) ? end.minusDays(1) : end;
    } else if (duration != null) {
      Matcher m = DAYS.matcher(duration.value().toUpperCase(Locale.ROOT));
      if (!m.matches()) {
        return Entry.failed(number, name, Msg.of("server.sla.import.timed"));
      }
      int days = Integer.parseInt(m.group(1)) * (m.group(2).equals("W") ? 7 : 1);
      end = start.plusDays(Math.max(1, days) - 1L);
    }
    Property rule = find(event, "RRULE");
    if (find(event, "RDATE") != null
        || find(event, "EXDATE") != null
        || find(event, "RECURRENCE-ID") != null
        || rule != null && !everyYear(rule.value(), start)) {
      return Entry.failed(number, name, Msg.of("server.sla.import.recurrence"));
    }
    return new Entry(number, name, start, end, rule != null, null);
  }

  private static LocalDate allDay(Property p) {
    return p.value().matches("\\d{8}") ? date(p.value()) : null;
  }

  /** 해마다 같은 날 끝없이 반복하는 규칙만 */
  private static boolean everyYear(String rule, LocalDate start) {
    boolean yearly = false;
    for (String part : rule.toUpperCase(Locale.ROOT).split(";")) {
      switch (part.trim()) {
        case "FREQ=YEARLY" -> yearly = true;
        case "INTERVAL=1", "" -> {}
        default -> {
          if (!part.startsWith("WKST=")
              && !part.equals("BYMONTH=" + start.getMonthValue())
              && !part.equals("BYMONTHDAY=" + start.getDayOfMonth())) {
            return false;
          }
        }
      }
    }
    return yearly;
  }

  private static String unescape(String text) {
    return text.replaceAll("\\\\[nN]", " ").replaceAll("\\\\([,;\\\\])", "$1").trim();
  }
}
