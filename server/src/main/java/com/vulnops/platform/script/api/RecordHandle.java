package com.vulnops.platform.script.api;

import com.vulnops.common.ApiException;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordValidator;
import com.vulnops.platform.record.ValueConverter;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.Operator;
import com.vulnops.platform.script.ScriptExecution;
import com.vulnops.platform.script.ScriptHost;
import com.vulnops.platform.script.SyslogWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Value;
import org.springframework.http.HttpStatus;

/**
 * JS {@code Record}의 호스트 쪽 (server-script-api.md). 모든 읽기·쓰기는 실행 사용자 컨텍스트로 {@link RecordService}를
 * 거친다 — ACL·BR·감사·Update Set 캡처가 그대로 적용되고, 이 객체가 권한을 올리는 경로는 없다.
 *
 * <p>BR의 {@code current}·{@code previous}는 레코드 엔진이 넘긴 값을 감싼 {@link #bound} 핸들이다. before BR의
 * current만 값을 바꿀 수 있고, 바꾼 값은 엔진이 그대로 저장한다.
 */
public final class RecordHandle {

  private final ScriptHost host;
  private final TableMeta table;

  // BR current/previous
  private final boolean bound;
  private final boolean mutable;

  /** async BR의 current: 보통 레코드처럼 저장할 수 있고, 변경 비교는 저장할 때의 previous와 한다 */
  private final boolean async;

  private final RecordData previous;
  private boolean newRecord;
  private boolean abort;

  // 현재 행
  private RecordData data;
  private final Map<String, Object> pending = new LinkedHashMap<>();

  // 쿼리
  private final List<String> conditions = new ArrayList<>();
  private final List<String> orders = new ArrayList<>();
  private int limit = RecordService.MAX_LIMIT;
  private int offset;
  private List<RecordData> rows;
  private int index = -1;

  private RecordHandle(
      ScriptHost host,
      TableMeta table,
      RecordData data,
      RecordData previous,
      boolean bound,
      boolean mutable,
      boolean newRecord,
      boolean async) {
    this.async = async;
    this.host = host;
    this.table = table;
    this.data = data;
    this.previous = previous;
    this.bound = bound;
    this.mutable = mutable;
    this.newRecord = newRecord;
  }

  /** {@code new Record(table)} */
  public static RecordHandle create(ScriptHost host, String tableName) {
    TableMeta table;
    try {
      table = host.records().table(ctx(), tableName);
    } catch (ApiException e) {
      throw new ScriptApiException("Table not found: " + tableName);
    }
    return new RecordHandle(host, table, null, null, false, false, true, false);
  }

  /**
   * BR의 current/previous.
   *
   * @param previous current 핸들의 변경 비교 기준 (previous 핸들 자신은 null)
   * @param mutable before BR의 current만 true
   */
  public static RecordHandle bound(
      ScriptHost host,
      TableMeta table,
      RecordData data,
      RecordData previous,
      boolean mutable,
      boolean newRecord) {
    return new RecordHandle(host, table, data, previous, true, mutable, newRecord, false);
  }

  /** async BR의 current (P-12 §A.4): 최신 레코드. update()·deleteRecord()는 실행 사용자 권한으로 저장한다 */
  public static RecordHandle async(
      ScriptHost host, TableMeta table, RecordData data, RecordData previous) {
    return new RecordHandle(host, table, data, previous, false, false, false, true);
  }

  /** 쿼리 BR의 current: 조건만 모은다 */
  public static RecordHandle queryBuilder(ScriptHost host, TableMeta table) {
    return new RecordHandle(host, table, null, null, false, false, true, false);
  }

  private static RecordContext ctx() {
    return ScriptExecution.active().ctx();
  }

  TableMeta table() {
    return table;
  }

  public boolean aborted() {
    return abort;
  }

  // ---------------------------------------------------------------- 쿼리

  @HostAccess.Export
  public void addQuery(String field, String op, Value value, boolean or) {
    Operator operator = operator(op);
    String text;
    if (operator.isUnary()) {
      text = "";
    } else if (value != null && value.hasArrayElements()) {
      List<String> parts = new ArrayList<>();
      for (long i = 0; i < value.getArraySize(); i++) {
        parts.add(JsValues.text(JsValues.fromJs(value.getArrayElement(i))));
      }
      text = String.join(",", parts);
    } else {
      text = JsValues.text(JsValues.fromJs(value));
    }
    String condition = field + operator.token() + text.replace("^", "^^");
    if (or) {
      if (conditions.isEmpty()) {
        throw new ScriptApiException("addOrCondition requires a preceding addQuery");
      }
      conditions.set(conditions.size() - 1, conditions.getLast() + "^OR" + condition);
    } else {
      conditions.add(condition);
    }
  }

