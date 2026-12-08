package com.vulnops.platform.audit;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.DisplayValueResolver;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.ValueConverter;
import com.vulnops.platform.record.pipeline.AccessEvaluator;
import com.vulnops.platform.record.pipeline.AuditWriter;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.tenant.TenantJdbc;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * 레코드 감사 이력 조회 (P-11 §A.4). 대상 레코드의 read ACL로 판단하고 field read ACL로 행을 거른다. sys_audit은 고정 코어 테이블이라
 * 식별자 없이 바인딩 SQL로 읽는다 (sys_audit read ACL은 admin 전용이라 레코드 엔진 목록 조회로는 일반 사용자 이력을 줄 수 없음).
 */
@Service
public class AuditHistoryService {

  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final AccessEvaluator access;
  private final DictionaryService dictionary;
  private final DisplayValueResolver displayValues;
  private final TranslationService translations;

  public AuditHistoryService(
      TenantJdbc tenantJdbc,
      RecordService records,
      AccessEvaluator access,
      DictionaryService dictionary,
      DisplayValueResolver displayValues,
      TranslationService translations) {
    this.translations = translations;
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.access = access;
    this.dictionary = dictionary;
    this.displayValues = displayValues;
  }

  public List<Entry> history(
      RecordContext ctx, String tableName, UUID sysId, int limit, int offset) {
    TableMeta requested = records.table(ctx, tableName);
    Optional<RecordData> live = records.get(ctx, requested.name(), sysId, DisplayMode.FALSE);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          Set<String> readable = readableFields(ctx, jdbc, requested, sysId, live);
          List<Group> groups = groups(jdbc, subtree(ctx, requested), sysId, limit, offset);
          if (groups.isEmpty()) {
            return List.of();
          }
          Map<GroupKey, List<Row>> rows = rows(jdbc, sysId, groups);
          List<Entry> out = new ArrayList<>();
          for (Group g : groups) {
            TableMeta table = dictionary.table(ctx.tenant(), g.key().table()).orElse(requested);
            List<Row> visible =
                rows.getOrDefault(g.key(), List.of()).stream()
                    .filter(r -> readable == null || readable.contains(r.field()))
                    .toList();
            if (visible.isEmpty()) {
              continue;
            }
            out.add(
                new Entry(
                    g.key().checkpoint(),
                    g.key().operation(),
                    g.user(),
                    g.reason(),
                    g.key().createdOn(),
                    changes(ctx, jdbc, table, visible)));
          }
          return out;
        });
  }

  /** 볼 수 있는 필드. null이면 전부 (삭제된 레코드를 sys_audit read 권한으로 보는 경우). 대상 read 거부·이력 없음 → 404. */
  private Set<String> readableFields(
      RecordContext ctx,
      JdbcClient jdbc,
      TableMeta requested,
      UUID sysId,
      Optional<RecordData> live) {
    if (live.isPresent()) {
      return live.get().values().keySet();
    }
    List<String> tables = subtree(ctx, requested);
    List<Object> params = new ArrayList<>();
    params.add(sysId);
    params.add(JdbcAuditWriter.DELETED);
    params.addAll(tables);
    boolean deleted =
        jdbc.sql(
                    "SELECT count(*) FROM sys_audit WHERE documentkey = ? AND fieldname = ?"
                        + " AND tablename IN ("
                        + marks(tables)
                        + ")")
                .params(params)
                .query(Long.class)
                .single()
            > 0;
    if (!deleted) {
      throw RecordErrors.recordNotFound();
    }
    TableMeta audit = records.table(ctx, AuditWriter.TABLE);
    if (!access.checkRecord(
        ctx, audit, Operation.READ, new RecordData(AuditWriter.TABLE, Map.of()))) {
      throw RecordErrors.recordNotFound();
    }
    return null;
  }

  private static List<Group> groups(
      JdbcClient jdbc, List<String> tables, UUID sysId, int limit, int offset) {
    List<Object> params = new ArrayList<>();
    params.add(sysId);
    params.addAll(tables);
    params.add(limit);
    params.add(offset);
    return jdbc.sql(
            "SELECT tablename, record_checkpoint, operation, sys_created_on, \"user\", reason"
                + " FROM sys_audit WHERE documentkey = ? AND tablename IN ("
                + marks(tables)
                + ") GROUP BY tablename, record_checkpoint, operation, sys_created_on, \"user\","
                + " reason ORDER BY sys_created_on DESC, record_checkpoint DESC LIMIT ? OFFSET ?")
        .params(params)
        .query((rs, i) ->
            new Group(
                new GroupKey(
                    rs.getString("tablename"),
                    rs.getInt("record_checkpoint"),
                    rs.getString("operation"),
                    rs.getObject("sys_created_on", OffsetDateTime.class)),
                rs.getString("user"),
                rs.getString("reason")))
        .list();
  }

  private static Map<GroupKey, List<Row>> rows(JdbcClient jdbc, UUID sysId, List<Group> groups) {
    OffsetDateTime newest = groups.getFirst().key().createdOn();
    OffsetDateTime oldest = groups.getLast().key().createdOn();
    Set<GroupKey> wanted = new HashSet<>(groups.stream().map(Group::key).toList());
    Map<GroupKey, List<Row>> out = new HashMap<>();
    jdbc.sql(
            "SELECT tablename, record_checkpoint, operation, sys_created_on, fieldname, oldvalue,"
                + " newvalue FROM sys_audit WHERE documentkey = ? AND sys_created_on BETWEEN ? AND ?"
                + " ORDER BY fieldname")
        .param(sysId)
        .param(oldest)
        .param(newest)
        .query(rs -> {
          GroupKey key =
              new GroupKey(
                  rs.getString("tablename"),
                  rs.getInt("record_checkpoint"),
                  rs.getString("operation"),
                  rs.getObject("sys_created_on", OffsetDateTime.class));
          if (wanted.contains(key)) {
            out.computeIfAbsent(key, k -> new ArrayList<>())
                .add(
                    new Row(
                        rs.getString("fieldname"),
                        rs.getString("oldvalue"),
                        rs.getString("newvalue")));
          }
        });
    return out;
  }

  /** 변경 목록 + 참조·choice 표시값 (현재 시점 기준) */
  private List<Change> changes(
      RecordContext ctx, JdbcClient jdbc, TableMeta table, List<Row> rows) {
    List<RecordData> olds = new ArrayList<>();
    List<RecordData> news = new ArrayList<>();
    for (Row r : rows) {
      olds.add(displayRow(table, r.field(), r.oldValue()));
      news.add(displayRow(table, r.field(), r.newValue()));
    }
    displayValues.resolve(
        ctx, jdbc, table, olds, name -> dictionary.table(ctx.tenant(), name).orElse(null));
    displayValues.resolve(
        ctx, jdbc, table, news, name -> dictionary.table(ctx.tenant(), name).orElse(null));
    List<Change> out = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      Row r = rows.get(i);
      Optional<FieldMeta> f = table.field(r.field());
      out.add(
          new Change(
              r.field(),
              f.map(m -> translations.fieldLabel(ctx, table, m)).orElse(r.field()),
              r.oldValue(),
              r.newValue(),
              olds.get(i).displayValue(r.field()).orElse(r.oldValue()),
              news.get(i).displayValue(r.field()).orElse(r.newValue())));
    }
    return out;
  }

  /** 표시값 계산용 한 필드짜리 행. 참조·날짜는 저장 타입으로 바꿔야 resolver가 인식한다 */
  private static RecordData displayRow(TableMeta table, String field, String value) {
    Map<String, Object> values = new LinkedHashMap<>();
    FieldMeta f = table.field(field).orElse(null);
    if (value != null && f != null && (f.isReference() || f.isChoice() || isDate(f))) {
      Object v = value;
      if (f.isReference() || isDate(f)) {
        try {
          v = ValueConverter.convert(f, value);
        } catch (ValueConverter.ConversionException e) {
          v = null;
        }
      }
      if (v != null) {
        values.put(field, v);
      }
    }
    return new RecordData(table.name(), values);
  }

  private static boolean isDate(FieldMeta f) {
    return f.type() == FieldType.DATE_TIME || f.type() == FieldType.DATE;
  }

  /** 요청 테이블과 그 하위 테이블 이름 (부모 테이블로 조회해도 실제 클래스로 남은 감사가 보이게) */
  private List<String> subtree(RecordContext ctx, TableMeta requested) {
    return dictionary.tables(ctx.tenant()).values().stream()
        .filter(t -> t.hierarchy().contains(requested.name()))
        .map(TableMeta::name)
        .sorted()
        .toList();
  }

  private static String marks(List<String> values) {
    return String.join(", ", values.stream().map(v -> "?").toList());
  }

  /** 저장 한 번(checkpoint)의 변경 묶음 */
  public record Entry(
      int checkpoint,
      String operation,
      String user,
      String reason,
      @JsonProperty("sys_created_on") OffsetDateTime createdOn,
      List<Change> changes) {}

  public record Change(
      String field,
      String label,
      @JsonProperty("old") String oldValue,
      @JsonProperty("new") String newValue,
      @JsonProperty("old_display") String oldDisplay,
      @JsonProperty("new_display") String newDisplay) {}

  private record GroupKey(
      String table, int checkpoint, String operation, OffsetDateTime createdOn) {}

  private record Group(GroupKey key, String user, String reason) {}

  private record Row(String field, String oldValue, String newValue) {}
}
