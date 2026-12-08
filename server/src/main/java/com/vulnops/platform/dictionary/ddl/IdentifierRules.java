package com.vulnops.platform.dictionary.ddl;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.record.RecordErrors;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 런타임 테이블·필드 이름 규칙 (P-02 §3·§5). 이 규칙을 통과한 이름만 DDL 식별자로 쓴다.
 *
 * <ul>
 *   <li>소문자로 시작, 소문자·숫자·밑줄, 최대 63자 (PostgreSQL 식별자 한도 — 넘으면 DB가 잘라 버린다)
 *   <li>{@code sys_} 접두어는 코어 전용 (system 컨텍스트만)
 *   <li>앱 스코프 테이블은 {@code {scope}_}, global 사용자 정의 테이블은 {@code c_} 접두어
 *   <li>테이블 이름은 PostgreSQL 예약어 금지. 필드 이름은 항상 인용하므로 예약어 허용
 * </ul>
 */
public final class IdentifierRules {

  public static final int MAX_LENGTH = 63;
  public static final String GLOBAL_SCOPE = "global";
  public static final String GLOBAL_PREFIX = "c_";

  private static final Pattern IDENTIFIER = Pattern.compile("^[a-z][a-z0-9_]{0,62}$");

  /** 코어가 쓰는 sys_ 필드 (런타임 테이블에 자동 생성되는 표준 컬럼) */
  public static final Set<String> STANDARD_ELEMENTS =
      Set.of(
          "sys_id",
          "sys_created_on",
          "sys_created_by",
          "sys_updated_on",
          "sys_updated_by",
          "sys_mod_count",
          "sys_class_name",
          "sys_scope",
          "sys_update_name",
          "sys_policy");

  /** PostgreSQL 예약 키워드 (테이블 이름으로 쓰면 인용 없는 SQL·도구에서 사고가 난다) */
  static final Set<String> RESERVED =
      Set.of(
          "all",
          "analyse",
          "analyze",
          "and",
          "any",
          "array",
          "as",
          "asc",
          "asymmetric",
          "authorization",
          "binary",
          "both",
          "case",
          "cast",
          "check",
          "collate",
          "collation",
          "column",
          "concurrently",
          "constraint",
          "create",
          "cross",
          "current_catalog",
          "current_date",
          "current_role",
          "current_schema",
          "current_time",
          "current_timestamp",
          "current_user",
          "default",
          "deferrable",
          "desc",
          "distinct",
          "do",
          "else",
          "end",
          "except",
          "false",
          "fetch",
          "for",
          "foreign",
          "freeze",
          "from",
          "full",
          "grant",
          "group",
          "having",
          "ilike",
          "in",
          "initially",
          "inner",
          "intersect",
          "into",
          "is",
          "isnull",
          "join",
          "lateral",
          "leading",
          "left",
          "like",
          "limit",
          "localtime",
          "localtimestamp",
          "natural",
          "not",
          "notnull",
          "null",
          "offset",
          "on",
          "only",
          "or",
          "order",
          "outer",
          "overlaps",
          "placing",
          "primary",
          "references",
          "returning",
          "right",
          "select",
          "session_user",
          "similar",
          "some",
          "symmetric",
          "system_user",
          "table",
          "tablesample",
          "then",
          "to",
          "trailing",
          "true",
          "union",
          "unique",
          "user",
          "using",
          "variadic",
          "verbose",
          "when",
          "where",
          "window",
          "with");

  private IdentifierRules() {}

  /**
   * @param scope 레코드 스코프 이름 (sys_scope.scope)
   * @param system system 컨텍스트면 접두어 규칙을 적용하지 않는다 (코어·패키지)
   */
  public static void checkTableName(String name, String scope, boolean system) {
    Msg error = tableNameError(name, scope, system);
    if (error != null) {
      throw RecordErrors.validation(List.of(new FieldError("name", error)));
    }
  }

  static Msg tableNameError(String name, String scope, boolean system) {
    if (name == null || !IDENTIFIER.matcher(name).matches()) {
      return Msg.of("server.dict.identifier.format");
    }
    if (RESERVED.contains(name)) {
      return Msg.of("server.dict.table.reserved");
    }
    if (system) {
      return null;
    }
    if (name.startsWith("sys_")) {
      return Msg.of("server.dict.table.sysPrefix");
    }
    String prefix = GLOBAL_SCOPE.equals(scope) ? GLOBAL_PREFIX : scope + "_";
    if (!name.startsWith(prefix) || name.length() == prefix.length()) {
      return Msg.of("server.dict.table.prefix", prefix);
    }
    return null;
  }

  public static void checkElement(String element, boolean system) {
    Msg error = elementError(element, system);
    if (error != null) {
      throw RecordErrors.validation(List.of(new FieldError("element", error)));
    }
  }

  static Msg elementError(String element, boolean system) {
    if (element == null || !IDENTIFIER.matcher(element).matches()) {
      return Msg.of("server.dict.identifier.format");
    }
    if (element.startsWith("sys_")) {
      if (!system) {
        return Msg.of("server.dict.field.sysPrefix");
      }
      if (!STANDARD_ELEMENTS.contains(element)) {
        return Msg.of("server.dict.field.unknownStandard");
      }
    }
    return null;
  }

  public static boolean isStandard(String element) {
    return STANDARD_ELEMENTS.contains(element) || FieldMeta.SYSTEM_FIELDS.contains(element);
  }

  /** 인덱스·트리거 이름: {@code {table}_{column}_{suffix}}, 63자를 넘으면 앞부분 + 해시 8자 */
  public static String objectName(String table, String column, String suffix) {
    String name = table + "_" + (column == null ? "" : column + "_") + suffix;
    if (name.length() <= MAX_LENGTH) {
      return name;
    }
    String hash = sha256(name).substring(0, 8);
    return name.substring(0, MAX_LENGTH - 9) + "_" + hash;
  }

  private static String sha256(String s) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