  @HostAccess.Export
  public void addEncodedQuery(String query) {
    if (query != null && !query.isBlank()) {
      EncodedQuery.parse(query); // 문법 오류는 여기서
      conditions.add(query);
    }
  }

  @HostAccess.Export
  public void orderBy(String field, boolean descending) {
    orders.add((descending ? "ORDERBYDESC" : "ORDERBY") + field);
  }

  @HostAccess.Export
  public void setLimit(int n) {
    limit = Math.max(1, Math.min(n, RecordService.MAX_LIMIT));
  }

  @HostAccess.Export
  public void setOffset(int n) {
    offset = Math.max(0, n);
  }

  @HostAccess.Export
  public String getEncodedQuery() {
    return String.join("^", conditions);
  }

  @HostAccess.Export
  public void query() {
    List<String> parts = new ArrayList<>(conditions);
    parts.addAll(orders);
    EncodedQuery q = parseQuery(String.join("^", parts));
    rows = host.records().query(ctx(), table.name(), q, limit, offset, DisplayMode.ALL).rows();
    index = -1;
    data = null;
  }

  @HostAccess.Export
  public boolean next() {
    if (rows == null) {
      throw new ScriptApiException("Call query() first");
    }
    if (index + 1 >= rows.size()) {
      return false;
    }
    data = rows.get(++index);
    pending.clear();
    newRecord = false;
    return true;
  }

  @HostAccess.Export
  public boolean hasNext() {
    return rows != null && index + 1 < rows.size();
  }

  @HostAccess.Export
  public int getRowCount() {
    return rows == null ? 0 : rows.size();
  }

  /** 없거나 ACL로 읽을 수 없으면 false */
  @HostAccess.Export
  public boolean get(String sysId) {
    UUID id;
    try {
      id = UUID.fromString(sysId);
    } catch (IllegalArgumentException e) {
      return false;
    }
    Optional<RecordData> found = host.records().get(ctx(), table.name(), id, DisplayMode.ALL);
    found.ifPresent(r -> {
      data = r;
      pending.clear();
      newRecord = false;
    });
    return found.isPresent();
  }

  // ---------------------------------------------------------------- 값

  @HostAccess.Export
  public Object getValue(String field) {
    FieldMeta f = field(field);
    return data == null ? null : JsValues.toJs(data.get(f.element()));
  }

  @HostAccess.Export
  public void setValue(String field, Value value) {
    FieldMeta f = field(field);
    if (f.isSystem()) {
      throw new ScriptApiException("Scripts cannot change standard columns: " + field);
    }
    if (bound && !mutable) {
      throw new ScriptApiException(
          "Record values cannot be changed here (only current in a before Business Rule)");
    }
    Object raw = JsValues.fromJs(value);
    Object converted;
    try {
      converted = ValueConverter.convert(f, raw);
    } catch (ValueConverter.ConversionException e) {
      throw new ScriptApiException(field + ": " + e.getMessage());
    }
    if (data == null) {
      data = new RecordData(table.name(), new LinkedHashMap<>());
    }
    data.put(f.element(), converted);
    if (!bound) {
      pending.put(f.element(), raw);
    }
  }

  @HostAccess.Export
  public String getDisplayValue(String field) {
    FieldMeta f = field(field);
    if (data == null) {
      return null;
    }
    Object value = data.get(f.element());
    // 날짜는 항상 현재 값으로 만든다 (BR의 current·setValue 뒤에도 같은 형식)
    return host.formatDate(value)
        .or(() -> data.displayValue(f.element()))
        .orElseGet(() -> value == null ? null : JsValues.text(value));
  }

  /** 참조 레코드 (없거나 ACL로 읽을 수 없으면 null) */
  @HostAccess.Export
  public RecordHandle getRef(String field) {
    FieldMeta f = field(field);
    if (!f.isReference()) {
      throw new ScriptApiException("Not a reference field: " + field);
    }
    Object id = data == null ? null : data.get(f.element());
    if (id == null) {
      return null;
    }
    RecordHandle ref = create(host, f.reference());
    return ref.get(id.toString()) ? ref : null;
  }

