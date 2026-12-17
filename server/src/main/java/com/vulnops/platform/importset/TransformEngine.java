package com.vulnops.platform.importset;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.importset.TransformPlan.EntryPlan;
import com.vulnops.platform.importset.TransformPlan.MapPlan;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordValidator;
import com.vulnops.platform.record.ValueConverter;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.ScriptException;
import com.vulnops.platform.script.ScriptRunner;
import com.vulnops.platform.script.api.TransformHandle;
import com.vulnops.tenant.TenantJdbc;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 행 하나의 변환 (P-14 §5.1·§5.2). 맵을 순서대로 실행하고, 하나라도 실패하면 savepoint로 그 행의 변경을 모두 되돌린다. 모든 조회와 저장은 실행
 * 사용자의 권한으로 레코드 엔진을 거친다.
 */
@Component
class TransformEngine {

  static final String DONE = "done";
  static final String ERROR = "error";
  static final String SKIPPED = "skipped";

  private static final Logger log = LoggerFactory.getLogger(TransformEngine.class);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** 바뀌는 필드의 이전 값·새 값 (미리 실행) */
  record Change(@JsonProperty("old") String oldValue, @JsonProperty("new") String newValue) {}

  /**
   * 맵 하나의 결과.
   *
   * @param action {@code insert}, {@code update}, {@code unchanged}, {@code skipped}
   * @param changes 미리 실행에서만
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record MapResult(
      UUID map,
      String name,
      String table,
      String action,
      @JsonProperty("sys_id") UUID sysId,
      String reason,
      Map<String, Change> changes) {}

  /**
   * @param state {@code done}, {@code error}, {@code skipped}
   * @param maps 오류이거나 행을 건너뛰었으면 비어 있다 (변경을 되돌렸다)
   */
  record RowResult(String state, List<MapResult> maps, String error) {}

  /** 행 오류: 그 행의 변경을 되돌린다 */
  private static final class RowFailure extends RuntimeException {
    final Msg reason;

    RowFailure(Msg reason) {
      super(reason.english(), null, false, false);
      this.reason = reason;
    }
  }

  /** 스크립트가 행 전체를 건너뛰었다: 앞 맵의 변경도 되돌린다 */
  private static final class RowSkipped extends RuntimeException {
    RowSkipped(String reason) {
      super(reason, null, false, false);
    }
  }

  private final RecordService records;
  private final ScriptRunner scripts;
  private final TenantJdbc tenantJdbc;
  private final TranslationService translations;

  TransformEngine(
      RecordService records,
      ScriptRunner scripts,
      TenantJdbc tenantJdbc,
      TranslationService translations) {
    this.records = records;
    this.scripts = scripts;
    this.tenantJdbc = tenantJdbc;
    this.translations = translations;
  }

  /**
   * 행 하나. 호출한 쪽의 트랜잭션 안에서 savepoint를 만든다.
   *
   * @param changes 바뀌는 필드를 모을지 (미리 실행)
   */
  RowResult process(RecordContext ctx, TransformPlan plan, String rowJson, boolean changes) {
    try {
      List<MapResult> maps =
          tenantJdbc.inSavepoint(ctx.tenant(), j -> runMaps(ctx, plan, rowJson, changes));
      return new RowResult(DONE, maps, null);
    } catch (RowSkipped e) {
      return new RowResult(SKIPPED, List.of(), e.getMessage());
    } catch (RowFailure e) {
      return failed(ctx, e.reason);
    } catch (ApiException e) {
      StringBuilder text = new StringBuilder(translations.message(ctx, e.msg()));
      e.errors()
          .forEach(f ->
              text.append(f.field().isEmpty() ? " " : " " + f.field() + ": ")
                  .append(translations.message(ctx, f.message())));
      return new RowResult(ERROR, List.of(), text.toString().strip());
    } catch (ScriptException e) {
      // 상세(스크립트 문구)는 syslog에 남았다. 행에는 위치만
      Msg m =
          e.line() == null
              ? Msg.of("server.import.row.script")
              : Msg.of("server.import.row.scriptLine", e.line());
      return failed(ctx, m);
    } catch (RuntimeException e) {
      // 행의 값이 들어 있을 수 있어 종류만 남긴다 (§7.2)
      log.warn("Import row failed: {}", e.getClass().getSimpleName());
      return failed(ctx, Msg.of("server.import.row.unexpected"));
    }
  }

  private RowResult failed(RecordContext ctx, Msg reason) {
    return new RowResult(ERROR, List.of(), translations.message(ctx, reason));
  }

  private List<MapResult> runMaps(
      RecordContext ctx, TransformPlan plan, String rowJson, boolean changes) {
    Map<String, String> row = JSON.readValue(rowJson, new TypeReference<Map<String, String>>() {});
    List<MapResult> out = new ArrayList<>();
    for (MapPlan map : plan.maps()) {
      out.add(runMap(ctx, plan, map, row, rowJson, changes));
    }
    return out;
  }

