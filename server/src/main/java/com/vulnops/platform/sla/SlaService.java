package com.vulnops.platform.sla;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** SLA 조회·기한 미리 보기·다시 계산 (P-16 §10) */
@Service
class SlaService {

  static final String ADMIN = "admin";

  private static final int MAX_RECORDS = 100;

  /** 목록 한 페이지 */
  private static final int MAX_IDS = 200;

  private static final int MAX_OPEN = 5000;

  /**
   * @param targetAt 기한. 목표 시간 방식이 정지 중이면 정해지지 않아 null
   * @param remainingSeconds 남은 업무 시간. 지났으면 음수
   * @param percent 경과 비율 (끝난 측정은 끝난 때의 값)
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Measurement(
      UUID id,
      UUID sla,
      String name,
      String kind,
      String state,
      boolean breached,
      @JsonProperty("started_at") OffsetDateTime startedAt,
      @JsonProperty("target_at") OffsetDateTime targetAt,
      @JsonProperty("paused_at") OffsetDateTime pausedAt,
      @JsonProperty("ended_at") OffsetDateTime endedAt,
      @JsonProperty("elapsed_seconds") long elapsedSeconds,
      @JsonProperty("remaining_seconds") long remainingSeconds,
      int percent) {}

  record PreviewRequest(
      OffsetDateTime start,
      @JsonProperty("duration_minutes") Integer durationMinutes,
      UUID calendar,
      String thresholds) {}

  record PreviewPoint(int percent, OffsetDateTime at) {}

  record Preview(@JsonProperty("target_at") OffsetDateTime targetAt, List<PreviewPoint> points) {}

  /** 정지 중인 측정은 시간이 흐르지 않으므로 진행 중인 것 뒤로 */
  private static final Comparator<Measurement> URGENCY =
      Comparator.comparing((Measurement m) -> SlaEngine.PAUSED.equals(m.state()))
          .thenComparingLong(Measurement::remainingSeconds);

  private final RecordService records;
  private final SlaEngine engine;
  private final SlaCalendars calendars;

  SlaService(RecordService records, SlaEngine engine, SlaCalendars calendars) {
    this.records = records;
    this.engine = engine;
    this.calendars = calendars;
  }

  /** 대상 레코드를 읽을 수 있는 사람만. 최근에 시작한 것부터 */
  List<Measurement> forRecord(RecordContext ctx, String tableName, UUID document) {
    TableMeta table = records.table(ctx, tableName);
    records
        .get(ctx, table.name(), document, DisplayMode.FALSE)
        .orElseThrow(RecordErrors::recordNotFound);
    Instant now = Instant.now();
    return records
        .query(
            RecordContext.system(ctx.tenant()),
            SlaEngine.RECORD,
            EncodedQuery.parse("document=" + document + "^ORDERBYDESCsys_created_on"),
            MAX_RECORDS,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .map(r -> measurement(r, now))
        .toList();
  }

  /** 목록의 SLA 컬럼: 레코드마다 진행 중인 측정 가운데 가장 급한 것. 읽을 수 있는 레코드만, 조회는 두 번 */
  Map<UUID, Measurement> mostUrgent(RecordContext ctx, String tableName, Collection<UUID> ids) {
    Map<UUID, Measurement> out = new LinkedHashMap<>();
    TableMeta table = records.table(ctx, tableName);
    List<UUID> readable =
        ids.isEmpty()
            ? List.of()
            : records
                .query(
                    ctx,
                    table.name(),
                    EncodedQuery.parse(
                        "sys_idIN" + join(ids.stream().distinct().limit(MAX_IDS).toList())),
                    MAX_IDS,
                    0,
                    DisplayMode.FALSE)
                .rows()
                .stream()
                .map(RecordData::sysId)
                .toList();
    if (readable.isEmpty()) {
      return out;
    }
    Instant now = Instant.now();
    for (RecordData r :
        records
            .query(
                RecordContext.system(ctx.tenant()),
                SlaEngine.RECORD,
                EncodedQuery.parse(
                    "documentIN"
                        + join(readable)
                        + "^"
                        + SlaEngine.OPEN_QUERY
                        + "^ORDERBYtarget_at"),
                MAX_OPEN,
                0,
                DisplayMode.FALSE)
            .rows()) {
      out.merge(
          (UUID) r.get("document"),
          measurement(r, now),
          (a, b) -> URGENCY.compare(a, b) <= 0 ? a : b);
    }
    return out;
  }

  private static String join(Collection<UUID> ids) {
    return String.join(",", ids.stream().map(UUID::toString).toList());
  }

  Measurement recalculate(RecordContext ctx, UUID id) {
    requireAdmin(ctx);
    Instant now = Instant.now();
    return measurement(engine.recalculate(ctx, id, now), now);
  }

  /** 시작 시각을 넣으면 기한과 기준점 시각 */
  Preview preview(RecordContext ctx, PreviewRequest in) {
    requireAdmin(ctx);
    if (in == null || in.start() == null) {
      throw error("start", Msg.of("server.sla.startRequired"));
    }
    if (in.durationMinutes() == null
        || in.durationMinutes() < 1
        || in.durationMinutes() > SlaWriteHook.MAX_MINUTES) {
      throw error("duration_minutes", Msg.of("server.sla.duration", SlaWriteHook.MAX_MINUTES));
    }
    List<Integer> thresholds = SlaTerms.parseThresholds(in.thresholds());
    if (thresholds == null) {
      throw error("thresholds", Msg.of("server.sla.thresholds"));
    }
    if (in.calendar() != null) {
      records
          .get(ctx, SlaCalendars.CALENDAR, in.calendar(), DisplayMode.FALSE)
          .orElseThrow(RecordErrors::recordNotFound);
    }
    SlaTerms terms =
        new SlaTerms(
            "",
            "",
            false,
            in.durationMinutes() * 60L,
            thresholds,
            calendars.load(ctx.tenant(), in.calendar()));
    SlaClock clock = new SlaClock(terms, in.start().toInstant(), null, 0, null);
    try {
      return new Preview(
          SlaEngine.utc(clock.due()),
          thresholds.stream().map(p -> new PreviewPoint(p, SlaEngine.utc(clock.at(p)))).toList());
    } catch (WorkCalendar.UnreachableException e) {
      throw error("duration_minutes", Msg.of("server.sla.unreachable"));
    }
  }

  private static Measurement measurement(RecordData r, Instant now) {
    SlaClock clock = SlaEngine.clock(r);
    Instant ended = SlaEngine.instant(r, "ended_at");
    Instant at = ended == null ? now : ended;
    boolean floating = SlaEngine.PAUSED.equals(r.get("state")) && !clock.terms().byField();
    return new Measurement(
        r.sysId(),
        (UUID) r.get("sla"),
        clock.terms().name(),
        clock.terms().kind(),
        (String) r.get("state"),
        Boolean.TRUE.equals(r.get("breached")),
        (OffsetDateTime) r.get("started_at"),
        floating ? null : (OffsetDateTime) r.get("target_at"),
        ended == null ? (OffsetDateTime) r.get("paused_at") : null,
        (OffsetDateTime) r.get("ended_at"),
        clock.elapsed(at),
        clock.remaining(at),
        clock.percent(at));
  }

  private static void requireAdmin(RecordContext ctx) {
    if (!ctx.hasRole(ADMIN)) {
      throw RecordErrors.forbidden();
    }
  }

  private static RuntimeException error(String field, Msg message) {
    return RecordErrors.validation(List.of(new FieldError(field, message)));
  }
}