  @HostAccess.Export
  public String getUniqueValue() {
    return data == null || data.sysId() == null ? null : data.sysId().toString();
  }

  @HostAccess.Export
  public String getTableName() {
    return table.name();
  }

  @HostAccess.Export
  public boolean isNewRecord() {
    return newRecord;
  }

  @HostAccess.Export
  public boolean isValidRecord() {
    return data != null && data.sysId() != null && !newRecord;
  }

  /** field가 null이면 아무 필드나 바뀌었는지 */
  @HostAccess.Export
  public boolean changes(String field) {
    if (!bound && !async) {
      return field == null ? !pending.isEmpty() : pending.containsKey(field(field).element());
    }
    if (data == null) {
      return false;
    }
    if (field != null) {
      String element = field(field).element();
      return previous == null
          ? data.get(element) != null
          : RecordValidator.differs(previous.get(element), data.get(element));
    }
    if (previous == null) {
      return true;
    }
    for (Map.Entry<String, Object> e : data.values().entrySet()) {
      if (RecordValidator.differs(previous.get(e.getKey()), e.getValue())) {
        return true;
      }
    }
    return false;
  }

  @HostAccess.Export
  public boolean changesTo(String field, Value value) {
    if (!changes(field)) {
      return false;
    }
    Object now = data == null ? null : data.get(field(field).element());
    return Objects.equals(JsValues.text(now), JsValues.text(JsValues.fromJs(value)));
  }

  @HostAccess.Export
  public void setAbortAction(boolean abort) {
    if (async) {
      ScriptExecution.active()
          .log(
              SyslogWriter.Level.WARN,
              "setAbortAction has no effect in an async Business Rule (the record is already saved)");
      return;
    }
    if (!bound || !mutable) {
      throw new ScriptApiException(
          "setAbortAction can only be used on current in a before Business Rule");
    }
    this.abort = abort;
  }

  // ---------------------------------------------------------------- 쓰기

  /** 레코드 엔진 insert (ACL·BR·감사·캡처). 새 sys_id */
  @HostAccess.Export
  public String insert() {
    if (bound) {
      throw new ScriptApiException("current and previous of a Business Rule cannot be inserted");
    }
    RecordData saved = host.records().insert(ctx(), table.name(), new LinkedHashMap<>(pending));
    data = saved;
    pending.clear();
    newRecord = false;
    rows = null;
    return saved.sysId().toString();
  }

  /** 레코드 엔진 update. 읽은 뒤 다른 곳에서 바뀌었으면 sys_mod_count 충돌 예외 */
  @HostAccess.Export
  public String update() {
    if (bound) {
      throw new ScriptApiException(
          "Do not call update() on current of a Business Rule (use setValue in a before rule and the engine saves it)");
    }
    UUID id = requireRow();
    if (!pending.isEmpty()) {
      RecordData saved =
          host.records()
              .update(
                  ctx(), table.name(), id, new LinkedHashMap<>(pending), data.modCount(), false);
      data = saved;
      pending.clear();
    }
    return id.toString();
  }

  @HostAccess.Export
  public void deleteRecord() {
    if (bound) {
      throw new ScriptApiException(
          "current and previous of a Business Rule cannot be deleted with deleteRecord");
    }
    UUID id = requireRow();
    host.records().delete(ctx(), table.name(), id, data.modCount());
    data = null;
    pending.clear();
  }

  // ---------------------------------------------------------------- 내부

  private UUID requireRow() {
    if (data == null || data.sysId() == null || newRecord) {
      throw new ScriptApiException("No record is loaded (use after get() or next())");
    }
    return data.sysId();
  }

  private FieldMeta field(String element) {
    return table
        .activeField(element)
        .orElseThrow(() ->
            new ScriptApiException("Field does not exist in " + table.name() + ": " + element));
  }

  private static Operator operator(String op) {
    for (Operator o : Operator.values()) {
      if (o.token().equals(op)) {
        return o;
      }
    }
    throw new ScriptApiException("Operator is not allowed: " + op);
  }

  private static EncodedQuery parseQuery(String query) {
    try {
      return EncodedQuery.parse(query);
    } catch (ApiException e) {
      if (e.status() == HttpStatus.BAD_REQUEST) {
        throw new ScriptApiException("Query error: " + e.getMessage());
      }
      throw e;
    }
  }
}
