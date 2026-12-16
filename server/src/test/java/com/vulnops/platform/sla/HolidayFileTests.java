package com.vulnops.platform.sla;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.platform.sla.HolidayFile.Entry;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P-16 §3.1 휴일 파일 해석: CSV와 iCalendar */
class HolidayFileTests {

  private static String text(Entry e) {
    return e.error() != null
        ? e.line() + ":" + e.name() + ":" + e.error().key()
        : e.line() + ":" + e.name() + ":" + e.start() + "~" + e.end() + (e.yearly() ? ":Y" : "");
  }

  @Test
  void csvAcceptsCommonDateFormsQuotesAndOptionalColumns() {
    String csv =
        "﻿날짜,이름,종료일,매년\r\n"
            + "2026-01-01,신정,,yes\r\n"
            + "\r\n"
            + "2026. 2. 16.,\"설날, 연휴\",2026/2/18\r\n"
            + "20260505,\"어린이\"\"날\"\n"
            + "2026-02-30,없는 날\n"
            + "2026-03-01,삼일절,내일";
    assertThat(HolidayFile.csv(csv).stream().map(HolidayFileTests::text))
        .containsExactly(
            "2:신정:2026-01-01~2026-01-01:Y",
            "4:설날, 연휴:2026-02-16~2026-02-18",
            "5:어린이\"날:2026-05-05~2026-05-05",
            "6:없는 날:server.sla.import.date",
            "7:삼일절:server.sla.import.date");
    assertThat(HolidayFile.csv("2026-01-01\tA\n2026-01-02\tB")).hasSize(2);
    assertThat(HolidayFile.csv("")).isEmpty();
  }

  private static String event(String... lines) {
    return "BEGIN:VEVENT\r\n" + String.join("\r\n", lines) + "\r\nEND:VEVENT\r\n";
  }

  @Test
  void icsReadsAllDayEventsAndReportsTheRest() {
    String ics =
        "BEGIN:VCALENDAR\r\nVERSION:2.0\r\n"
            + event(
                "DTSTART;VALUE=DATE:20260216",
                "DTEND;VALUE=DATE:20260219",
                "SUMMARY;LANGUAGE=ko:설날\\, 연",
                " 휴",
                "BEGIN:VALARM",
                "SUMMARY:알람",
                "END:VALARM")
            + event("DTSTART;VALUE=DATE:20200101", "RRULE:FREQ=YEARLY;BYMONTH=1", "SUMMARY:신정")
            + event("DTSTART:20260301T090000Z", "SUMMARY:회의")
            + event("DTSTART;VALUE=DATE:20261126", "RRULE:FREQ=YEARLY;BYDAY=4TH", "SUMMARY:추수")
            + event("DTSTART;VALUE=DATE:20260601", "STATUS:CANCELLED", "SUMMARY:취소")
            + event("DTSTART;VALUE=DATE:20260701", "DURATION:P2D", "SUMMARY:이틀")
            + event("SUMMARY:날짜 없음")
            + "END:VCALENDAR\r\n";
    assertThat(HolidayFile.ics(ics).stream().map(HolidayFileTests::text))
        .containsExactly(
            "1:설날, 연휴:2026-02-16~2026-02-18",
            "2:신정:2020-01-01~2020-01-01:Y",
            "3:회의:server.sla.import.timed",
            "4:추수:server.sla.import.recurrence",
            "6:이틀:2026-07-01~2026-07-02",
            "7:날짜 없음:server.sla.import.date");
  }

  @Test
  void brokenCalendarsAreRefused() {
    for (String bad : List.of("", "2026-01-01,A", "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:x")) {
      assertThatThrownBy(() -> HolidayFile.ics(bad))
          .as(bad)
          .isInstanceOf(HolidayFile.UnreadableException.class);
    }
    assertThat(HolidayFile.date("2026년 1월 2일")).isEqualTo(LocalDate.of(2026, 1, 2));
    assertThat(HolidayFile.date("2026-13-01")).isNull();
    assertThat(HolidayFile.date(null)).isNull();
  }
}
