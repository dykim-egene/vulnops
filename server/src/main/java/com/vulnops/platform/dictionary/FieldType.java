package com.vulnops.platform.dictionary;

import java.util.Locale;

/**
 * 딕셔너리 internal_type을 저장·변환 방식으로 묶은 분류. 알 수 없는 사용자 정의 타입은 {@code sys_glide_object.sql_type}으로 결정한다.
 */
public enum FieldType {
  STRING,
  INTEGER,
  LONG,
  DECIMAL,
  BOOLEAN,
  DATE_TIME,
  DATE,
  UUID,
  JSON,
  /** 단방향 해시 저장. 읽기 응답·쿼리에서 제외 */
  PASSWORD,
  /** 복호화 가능한 암호화 저장(P-10, M7). M2에서는 쓰기 거부 */
  ENCRYPTED,
  /** 물리 컬럼 없음 (journal, collection) */
  NONE;

  public static FieldType of(String internalType, String sqlType) {
    String it = internalType == null ? "" : internalType;
    return switch (it) {
      case "string",
          "choice",
          "sys_class_name",
          "script",
          "conditions",
          "html",
          "url",
          "email",
          "translated_field",
          "translated_text",
          "translated_html" ->
          STRING;
      case "integer" -> INTEGER;
      case "long" -> LONG;
      case "decimal" -> DECIMAL;
      case "boolean" -> BOOLEAN;
      case "glide_date_time" -> DATE_TIME;
      case "glide_date" -> DATE;
      case "reference", "GUID" -> UUID;
      case "json" -> JSON;
      case "password" -> PASSWORD;
      case "password2" -> ENCRYPTED;
      case "journal", "collection" -> NONE;
      default -> bySqlType(sqlType);
    };
  }

  private static FieldType bySqlType(String sqlType) {
    if (sqlType == null) {
      return NONE;
    }
    return switch (sqlType.toLowerCase(Locale.ROOT)) {
      case "varchar", "text" -> STRING;
      case "int4" -> INTEGER;
      case "int8" -> LONG;
      case "numeric" -> DECIMAL;
      case "bool" -> BOOLEAN;
      case "timestamptz" -> DATE_TIME;
      case "date" -> DATE;
      case "uuid" -> UUID;
      case "jsonb" -> JSON;
      default -> NONE;
    };
  }

  public boolean hasColumn() {
    return this != NONE;
  }

  /** 읽기 응답·쿼리에 노출하면 안 되는 타입 */
  public boolean isSecret() {
    return this == PASSWORD || this == ENCRYPTED;
  }

  public boolean isText() {
    return this == STRING;
  }
}
