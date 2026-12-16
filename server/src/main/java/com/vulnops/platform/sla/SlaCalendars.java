package com.vulnops.platform.sla;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.tenant.TenantKey;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 업무 시간표 레코드와 연결한 휴일 달력을 읽는다 (P-16 §3) */
@Component
class SlaCalendars {

  static final String CALENDAR = "sys_work_calendar";
  static final String HOLIDAY_CALENDAR = "sys_holiday_calendar";
  static final String HOLIDAY = "sys_holiday";
  static final String LINK = "sys_work_calendar_holidays";

  private static final String PROP_TIME_ZONE = "vulnops.sys.default_time_zone";

  private final ObjectProvider<RecordService> records;
  private final SystemPropertyService properties;

  SlaCalendars(ObjectProvider<RecordService> records, SystemPropertyService properties) {
    this.records = records;
    this.properties = properties;
  }

  /**
   * @param calendar 시간표 sys_id. null이면 24시간 365일
   */
  WorkCalendar load(TenantKey tenant, UUID calendar) {
    if (calendar == null) {
      return WorkCalendar.ALWAYS;
    }
    RecordContext system = RecordContext.system(tenant);
    RecordData r =
        records
            .getObject()
            .get(system, CALENDAR, calendar, DisplayMode.FALSE)
            .orElseThrow(() -> new IllegalStateException("work calendar not found: " + calendar));
    List<WorkCalendar.Holiday> days = new ArrayList<>();
    for (RecordData link : all(system, LINK, "work_calendar=" + calendar)) {
      for (RecordData h : all(system, HOLIDAY, "calendar=" + link.get("holiday_calendar"))) {
        days.add(holiday(h));
      }
    }
    return new WorkCalendar(
        zone(tenant, (String) r.get("time_zone")),
        WorkCalendar.parseHours(SlaTerms.JSON.readTree((String) r.get("hours"))),
        List.copyOf(days));
  }

  static WorkCalendar.Holiday holiday(RecordData h) {
    LocalDate from = (LocalDate) h.get("start_date");
    LocalDate to = (LocalDate) h.get("end_date");
    return new WorkCalendar.Holiday(
        from, to == null ? from : to, Boolean.TRUE.equals(h.get("repeat_yearly")));
  }

  private ZoneId zone(TenantKey tenant, String name) {
    String v =
        name == null || name.isBlank()
            ? properties
                .get(tenant, PROP_TIME_ZONE)
                .map(SystemPropertyService.Property::value)
                .orElse("")
            : name;
    try {
      return v == null || v.isBlank() ? ZoneOffset.UTC : ZoneId.of(v.trim());
    } catch (DateTimeException e) {
      return ZoneOffset.UTC;
    }
  }

  List<RecordData> all(RecordContext system, String table, String query) {
    EncodedQuery q = EncodedQuery.parse(query + "^ORDERBYsys_id");
    List<RecordData> out = new ArrayList<>();
    while (true) {
      List<RecordData> page =
          records
              .getObject()
              .query(system, table, q, RecordService.MAX_LIMIT, out.size(), DisplayMode.FALSE)
              .rows();
      out.addAll(page);
      if (page.size() < RecordService.MAX_LIMIT) {
        return out;
      }
    }
  }
}
