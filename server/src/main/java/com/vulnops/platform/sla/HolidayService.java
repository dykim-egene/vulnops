package com.vulnops.platform.sla;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.sla.WorkCalendar.Holiday;
import com.vulnops.tenant.TenantJdbc;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 휴일 달력의 파일 검사·한 번에 저장·일괄 다시 계산 (P-16 §3.1). 한 건씩의 편집은 Table API로 한다 */
@Service
class HolidayService {

  static final int MAX_ITEMS = 1000;
  static final int MAX_CONTENT = 1024 * 1024;

  private static final int MAX_NAME = 100;

  /** 검사할 휴일. 날짜는 항목마다 오류를 알리려고 문자열로 받는다 */
  record Item(
      String name,
      @JsonProperty("start_date") String startDate,
      @JsonProperty("end_date") String endDate,
      @JsonProperty("repeat_yearly") Boolean repeatYearly) {

    boolean yearly() {
      return Boolean.TRUE.equals(repeatYearly);
    }
  }

  /**
   * @param format {@code csv}·{@code ics}. 파일이 아니라 {@code items}를 검사하면 null
   */
  record CheckRequest(String format, String content, List<Item> items) {}

  /**
   * @param status {@code new}·{@code duplicate}·{@code error}
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Checked(
      String name,
      @JsonProperty("start_date") String startDate,
      @JsonProperty("end_date") String endDate,
      @JsonProperty("repeat_yearly") boolean repeatYearly,
      String status,
      String message) {}

  /** 파일에서 읽지 못한 항목 */
  record Unread(int line, String name, String message) {}

  record CheckResult(List<Checked> items, List<Unread> errors) {}

  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final SlaCalendars calendars;
  private final JobQueue queue;
  private final TranslationService translations;

  HolidayService(
      TenantJdbc tenantJdbc,
      RecordService records,
      SlaCalendars calendars,
      JobQueue queue,
      TranslationService translations) {
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.calendars = calendars;
    this.queue = queue;
    this.translations = translations;
  }

  /** 아무것도 저장하지 않는다 */
  CheckResult check(RecordContext ctx, UUID calendar, CheckRequest in) {
    require(ctx, calendar);
    List<Unread> unread = new ArrayList<>();
    List<Item> items;
    if (in != null && in.format() != null) {
      items = new ArrayList<>();
      for (HolidayFile.Entry e : read(in)) {
        if (e.error() != null) {
          unread.add(new Unread(e.line(), e.name(), translations.message(ctx, e.error())));
        } else {
          items.add(new Item(e.name(), e.start().toString(), e.end().toString(), e.yearly()));
        }
      }
      if (items.isEmpty() && unread.isEmpty()) {
        throw error("content", Msg.of("server.sla.import.empty"));
      }
      limit(items.size() + unread.size());
    } else {
      items = in == null || in.items() == null ? List.of() : in.items();
      limit(items.size());
    }

    List<Holiday> known =
        new ArrayList<>(
            calendars
                .all(
                    RecordContext.system(ctx.tenant()),
                    SlaCalendars.HOLIDAY,
                    "calendar=" + calendar)
                .stream()
                .map(SlaCalendars::holiday)
                .toList());
    List<Checked> out = new ArrayList<>();
    for (Item i : items) {
      Msg error = problem(i);
      String status = "error";
      if (error == null) {
        Holiday h = holiday(i);
        boolean duplicate = known.stream().anyMatch(k -> overlaps(k, h));
        status = duplicate ? "duplicate" : "new";
        known.add(h);
      }
      out.add(
          new Checked(
              i.name(),
              i.startDate(),
              i.endDate(),
              i.yearly(),
              status,
              error == null ? null : translations.message(ctx, error)));
    }
    return new CheckResult(out, unread);
  }

