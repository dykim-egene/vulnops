package com.vulnops.platform.sla;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 다른 기능의 기한을 업무 시간으로 계산한다 (P-16 §8: 결재 차수, 워크플로우 작업·대기). 시간표를 찾을 수 없거나 기한에 닿을 수 없으면 24시간 기준으로 계산하고
 * 시스템 로그에 남긴다. 결재와 워크플로우를 멈추지 않기 위해서다.
 */
@Component
public class WorkCalendars {

  private final SlaCalendars calendars;
  private final SyslogWriter syslog;

  WorkCalendars(SlaCalendars calendars, SyslogWriter syslog) {
    this.calendars = calendars;
    this.syslog = syslog;
  }

  public Set<String> names(TenantKey tenant) {
    Set<String> out = new HashSet<>();
    for (RecordData r : rows(tenant)) {
      out.add((String) r.get("name"));
    }
    return out;
  }

  /**
   * @param calendar 시간표 sys_id (없으면 null: 24시간 기준)
   * @param what 시스템 로그에 남길 쓰는 곳
   */
  public OffsetDateTime after(
      TenantKey tenant, UUID calendar, OffsetDateTime from, Duration time, String what) {
    if (calendar == null) {
      return from.plus(time);
    }
    boolean exists = rows(tenant).stream().anyMatch(r -> r.sysId().equals(calendar));
    return after(tenant, exists ? calendar : null, calendar.toString(), from, time, what);
  }

  /**
   * @param calendar 시간표 이름 (없으면 null: 24시간 기준)
   */
  public OffsetDateTime after(
      TenantKey tenant, String calendar, OffsetDateTime from, Duration time, String what) {
    if (calendar == null) {
      return from.plus(time);
    }
    UUID id =
        rows(tenant).stream()
            .filter(r -> calendar.equals(r.get("name")))
            .map(RecordData::sysId)
            .findFirst()
            .orElse(null);
    return after(tenant, id, calendar, from, time, what);
  }

  private OffsetDateTime after(
      TenantKey tenant, UUID id, String label, OffsetDateTime from, Duration time, String what) {
    String problem = "was not found";
    if (id != null) {
      try {
        return calendars
            .load(tenant, id)
            .add(from.toInstant(), time.toSeconds())
            .atOffset(ZoneOffset.UTC);
      } catch (WorkCalendar.UnreachableException e) {
        problem = "has too few working hours";
      }
    }
    syslog.write(
        tenant,
        RecordContext.SYSTEM_USER,
        List.of(
            new SyslogWriter.Entry(
                SyslogWriter.Level.ERROR,
                "work_calendar",
                SlaCalendars.CALENDAR,
                id,
                what
                    + ": work calendar "
                    + label
                    + " "
                    + problem
                    + ". The due time was counted in calendar hours")));
    return from.plus(time);
  }

  private List<RecordData> rows(TenantKey tenant) {
    return calendars.all(RecordContext.system(tenant), SlaCalendars.CALENDAR, "nameISNOTEMPTY");
  }
}
