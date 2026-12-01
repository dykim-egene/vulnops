package com.vulnops.platform.record;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** 레코드 값 → JSON 값 (Table API 응답, Update Set payload 공용). 시간은 ISO-8601 UTC. */
public final class RecordJsonValues {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private RecordJsonValues() {}

  public static Object toJson(FieldMeta field, Object value) {
    if (value == null) {
      return null;
    }
    if (field != null && field.type() == FieldType.JSON && value instanceof String s) {
      return JSON.readTree(s);
    }
    return switch (value) {
      case OffsetDateTime t -> DateTimeFormatter.ISO_INSTANT.format(t.toInstant());
      case LocalDate d -> d.toString();
      case UUID u -> u.toString();
      default -> value;
    };
  }
}
