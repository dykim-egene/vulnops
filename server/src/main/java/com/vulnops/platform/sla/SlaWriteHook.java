package com.vulnops.platform.sla;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** SLA 정의·업무 시간표·휴일의 저장 검사와 사용 중 삭제 방지 (P-16 §3·§4) */
@Component
class SlaWriteHook implements SchemaWriteHook {

  /** 5년 */
  static final int MAX_MINUTES = 5 * 366 * 24 * 60;

  static final int MAX_HOLIDAY_DAYS = 31;

  private static final Set<String> TABLES =
      Set.of(
          SlaDefinition.TABLE,
          SlaCalendars.CALENDAR,
          SlaCalendars.HOLIDAY_CALENDAR,
          SlaCalendars.HOLIDAY);

  private final DictionaryService dictionary;
  private final ObjectProvider<RecordService> records;
  private final SlaCalendars calendars;
  private final ObjectProvider<CalendarUser> users;

  SlaWriteHook(
      DictionaryService dictionary,
      ObjectProvider<RecordService> records,
      SlaCalendars calendars,
      ObjectProvider<CalendarUser> users) {
    this.users = users;
    this.dictionary = dictionary;
    this.records = records;
    this.calendars = calendars;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void beforeSave(Event e) {
    String table = e.table().name();
    if (e.operation() == Operation.DELETE) {
      delete(e, table, e.previous().sysId());
      return;
    }
    List<FieldError> errors = new ArrayList<>();
    switch (table) {
      case SlaCalendars.CALENDAR -> calendar(e.current(), errors);
      case SlaCalendars.HOLIDAY -> holiday(e.current(), errors);
      case SlaDefinition.TABLE -> definition(e, errors);
      default -> {}
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  // ---------------------------------------------------------------- 삭제

  private void delete(Event e, String table, UUID id) {
    switch (table) {
      case SlaDefinition.TABLE ->
          unused(e, SlaEngine.RECORD, "sla=" + id, "SLA_IN_USE", "server.sla.inUse");
      case SlaCalendars.CALENDAR -> {
        unused(
            e,
            SlaDefinition.TABLE,
            "calendar=" + id,
            "WORK_CALENDAR_IN_USE",
            "server.sla.calendarInUse");
        unused(
            e,
            "sys_approval_template_line",
            "calendar=" + id,
            "WORK_CALENDAR_IN_USE",
            "server.sla.calendarInApproval");
        String name = (String) e.previous().get("name");
        if (users.stream().anyMatch(u -> u.uses(e.ctx().tenant(), name))) {
          throw new ApiException(
              HttpStatus.CONFLICT, "WORK_CALENDAR_IN_USE", Msg.of("server.sla.calendarInWorkflow"));
        }
        cascade(e, SlaCalendars.LINK, "work_calendar=" + id);
      }
      case SlaCalendars.HOLIDAY_CALENDAR -> {
        unused(
            e,
            SlaCalendars.LINK,
            "holiday_calendar=" + id,
            "HOLIDAY_CALENDAR_IN_USE",
            "server.sla.holidayCalendarInUse");
        cascade(e, SlaCalendars.HOLIDAY, "calendar=" + id);
      }
      default -> {}
    }
  }

  private void unused(Event e, String table, String query, String code, String message) {
    RecordContext system = RecordContext.system(e.ctx().tenant());
    if (records.getObject().count(system, table, EncodedQuery.parse(query)) > 0) {
      throw new ApiException(HttpStatus.CONFLICT, code, Msg.of(message));
    }
  }

  /** 딸린 메타데이터의 삭제도 Update Set에 남긴다 */
  private void cascade(Event e, String table, String query) {
    for (RecordData r : calendars.all(RecordContext.system(e.ctx().tenant()), table, query)) {
      records.getObject().delete(e.ctx().elevated(), table, r.sysId(), null);
    }
  }

  // ---------------------------------------------------------------- 검사

  private static void calendar(RecordData r, List<FieldError> errors) {
    String zone = (String) r.get("time_zone");
    if (zone != null && !zone.isBlank()) {
      try {
        ZoneId.of(zone.trim());
      } catch (DateTimeException ex) {
        errors.add(new FieldError("time_zone", Msg.of("server.sla.timeZone", zone)));
      }
    }
    if (r.get("hours") instanceof String hours) {
      try {
        WorkCalendar.parseHours(SlaTerms.JSON.readTree(hours));
      } catch (WorkCalendar.InvalidHours ex) {
        errors.add(
            new FieldError(
                "hours",
                switch (ex.key) {
                  case "calendarOverlap" -> Msg.of("server.sla.calendarOverlap", ex.day);
                  case "calendarEmpty" -> Msg.of("server.sla.calendarEmpty");
                  default -> Msg.of("server.sla.calendarHours");
                }));
      }
    }
  }

  static boolean validRange(LocalDate from, LocalDate to) {
    return !to.isBefore(from) && to.isBefore(from.plusDays(MAX_HOLIDAY_DAYS));
  }

  private static void holiday(RecordData r, List<FieldError> errors) {
    if (r.get("start_date") instanceof LocalDate from
        && r.get("end_date") instanceof LocalDate to
        && !validRange(from, to)) {
      errors.add(new FieldError("end_date", Msg.of("server.sla.holidayRange", MAX_HOLIDAY_DAYS)));
    }
  }

  private void definition(Event e, List<FieldError> errors) {
    RecordData r = e.current();
    String name = (String) r.get("table_name");
    TableMeta table =
        name == null || name.startsWith("sys")
            ? null
            : dictionary.table(e.ctx().tenant(), name).orElse(null);
    if (table == null) {
      errors.add(new FieldError("table_name", Msg.of("server.sla.table", name)));
      return;
    }
    for (String f : List.of("start_condition", "pause_condition", "stop_condition")) {
      condition(table, f, (String) r.get(f), errors);
    }
    dateField(table, "start_field", (String) r.get("start_field"), false, errors);
    if ("field".equals(r.get("target_type"))) {
      dateField(table, "target_field", (String) r.get("target_field"), true, errors);
    } else {
      int minutes = r.get("duration_minutes") instanceof Number n ? n.intValue() : 0;
      if (minutes < 1 || minutes > MAX_MINUTES) {
        errors.add(new FieldError("duration_minutes", Msg.of("server.sla.duration", MAX_MINUTES)));
      } else if (errors.isEmpty() && r.get("calendar") instanceof UUID calendar) {
        try {
          calendars.load(e.ctx().tenant(), calendar).add(Instant.now(), minutes * 60L);
        } catch (WorkCalendar.UnreachableException ex) {
          errors.add(new FieldError("duration_minutes", Msg.of("server.sla.unreachable")));
        }
      }
    }
    assignment(
        table,
        "assignee_field",
        "sys_user",
        r,
        Boolean.TRUE.equals(r.get("notify_assignee")),
        errors);
    assignment(
        table,
        "group_field",
        "sys_user_group",
        r,
        Boolean.TRUE.equals(r.get("notify_group")) || Boolean.TRUE.equals(r.get("notify_manager")),
        errors);
    if (SlaTerms.parseThresholds((String) r.get("thresholds")) == null) {
      errors.add(new FieldError("thresholds", Msg.of("server.sla.thresholds")));
    }
  }

  /** Encoded Query만. 동적 값({@code javascript:})은 저장할 때마다 결과가 달라지므로 받지 않는다 */
  private static void condition(
      TableMeta table, String field, String condition, List<FieldError> errors) {
    if (condition == null || condition.isBlank()) {
      return; // 필수 여부는 딕셔너리가 검사한다
    }
    EncodedQuery q;
    try {
      q = EncodedQuery.parse(condition);
    } catch (ApiException ex) {
      errors.add(new FieldError(field, Msg.of("server.sla.condition", condition)));
      return;
    }
    boolean unknown =
        q.fieldPaths().stream()
            .map(p -> p.contains(".") ? p.substring(0, p.indexOf('.')) : p)
            .anyMatch(p -> table.activeField(p).isEmpty());
    if (unknown || condition.contains("javascript:")) {
      errors.add(new FieldError(field, Msg.of("server.sla.condition", condition)));
    }
  }

  /** 알림을 받을 사람·그룹을 가리키는 reference 필드 */
  private static void assignment(
      TableMeta table,
      String field,
      String reference,
      RecordData r,
      boolean required,
      List<FieldError> errors) {
    String value = (String) r.get(field);
    boolean blank = value == null || value.isBlank();
    if (blank) {
      if (required) {
        errors.add(new FieldError(field, Msg.of("server.sla.assignmentRequired")));
      }
      return;
    }
    if (table.activeField(value.trim()).filter(f -> reference.equals(f.reference())).isEmpty()) {
      errors.add(
          new FieldError(field, Msg.of("server.sla.assignmentField", value.trim(), reference)));
    }
  }

  private static void dateField(
      TableMeta table, String field, String value, boolean required, List<FieldError> errors) {
    boolean blank = value == null || value.isBlank();
    if (blank && !required) {
      return;
    }
    if (blank
        || table.activeField(value.trim()).filter(f -> f.type() == FieldType.DATE_TIME).isEmpty()) {
      errors.add(
          new FieldError(field, Msg.of("server.sla.dateField", blank ? "\"\"" : value.trim())));
    }
  }
}