  private MapResult runMap(
      RecordContext ctx,
      TransformPlan plan,
      MapPlan map,
      Map<String, String> row,
      String rowJson,
      boolean collect) {
    // 1. 값
    Map<EntryPlan, Object> values = new LinkedHashMap<>();
    List<EntryPlan> emptyKeys = new ArrayList<>();
    for (EntryPlan e : map.entries()) {
      Resolved r = resolve(ctx, plan, e, row, rowJson);
      if (r.set()) {
        values.put(e, r.value());
      }
      if (e.matchKey() && (!r.set() || r.value() == null)) {
        emptyKeys.add(e);
      }
    }
    // 2. 일치
    RecordData existing = null;
    if (map.hasKey()) {
      if (!emptyKeys.isEmpty()) {
        if (map.errorOnEmptyKey()) {
          throw new RowFailure(
              Msg.of("server.import.row.emptyKey", emptyKeys.getFirst().field().element()));
        }
        return skipped(map, null);
      }
      existing = match(ctx, map, values);
    }
    boolean insert = existing == null;
    if (insert ? !map.insertOnNoMatch() : !map.updateOnMatch()) {
      return skipped(map, existing);
    }
    // 3. 저장할 레코드
    RecordData target =
        insert ? new RecordData(map.table().name(), new LinkedHashMap<>()) : existing.copy();
    values.forEach((e, v) -> {
      if (insert ? e.onInsert() : e.onUpdate()) {
        target.put(e.field().element(), v);
      }
    });
    if (map.beforeScript() != null) {
      TransformHandle transform = new TransformHandle();
      scripts.runImportBefore(
          ctx,
          map.sysId(),
          plan.scope(),
          map.beforeScript(),
          rowJson,
          map.table(),
          target,
          existing,
          transform);
      switch (transform.decision()) {
        case SKIP -> {
          return new MapResult(
              map.sysId(),
              map.name(),
              map.table().name(),
              "skipped",
              null,
              transform.reason(),
              null);
        }
        case SKIP_ROW -> throw new RowSkipped(transform.reason());
        case ERROR ->
            throw new RowFailure(
                Msg.of("server.import.row.stopped", String.valueOf(transform.reason())));
        default -> {}
      }
    }
    // 4. 바뀐 값만 저장
    Map<String, Object> changed = new LinkedHashMap<>();
    Map<String, Change> shown = collect ? new LinkedHashMap<>() : null;
    for (Map.Entry<String, Object> v : target.values().entrySet()) {
      FieldMeta f = map.table().activeField(v.getKey()).orElse(null);
      if (f == null || f.isSystem() || !f.type().hasColumn()) {
        continue;
      }
      Object before = insert ? null : existing.get(v.getKey());
      if (insert ? v.getValue() != null : RecordValidator.differs(before, v.getValue())) {
        changed.put(v.getKey(), v.getValue());
        if (shown != null) {
          shown.put(v.getKey(), new Change(text(before), text(v.getValue())));
        }
      }
    }
    if (!insert && changed.isEmpty()) {
      return new MapResult(
          map.sysId(), map.name(), map.table().name(), "unchanged", existing.sysId(), null, shown);
    }
    RecordData saved =
        insert
            ? records.insert(ctx, map.table().name(), changed)
            : records.update(ctx, map.table().name(), existing.sysId(), changed, null, false);
    return new MapResult(
        map.sysId(),
        map.name(),
        map.table().name(),
        insert ? "insert" : "update",
        saved.sysId(),
        null,
        shown);
  }

  private static MapResult skipped(MapPlan map, RecordData existing) {
    return new MapResult(
        map.sysId(),
        map.name(),
        map.table().name(),
        "skipped",
        existing == null ? null : existing.sysId(),
        null,
        null);
  }

  /** 일치 키 + {@code match_filter}. 실행 사용자가 읽을 수 없는 레코드는 찾지 못한다 */
  private RecordData match(RecordContext ctx, MapPlan map, Map<EntryPlan, Object> values) {
    Map<String, String> keys = new LinkedHashMap<>();
    values.forEach((e, v) -> {
      if (e.matchKey()) {
        keys.put(e.field().element(), queryValue(v));
      }
    });
    EncodedQuery query = TransformMaps.eq(keys);
    if (map.matchFilter() != null) {
      query = EncodedQuery.parse(scripts.resolveDynamicValues(ctx, map.matchFilter())).and(query);
    }
    List<RecordData> found =
        records.query(ctx, map.table().name(), query, 2, 0, DisplayMode.FALSE).rows();
    if (found.size() > 1) {
      throw new RowFailure(Msg.of("server.import.row.multipleMatch", map.table().name()));
    }
    return found.isEmpty() ? null : found.getFirst();
  }

  // ---------------------------------------------------------------- 값

  /**
   * @param set false면 이 필드는 건드리지 않는다 (빈 값 유지, 올바르지 않은 값 무시)
   */
  private record Resolved(boolean set, Object value) {
    static final Resolved KEEP = new Resolved(false, null);
  }

