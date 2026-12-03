package com.vulnops.platform.rest;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.FieldPaths;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordJsonValues;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * {@link RecordData} → Table API JSON (P-10 §2, api-contract.md). 필드명은 element 그대로, 시간은 ISO-8601
 * UTC.
 *
 * <ul>
 *   <li>{@code display_value=false}: 값
 *   <li>{@code true}: 참조·choice는 표시값, 나머지는 값
 *   <li>{@code all}: 모든 필드 {@code {value, display_value}}, 참조는 {@code link}
 *       추가(exclude_reference_link면 생략)
 * </ul>
 */
final class RecordJsonMapper {

  private RecordJsonMapper() {}

  static Map<String, Object> toJson(
      TableMeta table,
      RecordData record,
      List<String> fields,
      DisplayMode mode,
      boolean excludeReferenceLink) {
    return toJson(table, Map.of(), record, fields, mode, excludeReferenceLink);
  }

  /**
   * @param tables dot-walk 키({@code a.b})의 마지막 필드 메타를 찾을 전체 테이블. 직접 필드와 같은 모양(JSON 값, 참조 link)으로
   *     내보낸다.
   */
  static Map<String, Object> toJson(
      TableMeta table,
      Map<String, TableMeta> tables,
      RecordData record,
      List<String> fields,
      DisplayMode mode,
      boolean excludeReferenceLink) {
    Map<String, Object> out = new LinkedHashMap<>();
    Iterable<String> elements = fields.isEmpty() ? record.values().keySet() : fields;
    for (String element : elements) {
      if (!record.has(element)) {
        continue;
      }
      FieldMeta field =
          FieldPaths.isDotWalk(element)
              ? FieldPaths.resolve(table, element, tables).map(List::getLast).orElse(null)
              : table.field(element).orElse(null);
      Object value = RecordJsonValues.toJson(field, record.get(element));
      String display = record.displayValue(element).orElse(null);
      switch (mode) {
        case FALSE -> out.put(element, value);
        case TRUE -> out.put(element, display != null ? display : value);
        case ALL -> {
          Map<String, Object> pair = new LinkedHashMap<>();
          pair.put("value", value);
          pair.put("display_value", display != null ? display : displayText(value));
          if (!excludeReferenceLink
              && field != null
              && field.isReference()
              && record.get(element) instanceof UUID id) {
            pair.put("link", "/api/v1/table/" + field.reference() + "/" + id);
          }
          out.put(element, pair);
        }
      }
    }
    return out;
  }

  private static String displayText(Object value) {
    return value == null ? null : value.toString();
  }
}
