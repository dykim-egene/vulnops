package com.vulnops.platform.importset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.importset.TransformPlan.Empty;
import com.vulnops.platform.importset.TransformPlan.EntryPlan;
import com.vulnops.platform.importset.TransformPlan.From;
import com.vulnops.platform.importset.TransformPlan.MapPlan;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.Operator;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.tenant.TenantKey;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 가져오기 정의 → {@link TransformPlan}. 저장할 때 검사했어도 그 뒤에 대상 테이블이나 필드가 바뀔 수 있으므로 실행할 때 다시 검사한다 (§7.3).
 */
@Component
class TransformMaps {

  private static final String PROP_TIME_ZONE = "vulnops.sys.default_time_zone";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RecordService records;
  private final DictionaryService dictionary;
  private final SystemPropertyService properties;

  TransformMaps(
      RecordService records, DictionaryService dictionary, SystemPropertyService properties) {
    this.records = records;
    this.dictionary = dictionary;
    this.properties = properties;
  }

  /**
   * @throws ApiException 409 {@code IMPORT_DEFINITION_INVALID}: 실행할 맵이 없거나 정의가 지금 규칙에 맞지 않는다
   */
  TransformPlan load(TenantKey tenant, RecordData source) {
    ZoneId tenantZone = tenantZone(tenant);
    List<MapPlan> maps = new ArrayList<>();
    for (RecordData m : rows(tenant, ImportWriteHook.MAP, "active=true^source=" + source.sysId())) {
      String name = (String) m.get("name");
      TableMeta table =
          ImportWriteHook.target(dictionary, tenant, (String) m.get("target_table"))
              .orElseThrow(
                  () -> invalid(Msg.of("server.import.targetTable", m.get("target_table"))));
      List<EntryPlan> entries = new ArrayList<>();
      for (RecordData e : rows(tenant, ImportWriteHook.ENTRY, "active=true^map=" + m.sysId())) {
        entries.add(entry(tenant, table, e, tenantZone));
      }
      maps.add(
          new MapPlan(
              m.sysId(),
              name,
              table,
              ImportFormat.text(m.get("match_filter")),
              !"skip".equals(m.get("on_match")),
              !"skip".equals(m.get("on_no_match")),
              !"skip".equals(m.get("on_empty_key")),
              ImportFormat.text(m.get("before_script")),
              List.copyOf(entries)));
    }
    if (maps.isEmpty()) {
      throw invalid(Msg.of("server.import.noMaps"));
    }
    return new TransformPlan(source.sysId(), scopeName(tenant, source), List.copyOf(maps));
  }

  private EntryPlan entry(TenantKey tenant, TableMeta table, RecordData e, ZoneId tenantZone) {
    String target = (String) e.get("target_field");
    FieldMeta field =
        ImportWriteHook.editableField(table, target)
            .orElseThrow(() -> invalid(Msg.of("server.import.targetField", target, table.name())));
    TableMeta referenceTable = null;
    FieldMeta lookup = null;
    if (field.isReference()) {
      referenceTable =
          dictionary
              .table(tenant, field.reference())
              .orElseThrow(
                  () -> invalid(Msg.of("server.import.targetField", target, table.name())));
      String name = ImportFormat.text(e.get("reference_field"));
      lookup =
          name == null
              ? referenceTable.displayField().orElse(null)
              : referenceTable
                  .activeField(name)
                  .filter(f -> f.type().hasColumn() && !f.type().isSecret())
                  .orElseThrow(() -> invalid(Msg.of("server.import.referenceField", name)));
    }
    String format = ImportFormat.text(e.get("date_format"));
    String zone = ImportFormat.text(e.get("time_zone"));
    String applyOn = String.valueOf(e.get("apply_on"));
    try {
      return new EntryPlan(
          e.sysId(),
          field,
          switch (String.valueOf(e.get("value_from"))) {
            case "constant" -> From.CONSTANT;
            case "script" -> From.SCRIPT;
            default -> From.COLUMN;
          },
          ImportFormat.text(e.get("source_column")),
          (String) e.get("constant_value"),
          (String) e.get("script"),
          Boolean.TRUE.equals(e.get("match_key")),
          !"update".equals(applyOn),
          !"insert".equals(applyOn),
          switch (String.valueOf(e.get("on_empty"))) {
            case "clear" -> Empty.CLEAR;
            case "error" -> Empty.ERROR;
            default -> Empty.IGNORE;
          },
          valueMap((String) e.get("value_map")),
          referenceTable,
          lookup,
          !"ignore".equals(e.get("on_invalid")),
          format == null ? null : DateTimeFormatter.ofPattern(format),
          zone == null ? tenantZone : ZoneId.of(zone),
          Boolean.TRUE.equals(e.get("truncate")),
          field.isChoice() ? choices(tenant, field) : List.of());
    } catch (IllegalArgumentException | DateTimeException ex) {
      throw invalid(Msg.of("server.import.dateFormat", format));
    }
  }

  private static Map<String, String> valueMap(String json) {
    Map<String, String> out = new LinkedHashMap<>();
    if (json != null && !json.isBlank()) {
      JsonNode n = JSON.readTree(json);
      n.properties().forEach(p -> out.put(p.getKey(), p.getValue().asString()));
    }
    return out;
  }

  /** 활성 선택 값. 목록이 없으면 값을 제한하지 않는다 (P-03 결정 로그) */
  private List<String> choices(TenantKey tenant, FieldMeta field) {
    EncodedQuery q =
        EncodedQuery.parse("inactive=false^ORDERBYsequence")
            .and(eq(Map.of("name", field.choiceSource(), "element", field.element())));
    return records
        .query(
            RecordContext.system(tenant),
            "sys_choice",
            q,
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .map(r -> (String) r.get("value"))
        .distinct()
        .toList();
  }

  private ZoneId tenantZone(TenantKey tenant) {
    try {
      return properties
          .get(tenant, PROP_TIME_ZONE)
          .map(SystemPropertyService.Property::value)
          .map(ZoneId::of)
          .orElse(ZoneOffset.UTC);
    } catch (DateTimeException e) {
      return ZoneOffset.UTC;
    }
  }

  private String scopeName(TenantKey tenant, RecordData source) {
    return records
        .get(
            RecordContext.system(tenant),
            "sys_scope",
            (UUID) source.get("sys_scope"),
            DisplayMode.FALSE)
        .map(s -> (String) s.get("scope"))
        .orElse("global");
  }

  private List<RecordData> rows(TenantKey tenant, String table, String query) {
    return records
        .query(
            RecordContext.system(tenant),
            table,
            EncodedQuery.parse(query + "^ORDERBYorder^ORDERBYsys_created_on"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  /** 값을 문자열로 조립하지 않는 같음 조건. 파일의 값이 조건을 바꿀 수 없다 */
  static EncodedQuery eq(Map<String, String> values) {
    List<EncodedQuery.Clause> clauses = new ArrayList<>();
    values.forEach((field, value) ->
        clauses.add(
            new EncodedQuery.Clause(
                List.of(new EncodedQuery.Condition(field, Operator.EQ, value)))));
    return new EncodedQuery(List.of(new EncodedQuery.Group(clauses)), List.of());
  }

  static ApiException invalid(Msg reason) {
    return new ApiException(HttpStatus.CONFLICT, "IMPORT_DEFINITION_INVALID", reason);
  }
}
