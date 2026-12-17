package com.vulnops.platform.importset;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 가져오기 정의·변환 맵·필드 매핑의 저장 검사와 삭제 (P-14 §3·§7.3).
 *
 * <p>대상 테이블과 필드의 제한은 보안 규칙이다. 매핑은 맵의 대상 테이블로 검사하므로, 맵을 저장할 때 딸린 매핑도 다시 검사한다. 이관에서는 매핑이 맵보다 먼저 올 수
 * 있고 그때는 맵을 저장하는 시점에 검사한다.
 */
@Component
class ImportWriteHook implements SchemaWriteHook {

  static final String SOURCE = "sys_import_source";
  static final String MAP = "sys_transform_map";
  static final String ENTRY = "sys_transform_entry";

  private static final Set<String> TABLES = Set.of(SOURCE, MAP, ENTRY);
  private static final Pattern API_NAME =
      Pattern.compile("^[a-z][a-z0-9_]{0,49}\\.[a-z][a-z0-9_]{0,49}$");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final DictionaryService dictionary;
  private final ObjectProvider<RecordService> records;
  private final ImportProperties limits;

  ImportWriteHook(
      DictionaryService dictionary,
      ObjectProvider<RecordService> records,
      ImportProperties limits) {
    this.dictionary = dictionary;
    this.records = records;
    this.limits = limits;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      delete(e);
      return;
    }
    List<FieldError> errors = new ArrayList<>();
    switch (e.table().name()) {
      case SOURCE -> source(e, errors);
      case MAP -> map(e, errors);
      default -> entry(e, errors);
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  // ---------------------------------------------------------------- 삭제

  private void delete(Event e) {
    UUID id = e.previous().sysId();
    switch (e.table().name()) {
      case SOURCE -> {
        if (!rows(e, ImportService.SET, "source=" + id, 1).isEmpty()) {
          throw new ApiException(
              HttpStatus.CONFLICT, "IMPORT_SOURCE_IN_USE", Msg.of("server.import.sourceInUse"));
        }
        cascade(e, MAP, "source=" + id);
      }
      case MAP -> cascade(e, ENTRY, "map=" + id);
      default -> {}
    }
  }

  /** 딸린 메타데이터의 삭제도 Update Set에 남긴다 */
  private void cascade(Event e, String table, String query) {
    for (RecordData r : rows(e, table, query, RecordService.MAX_LIMIT)) {
      records.getObject().delete(e.ctx().elevated(), table, r.sysId(), null);
    }
  }

  // ---------------------------------------------------------------- 가져오기 정의

  private void source(Event e, List<FieldError> errors) {
    RecordData r = e.current();
    String apiName = (String) r.get("api_name");
    if (e.previous() == null) {
      apiName(e, apiName, errors);
    } else if (!Objects.equals(e.previous().get("api_name"), apiName)) {
      errors.add(new FieldError("api_name", Msg.of("server.import.apiNameChanged")));
    }
    ImportFormat.Type type = ImportFormat.type(r);
    int rowDepth = rowPath(type, ImportFormat.text(r.get("row_path")), errors);

    Optional<List<ImportFormat.Column>> parsed =
        ImportFormat.parseColumns((String) r.get("columns"));
    if (parsed.isEmpty()) {
      errors.add(new FieldError("columns", Msg.of("server.import.columns", ImportFormat.MAX_NAME)));
      return;
    }
    List<ImportFormat.Column> columns = parsed.get();
    if (columns.size() > limits.maxColumns()) {
      errors.add(
          new FieldError("columns", Msg.of("server.import.columnsTooMany", limits.maxColumns())));
    } else if (columns.isEmpty() && type != ImportFormat.Type.CSV) {
      errors.add(new FieldError("columns", Msg.of("server.import.columnsRequired")));
    }
    for (ImportFormat.Column c : columns) {
      boolean ok =
          switch (type) {
            case CSV -> true;
            case JSON -> JsonRowParser.validPath(c.path());
            case XML ->
                RowPath.parse(c.path())
                    .filter(p -> rowDepth == 0 || p.ups() < rowDepth)
                    .isPresent();
          };
      if (!ok) {
        errors.add(new FieldError("columns", Msg.of("server.import.path", c.path())));
      }
    }
    String split = ImportFormat.text(r.get("split_column"));
    if (split != null
        && !columns.isEmpty()
        && columns.stream().noneMatch(c -> c.name().equals(split))) {
      errors.add(new FieldError("split_column", Msg.of("server.import.splitColumn", split)));
    }
  }

  /** XML 행 요소의 깊이. XML이 아니거나 경로가 틀렸으면 0 */
  private static int rowPath(ImportFormat.Type type, String path, List<FieldError> errors) {
    if (type == ImportFormat.Type.XML) {
      if (path == null) {
        errors.add(new FieldError("row_path", Msg.of("server.import.rowPathRequired")));
        return 0;
      }
      Optional<List<RowPath.Step>> steps = RowPath.parseRow(path);
      if (steps.isEmpty()) {
        errors.add(new FieldError("row_path", Msg.of("server.import.path", path)));
      }
      return steps.map(List::size).orElse(0);
    }
    if (type == ImportFormat.Type.JSON && path != null && !JsonRowParser.validPath(path)) {
      errors.add(new FieldError("row_path", Msg.of("server.import.path", path)));
    }
    return 0;
  }

  private static void apiName(Event e, String apiName, List<FieldError> errors) {
    String scope =
        e.jdbc()
            .sql("SELECT scope FROM sys_scope WHERE sys_id = ?")
            .param(e.current().get("sys_scope"))
            .query(String.class)
            .optional()
            .orElse("global");
    if (apiName == null
        || !API_NAME.matcher(apiName).matches()
        || !apiName.startsWith(scope + ".")) {
      errors.add(new FieldError("api_name", Msg.of("server.import.apiName", scope + ".")));
    }
  }

  // ---------------------------------------------------------------- 변환 맵

  private void map(Event e, List<FieldError> errors) {
    RecordData r = e.current();
    String name = (String) r.get("target_table");
    TableMeta table = target(e, name).orElse(null);
    if (table == null) {
      errors.add(new FieldError("target_table", Msg.of("server.import.targetTable", name)));
      return;
    }
    filter(table, (String) r.get("match_filter"), errors);
    if (e.previous() == null || !Objects.equals(e.previous().get("target_table"), name)) {
      for (RecordData entry : rows(e, ENTRY, "map=" + r.sysId(), RecordService.MAX_LIMIT)) {
        targetField(table, (String) entry.get("target_field"), "target_table", errors);
      }
    }
  }

  private Optional<TableMeta> target(Event e, String name) {
    return target(dictionary, e.ctx().tenant(), name);
  }

  /** 업무 테이블만. 사용자·Role·ACL·스크립트를 파일로 바꾸는 길을 만들지 않는다 (§7.3) */
  static Optional<TableMeta> target(DictionaryService dictionary, TenantKey tenant, String name) {
    if (name == null) {
      return Optional.empty();
    }
    return dictionary
        .table(tenant, name)
        .filter(t -> !t.isMetadata() && t.hierarchy().stream().noneMatch(h -> h.startsWith("sys")));
  }

  /** 매핑할 수 있는 필드: 편집할 수 있는 일반 필드 (§7.3) */
  static Optional<FieldMeta> editableField(TableMeta table, String name) {
    return table
        .activeField(name == null ? "" : name)
        .filter(
            f -> !f.isSystem() && !f.readOnly() && f.type().hasColumn() && !f.type().isSecret());
  }

  private static void filter(TableMeta table, String condition, List<FieldError> errors) {
    if (condition == null || condition.isBlank()) {
      return;
    }
    boolean ok;
    try {
      ok =
          EncodedQuery.parse(condition).fieldPaths().stream()
              .map(p -> p.contains(".") ? p.substring(0, p.indexOf('.')) : p)
              .allMatch(p -> table.activeField(p).isPresent());
    } catch (ApiException ex) {
      ok = false;
    }
    if (!ok) {
      errors.add(new FieldError("match_filter", Msg.of("server.import.matchFilter", condition)));
    }
  }

  // ---------------------------------------------------------------- 필드 매핑

  private void entry(Event e, List<FieldError> errors) {
    RecordData r = e.current();
    String valueField =
        switch (String.valueOf(r.get("value_from"))) {
          case "constant" -> "constant_value";
          case "script" -> "script";
          default -> "source_column";
        };
    if (ImportFormat.text(r.get(valueField)) == null) {
      errors.add(new FieldError(valueField, Msg.of("server.import.valueRequired")));
    }
    if (!validValueMap((String) r.get("value_map"))) {
      errors.add(new FieldError("value_map", Msg.of("server.import.valueMap")));
    }
    dates(r, errors);

    RecordData map = rows(e, MAP, "sys_id=" + r.get("map"), 1).stream().findFirst().orElse(null);
    if (map == null) {
      if (e.ctx().captureMode() != CaptureMode.NONE) {
        errors.add(new FieldError("map", Msg.of("server.import.mapMissing")));
      }
      return;
    }
    String name = (String) map.get("target_table");
    TableMeta table = target(e, name).orElse(null);
    if (table == null) {
      errors.add(new FieldError("map", Msg.of("server.import.targetTable", name)));
      return;
    }
    FieldMeta field = targetField(table, (String) r.get("target_field"), "target_field", errors);
    String lookup = ImportFormat.text(r.get("reference_field"));
    if (field != null && lookup != null && !validLookup(e, field, lookup)) {
      errors.add(new FieldError("reference_field", Msg.of("server.import.referenceField", lookup)));
    }
  }

  /** 편집할 수 있는 일반 필드만. 아니면 오류를 남기고 null */
  private static FieldMeta targetField(
      TableMeta table, String name, String errorField, List<FieldError> errors) {
    FieldMeta field = editableField(table, name).orElse(null);
    if (field == null) {
      errors.add(
          new FieldError(errorField, Msg.of("server.import.targetField", name, table.name())));
    }
    return field;
  }

  private boolean validLookup(Event e, FieldMeta field, String lookup) {
    return field.isReference()
        && dictionary
            .table(e.ctx().tenant(), field.reference())
            .flatMap(t -> t.activeField(lookup))
            .filter(f -> f.type().hasColumn() && !f.type().isSecret())
            .isPresent();
  }

  private static void dates(RecordData r, List<FieldError> errors) {
    String format = ImportFormat.text(r.get("date_format"));
    if (format != null) {
      try {
        DateTimeFormatter.ofPattern(format);
      } catch (IllegalArgumentException ex) {
        errors.add(new FieldError("date_format", Msg.of("server.import.dateFormat", format)));
      }
    }
    String zone = ImportFormat.text(r.get("time_zone"));
    if (zone != null) {
      try {
        ZoneId.of(zone);
      } catch (DateTimeException ex) {
        errors.add(new FieldError("time_zone", Msg.of("server.import.timeZone", zone)));
      }
    }
  }

  private static boolean validValueMap(String json) {
    if (json == null || json.isBlank()) {
      return true;
    }
    try {
      JsonNode n = JSON.readTree(json);
      return n.isNull() || (n.isObject() && n.values().stream().allMatch(JsonNode::isString));
    } catch (JacksonException e) {
      return false;
    }
  }

  private List<RecordData> rows(Event e, String table, String query, int limit) {
    return records
        .getObject()
        .query(
            RecordContext.system(e.ctx().tenant()),
            table,
            EncodedQuery.parse(query),
            limit,
            0,
            DisplayMode.FALSE)
        .rows();
  }
}