  private Resolved resolve(
      RecordContext ctx, TransformPlan plan, EntryPlan e, Map<String, String> row, String rowJson) {
    String raw =
        switch (e.from()) {
          case COLUMN -> row.get(e.column());
          case CONSTANT -> e.constant();
          case SCRIPT -> scripts.runImportValue(ctx, e.sysId(), plan.scope(), e.script(), rowJson);
        };
    String name = e.field().element();
    if (raw == null || raw.isBlank()) {
      return switch (e.onEmpty()) {
        case IGNORE -> Resolved.KEEP;
        case CLEAR -> new Resolved(true, null);
        case ERROR -> throw new RowFailure(Msg.of("server.import.row.empty", name));
      };
    }
    String value = e.valueMap().getOrDefault(raw, raw);
    try {
      return new Resolved(true, convert(ctx, e, value));
    } catch (InvalidValue ex) {
      if (e.errorOnInvalid()) {
        throw new RowFailure(Msg.of("server.import.row.invalid", value, name));
      }
      return Resolved.KEEP;
    }
  }

  private static final class InvalidValue extends RuntimeException {
    InvalidValue() {
      super(null, null, false, false);
    }
  }

  private Object convert(RecordContext ctx, EntryPlan e, String value) {
    FieldMeta f = e.field();
    if (f.isReference()) {
      return reference(ctx, e, value);
    }
    if (!e.choices().isEmpty()) {
      return choice(e, value);
    }
    if (f.type() == FieldType.DATE || f.type() == FieldType.DATE_TIME) {
      return date(e, value);
    }
    Object converted;
    try {
      converted = ValueConverter.convert(f, value);
    } catch (ValueConverter.ConversionException ex) {
      throw new InvalidValue();
    }
    if (converted instanceof String s && f.maxLength() != null && s.length() > f.maxLength()) {
      if (!e.truncate()) {
        throw new RowFailure(Msg.of("server.import.row.tooLong", f.element(), f.maxLength()));
      }
      return s.substring(0, f.maxLength());
    }
    return converted;
  }

  /** 같은 행의 앞 맵이 만든 레코드도 찾는다 (같은 트랜잭션) */
  private UUID reference(RecordContext ctx, EntryPlan e, String value) {
    String field = e.lookup() == null ? "sys_id" : e.lookup().element();
    if ("sys_id".equals(field)) {
      try {
        UUID.fromString(value);
      } catch (IllegalArgumentException ex) {
        throw new InvalidValue();
      }
    }
    List<RecordData> found =
        records
            .query(
                ctx,
                e.referenceTable().name(),
                TransformMaps.eq(Map.of(field, value)),
                2,
                0,
                DisplayMode.FALSE)
            .rows();
    if (found.size() > 1) {
      throw new RowFailure(
          Msg.of("server.import.row.multipleReference", value, e.referenceTable().name()));
    }
    if (found.isEmpty()) {
      throw new InvalidValue();
    }
    return found.getFirst().sysId();
  }

  /** 값이 같거나 대소문자만 다른 선택 값 */
  private static String choice(EntryPlan e, String value) {
    if (e.choices().contains(value)) {
      return value;
    }
    List<String> similar =
        e.choices().stream()
            .filter(c -> c.toLowerCase(Locale.ROOT).equals(value.toLowerCase(Locale.ROOT)))
            .toList();
    if (similar.size() == 1) {
      return similar.getFirst();
    }
    throw new InvalidValue();
  }

  /** 형식이 없으면 ISO-8601. 시간대가 없는 값은 매핑의 시간대(없으면 테넌트 시간대)로 본다. 저장은 UTC */
  private static Object date(EntryPlan e, String value) {
    DateTimeFormatter format = e.dateFormat();
    try {
      TemporalAccessor t =
          format == null
              ? DateTimeFormatter.ISO_DATE_TIME.parseBest(
                  value, OffsetDateTime::from, LocalDateTime::from)
              : format.parseBest(
                  value,
                  ZonedDateTime::from,
                  OffsetDateTime::from,
                  LocalDateTime::from,
                  LocalDate::from);
      OffsetDateTime at =
          switch (t) {
            case ZonedDateTime z -> z.toOffsetDateTime();
            case OffsetDateTime o -> o;
            case LocalDateTime l -> l.atZone(e.zone()).toOffsetDateTime();
            case LocalDate d -> d.atStartOfDay(e.zone()).toOffsetDateTime();
            default -> throw new InvalidValue();
          };
      return e.field().type() == FieldType.DATE
          ? at.atZoneSameInstant(e.zone()).toLocalDate()
          : at.withOffsetSameInstant(ZoneOffset.UTC);
    } catch (DateTimeParseException ex) {
      if (format == null && e.field().type() == FieldType.DATE) {
        try {
          return LocalDate.parse(value);
        } catch (DateTimeParseException ignored) {
          throw new InvalidValue();
        }
      }
      if (format == null) {
        try {
          return LocalDate.parse(value)
              .atStartOfDay(e.zone())
              .toOffsetDateTime()
              .withOffsetSameInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException ignored) {
          throw new InvalidValue();
        }
      }
      throw new InvalidValue();
    }
  }

  /** 조건 값은 저장 값과 같은 형식으로 읽힌다 (날짜·시각은 ISO-8601) */
  private static String queryValue(Object v) {
    return String.valueOf(v);
  }

  private static String text(Object v) {
    return v == null ? null : v.toString();
  }
}
