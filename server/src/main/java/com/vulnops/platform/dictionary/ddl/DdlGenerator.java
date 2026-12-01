package com.vulnops.platform.dictionary.ddl;

import static com.vulnops.platform.record.query.QuerySqlTranslator.quote;

import com.vulnops.platform.dictionary.FieldType;
import java.util.Locale;

/**
 * 런타임 DDL 문자열 생성 (P-02). 실행하지 않는다. 식별자는 {@link IdentifierRules}를 통과했거나 딕셔너리에서 온 이름만 받는다 — 값(기본값 등)은
 * DDL에 넣지 않고 바인딩 가능한 DML로 처리한다.
 *
 * <p>표준 컬럼 정의는 코어 Flyway(V202611301000~)와 같다. 일반 필드는 nullable (mandatory는 레코드 엔진이 검증, P-02 §5).
 */
public final class DdlGenerator {

  public static final int DEFAULT_VARCHAR = 255;

  private DdlGenerator() {}

  public static String createTable(String table) {
    return "CREATE TABLE " + quote(table) + " (\"sys_id\" uuid NOT NULL PRIMARY KEY)";
  }

  public static String dropTable(String table) {
    return "DROP TABLE " + quote(table);
  }

  /**
   * @param glideSqlType sys_glide_object.sql_type (varchar/text/int4 …)
   * @param maxLength varchar 길이 (없으면 255)
   */
  public static String addColumn(
      String table, String element, FieldType type, String glideSqlType, Integer maxLength) {
    String definition =
        IdentifierRules.STANDARD_ELEMENTS.contains(element)
            ? standardDefinition(table, element)
            : columnType(type, glideSqlType, maxLength);
    return "ALTER TABLE " + quote(table) + " ADD COLUMN " + quote(element) + " " + definition;
  }

  public static String widenVarchar(String table, String element, int maxLength) {
    return "ALTER TABLE "
        + quote(table)
        + " ALTER COLUMN "
        + quote(element)
        + " TYPE varchar("
        + maxLength
        + ")";
  }

  public static String createIndex(String table, String element, boolean unique) {
    String name = IdentifierRules.objectName(table, element, unique ? "uk" : "idx");
    return (unique ? "CREATE UNIQUE INDEX " : "CREATE INDEX ")
        + quote(name)
        + " ON "
        + quote(table)
        + " ("
        + quote(element)
        + ")";
  }

  public static String dropUniqueIndex(String table, String element) {
    return "DROP INDEX IF EXISTS " + quote(IdentifierRules.objectName(table, element, "uk"));
  }

  /** baseline protected 레코드 삭제 방지 트리거 (P-01 결정 로그: 런타임 메타데이터 테이블에도 붙인다) */
  public static String protectDeleteTrigger(String table) {
    return "CREATE TRIGGER "
        + quote(IdentifierRules.objectName(table, null, "protect_delete"))
        + " BEFORE DELETE ON "
        + quote(table)
        + " FOR EACH ROW EXECUTE FUNCTION sys_prevent_protected_delete()";
  }

  static String columnType(FieldType type, String glideSqlType, Integer maxLength) {
    String sql = glideSqlType == null ? "" : glideSqlType.toLowerCase(Locale.ROOT);
    return switch (type) {
      case STRING, PASSWORD ->
          "text".equals(sql)
              ? "text"
              : "varchar(" + (maxLength == null ? DEFAULT_VARCHAR : maxLength) + ")";
      case ENCRYPTED -> "text";
      case INTEGER -> "integer";
      case LONG -> "bigint";
      case DECIMAL -> "numeric";
      case BOOLEAN -> "boolean";
      case DATE_TIME -> "timestamptz";
      case DATE -> "date";
      case UUID -> "uuid";
      case JSON -> "jsonb";
      case NONE -> throw new IllegalArgumentException("no column for type NONE");
    };
  }

  static String standardDefinition(String table, String element) {
    return switch (element) {
      case "sys_created_on", "sys_updated_on" -> "timestamptz NOT NULL DEFAULT now()";
      case "sys_created_by", "sys_updated_by" -> "varchar(100) NOT NULL";
      case "sys_mod_count" -> "integer DEFAULT 0 NOT NULL";
      // 테이블 이름은 IdentifierRules 형식이라 문자열 리터럴에 넣어도 안전하다
      case "sys_class_name" -> "varchar(80) DEFAULT '" + table + "' NOT NULL";
      case "sys_scope" -> "uuid NOT NULL";
      case "sys_update_name" ->
          "varchar(250) GENERATED ALWAYS AS ('" + table + "_' || sys_id::text) STORED NOT NULL";
      case "sys_policy" -> "varchar(20) DEFAULT '' NOT NULL";
      default -> throw new IllegalArgumentException("not a standard column: " + element);
    };
  }
}
