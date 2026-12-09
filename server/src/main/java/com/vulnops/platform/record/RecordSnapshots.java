package com.vulnops.platform.record;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** 커밋 후 작업에 넘기는 변경 전 레코드 (async BR, 알림). 비밀 필드는 담지 않는다. */
public final class RecordSnapshots {

  private RecordSnapshots() {}

  public static Map<String, Object> snapshot(TableMeta table, RecordData record) {
    Map<String, Object> out = new LinkedHashMap<>();
    record
        .values()
        .forEach((element, value) -> {
          FieldMeta f = table.field(element).orElse(null);
          if (f != null && f.type().hasColumn() && !f.type().isSecret() && value != null) {
            out.put(element, RecordJsonValues.toJson(f, value));
          }
        });
    return out;
  }

  /** 저장 뒤에 없어지거나 타입이 바뀐 필드는 건너뛴다. */
  public static RecordData restore(TableMeta table, JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    RecordData out = new RecordData(table.name(), Map.of());
    node.properties()
        .forEach(e -> {
          FieldMeta f = table.field(e.getKey()).orElse(null);
          if (f != null && f.type().hasColumn()) {
            JsonNode v = e.getValue();
            try {
              out.put(
                  f.element(),
                  ValueConverter.convert(f, v.isContainer() ? v.toString() : v.asString()));
            } catch (ValueConverter.ConversionException ignored) {
              // 타입이 바뀐 필드
            }
          }
        });
    return out;
  }
}
