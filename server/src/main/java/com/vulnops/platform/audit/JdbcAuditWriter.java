package com.vulnops.platform.audit;

import com.vulnops.common.SysIds;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordJsonValues;
import com.vulnops.platform.record.pipeline.AuditWriter;
import com.vulnops.platform.record.pipeline.Operation;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * sys_audit 기록 (P-11 §A.2). 레코드 엔진 내부 쓰기 — 재귀 감사·캡처 없음. 한 저장의 행들은 단일 배치 insert이고, {@code
 * sys_created_on}은 트랜잭션 시각(now())이라 같은 저장의 행끼리 같다.
 */
@Component
public class JdbcAuditWriter implements AuditWriter {

  /** 삭제 스냅샷 행의 fieldname */
  public static final String DELETED = "DELETED";

  /** 비밀 타입 필드 값 대신 기록하는 문자열 */
  public static final String MASK = "********";

  static final String OP_INSERT = "insert";
  static final String OP_UPDATE = "update";
  static final String OP_DELETE = "delete";
  static final String OP_EVENT = "event";

  private static final String INSERT_SQL =
      "INSERT INTO sys_audit (sys_id, sys_created_by, sys_updated_by, tablename, documentkey,"
          + " fieldname, oldvalue, newvalue, \"user\", reason, record_checkpoint, operation)"
          + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final JdbcTemplate jdbc;

  public JdbcAuditWriter(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  public void record(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current,
      Set<String> secretFields) {
    if (ctx.packageApply() || table.noAudit() || TABLE.equals(table.name())) {
      return;
    }
    List<Change> changes =
        switch (operation) {
          case CREATE -> inserted(table, current, secretFields);
          case WRITE -> updated(table, previous, current, secretFields);
          case DELETE ->
              List.of(
                  new Change(DELETED, JSON.writeValueAsString(snapshot(table, previous)), null));
          case READ -> List.of();
        };
    if (changes.isEmpty()) {
      return;
    }
    RecordData record = current != null ? current : previous;
    int checkpoint = current != null ? current.modCount() : previous.modCount() + 1;
    String op =
        switch (operation) {
          case CREATE -> OP_INSERT;
          case DELETE -> OP_DELETE;
          default -> OP_UPDATE;
        };
    String reason =
        ctx.impersonatorName() == null ? null : "impersonated by " + ctx.impersonatorName();
    write(table.name(), record.sysId(), changes, ctx.actor(), reason, checkpoint, op);
  }

  @Override
  public void event(
      String table,
      UUID documentKey,
      String field,
      String oldValue,
      String newValue,
      String user,
      String reason) {
    write(
        table,
        documentKey,
        List.of(new Change(field, oldValue, newValue)),
        user,
        reason,
        0,
        OP_EVENT);
  }

  private void write(
      String table,
      UUID documentKey,
      List<Change> changes,
      String user,
      String reason,
      int checkpoint,
      String operation) {
    List<Object[]> rows = new ArrayList<>(changes.size());
    for (Change c : changes) {
      rows.add(
          new Object[] {
            SysIds.newId(),
            user,
            user,
            table,
            documentKey,
            c.field(),
            c.oldValue(),
            c.newValue(),
            user,
            reason,
            checkpoint,
            operation
          });
    }
    jdbc.batchUpdate(INSERT_SQL, rows);
  }

  private static List<Change> inserted(
      TableMeta table, RecordData current, Set<String> secretFields) {
    List<Change> out = new ArrayList<>();
    for (FieldMeta f : audited(table)) {
      if (f.type().isSecret()) {
        if (secretFields.contains(f.element())) {
          out.add(new Change(f.element(), null, MASK));
        }
        continue;
      }
      String value = text(f, current.get(f.element()));
      if (value != null && !value.isEmpty()) {
        out.add(new Change(f.element(), null, value));
      }
    }
    return out;
  }

  private static List<Change> updated(
      TableMeta table, RecordData previous, RecordData current, Set<String> secretFields) {
    List<Change> out = new ArrayList<>();
    for (FieldMeta f : audited(table)) {
      if (f.type().isSecret()) {
        if (secretFields.contains(f.element())) {
          out.add(new Change(f.element(), MASK, MASK));
        }
        continue;
      }
      // 부모 테이블로 조회한 previous에는 자식 필드가 없다 — 부모 테이블 경로로는 자식 필드를 바꿀 수 없으므로 건너뛴다
      if (!previous.has(f.element())) {
        continue;
      }
      String before = text(f, previous.get(f.element()));
      String after = text(f, current.get(f.element()));
      if (!Objects.equals(before, after)) {
        out.add(new Change(f.element(), before, after));
      }
    }
    return out;
  }

  /** 삭제 스냅샷: 표준 컬럼 포함 레코드 전체 (저장 형식). 비밀 타입은 넣지 않는다 */
  private static Map<String, Object> snapshot(TableMeta table, RecordData record) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (FieldMeta f : table.allFields()) {
      if (!f.active() || !f.type().hasColumn() || f.type().isSecret() || !record.has(f.element())) {
        continue;
      }
      out.put(f.element(), RecordJsonValues.toJson(f, record.get(f.element())));
    }
    return out;
  }

  /** 감사 대상 필드: 활성, 물리 컬럼, 표준 컬럼 아님 */
  private static List<FieldMeta> audited(TableMeta table) {
    return table.allFields().stream()
        .filter(f -> f.active() && f.type().hasColumn() && !f.isSystem())
        .toList();
  }

  /** 저장 형식 문자열 (reference=sys_id, 날짜=ISO-8601 UTC, json=직렬화) */
  static String text(FieldMeta field, Object value) {
    Object json = RecordJsonValues.toJson(field, value);
    return switch (json) {
      case null -> null;
      case String s -> s;
      case BigDecimal d -> d.toPlainString();
      case Number n -> n.toString();
      case Boolean b -> b.toString();
      default -> JSON.writeValueAsString(json);
    };
  }

  record Change(String field, String oldValue, String newValue) {}
}