  /** 모두 저장하거나 하나도 저장하지 않는다. 중복은 막지 않는다 (사용자가 골랐다) */
  int save(RecordContext ctx, UUID calendar, List<Item> items) {
    require(ctx, calendar);
    if (items == null || items.isEmpty()) {
      throw error("items", Msg.of("server.sla.import.empty"));
    }
    limit(items.size());
    List<FieldError> errors = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      Msg error = problem(items.get(i));
      if (error != null) {
        errors.add(new FieldError("items[" + i + "]", error));
      }
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          for (Item i : items) {
            Holiday h = holiday(i);
            Map<String, Object> v = new HashMap<>();
            v.put("calendar", calendar.toString());
            v.put("name", i.name().trim());
            v.put("start_date", h.from().toString());
            v.put("end_date", h.to().toString());
            v.put("repeat_yearly", h.yearly());
            records.insert(ctx, SlaCalendars.HOLIDAY, v);
          }
          return items.size();
        });
  }

  /** 이 달력을 쓰는 진행 중인 측정 수 */
  int affected(RecordContext ctx, UUID calendar) {
    require(ctx, calendar);
    return open(ctx, calendar).size();
  }

  /** 나누어 작업 큐에 등록한다. 등록한 측정 수를 돌려준다 */
  int recalculate(RecordContext ctx, UUID calendar) {
    require(ctx, calendar);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          List<UUID> ids = open(ctx, calendar);
          for (int i = 0; i < ids.size(); i += SlaRecalculateJob.CHUNK) {
            queue.enqueue(
                ctx,
                SlaRecalculateJob.request(
                    ids.subList(i, Math.min(ids.size(), i + SlaRecalculateJob.CHUNK))));
          }
          return ids.size();
        });
  }

  /** 지금의 정의가 이 달력에 연결된 시간표를 쓰는 진행 중인 측정 */
  private List<UUID> open(RecordContext ctx, UUID calendar) {
    RecordContext system = RecordContext.system(ctx.tenant());
    List<String> work =
        calendars.all(system, SlaCalendars.LINK, "holiday_calendar=" + calendar).stream()
            .map(r -> r.get("work_calendar").toString())
            .toList();
    if (work.isEmpty()) {
      return List.of();
    }
    List<String> slas =
        calendars.all(system, SlaDefinition.TABLE, "calendarIN" + String.join(",", work)).stream()
            .map(r -> r.sysId().toString())
            .toList();
    if (slas.isEmpty()) {
      return List.of();
    }
    return calendars
        .all(
            system, SlaEngine.RECORD, "slaIN" + String.join(",", slas) + "^" + SlaEngine.OPEN_QUERY)
        .stream()
        .map(RecordData::sysId)
        .toList();
  }

  private static List<HolidayFile.Entry> read(CheckRequest in) {
    String content = in.content() == null ? "" : in.content();
    if (content.length() > MAX_CONTENT) {
      throw error("content", Msg.of("server.sla.import.tooLarge"));
    }
    try {
      return switch (in.format()) {
        case "csv" -> HolidayFile.csv(content);
        case "ics" -> HolidayFile.ics(content);
        default -> throw error("format", Msg.of("server.sla.import.format"));
      };
    } catch (HolidayFile.UnreadableException e) {
      throw error("content", Msg.of("server.sla.import.unreadable"));
    }
  }

  private static Msg problem(Item i) {
    if (i == null
        || i.name() == null
        || i.name().isBlank()
        || i.name().trim().length() > MAX_NAME) {
      return Msg.of("server.sla.import.name", MAX_NAME);
    }
    LocalDate from = HolidayFile.date(i.startDate());
    if (from == null) {
      return Msg.of("server.sla.import.date", i.startDate() == null ? "" : i.startDate());
    }
    boolean single = i.endDate() == null || i.endDate().isBlank();
    LocalDate to = single ? from : HolidayFile.date(i.endDate());
    if (to == null) {
      return Msg.of("server.sla.import.date", i.endDate());
    }
    return SlaWriteHook.validRange(from, to)
        ? null
        : Msg.of("server.sla.holidayRange", SlaWriteHook.MAX_HOLIDAY_DAYS);
  }

  private static Holiday holiday(Item i) {
    LocalDate from = HolidayFile.date(i.startDate());
    LocalDate to = HolidayFile.date(i.endDate());
    return new Holiday(from, to == null ? from : to, i.yearly());
  }

  private static boolean overlaps(Holiday a, Holiday b) {
    return a.from().datesUntil(a.to().plusDays(1)).anyMatch(b::contains)
        || b.from().datesUntil(b.to().plusDays(1)).anyMatch(a::contains);
  }

  private void require(RecordContext ctx, UUID calendar) {
    if (!ctx.hasRole(SlaService.ADMIN)) {
      throw RecordErrors.forbidden();
    }
    records
        .get(ctx, SlaCalendars.HOLIDAY_CALENDAR, calendar, DisplayMode.FALSE)
        .orElseThrow(RecordErrors::recordNotFound);
  }

  private static void limit(int size) {
    if (size > MAX_ITEMS) {
      throw error("items", Msg.of("server.sla.import.tooMany", MAX_ITEMS));
    }
  }

  private static RuntimeException error(String field, Msg message) {
    return RecordErrors.validation(List.of(new FieldError(field, message)));
  }
}
