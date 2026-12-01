package com.vulnops.platform.record;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 한 레코드의 값. 키는 딕셔너리 element, 값은 필드 타입으로 변환된 Java 값 ({@link ValueConverter}): String, Integer, Long,
 * BigDecimal, Boolean, OffsetDateTime, LocalDate, UUID, (json) String.
 *
 * <p>읽기 결과에는 참조·choice 필드의 표시값이 함께 들어갈 수 있다.
 */
public final class RecordData {

  private final String table;
  private final Map<String, Object> values;
  private final Map<String, String> displayValues = new LinkedHashMap<>();

  public RecordData(String table, Map<String, Object> values) {
    this.table = table;
    this.values = new LinkedHashMap<>(values);
  }

  public String table() {
    return table;
  }

  public Object get(String element) {
    return values.get(element);
  }

  public boolean has(String element) {
    return values.containsKey(element);
  }

  public void put(String element, Object value) {
    values.put(element, value);
  }

  /** 값과 표시값을 함께 제거한다 (읽기 거부 필드, P-05 §3.4) */
  public void remove(String element) {
    values.remove(element);
    displayValues.remove(element);
  }

  public Map<String, Object> values() {
    return Collections.unmodifiableMap(values);
  }

  public UUID sysId() {
    return (UUID) values.get("sys_id");
  }

  public int modCount() {
    Object v = values.get("sys_mod_count");
    return v == null ? 0 : ((Number) v).intValue();
  }

  public Optional<String> displayValue(String element) {
    return Optional.ofNullable(displayValues.get(element));
  }

  public void putDisplayValue(String element, String display) {
    displayValues.put(element, display);
  }

  public RecordData copy() {
    RecordData c = new RecordData(table, values);
    c.displayValues.putAll(displayValues);
    return c;
  }
}
