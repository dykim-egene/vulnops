package com.vulnops.platform.updateset.pkg;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * 패키지 엔트리 하나를 테넌트 테이블에 쓴다.
 *
 * <p><b>레코드 엔진 우회 예외</b>: server/CLAUDE.md의 "부트스트랩(Package Loader 초기 단계)" 예외에 해당한다. 딕셔너리 자신을 정의하는
 * {@code baseline-core}({@link PackageLoader#BOOTSTRAP_PACKAGE})만 이 경로로 쓴다. 나머지 패키지는 {@link
 * RecordPackageWriter}(레코드 엔진)로 쓴다 (P-03 §9).
 *
 * <p>식별자는 {@link TenantSchemaCatalog}(현재 스키마의 실제 테이블·컬럼)에 있는 것만 인용해서 쓰고, 값은 모두 바인딩한다.
 */
final class BootstrapRecordWriter {

  /** 패키지가 쓴 레코드의 sys_created_by/sys_updated_by. 이 값이 아니면 테넌트가 수정한 레코드로 본다. */
  static final String SYSTEM_USER = com.vulnops.platform.record.RecordContext.PACKAGE_USER;

  /** 엔진이 관리하는 컬럼. payload에 있으면 거부한다. */
  private static final Set<String> MANAGED =
      Set.of(
          "sys_id",
          "sys_created_on",
          "sys_created_by",
          "sys_updated_on",
          "sys_updated_by",
          "sys_mod_count",
          "sys_scope",
          "sys_update_name",
          "sys_policy",
          "sys_class_name");

  /** udt_name → CAST 대상 타입. 목록에 없는 타입의 컬럼은 쓰지 않는다. */
  private static final Map<String, String> CASTS =
      Map.of(
          "varchar", "varchar",
          "text", "text",
          "int4", "integer",
          "int8", "bigint",
          "numeric", "numeric",
          "bool", "boolean",
          "uuid", "uuid",
          "timestamptz", "timestamptz",
          "date", "date",
          "jsonb", "jsonb");

  private static final Pattern IDENTIFIER = Pattern.compile("^[a-z_][a-z0-9_]{0,62}$");

  enum Outcome {
    INSERTED,
    UPDATED,
    UNCHANGED,
    SKIPPED_TENANT_MODIFIED
  }

  private BootstrapRecordWriter() {}

  static Outcome write(
      JdbcClient jdbc,
      TenantSchemaCatalog.Table table,
      PackageEntry entry,
      UUID scopeId,
      boolean baseline) {
    Map<String, String> values = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> field : entry.payload().properties()) {
      String column = field.getKey();
      TenantSchemaCatalog.Column col = table.columns().get(column);
      if (col == null || col.generated() || MANAGED.contains(column)) {
        throw new PackageIntegrityException(
            "column not allowed in payload: " + table.name() + "." + column);
      }
      values.put(column, text(field.getValue()));
    }
    if (table.has("sys_scope")) {
      values.put("sys_scope", scopeId.toString());
    }
    if (table.has("sys_policy")) {
      values.put("sys_policy", baseline ? "protected" : "");
    }
    if (table.has("sys_class_name")) {
      values.put("sys_class_name", table.name());
    }

    Map<String, Object> current =
        jdbc
            .sql(
                "SELECT sys_updated_by, "
                    + (table.has("sys_policy") ? "sys_policy" : "NULL AS sys_policy")
                    + " FROM "
                    + quote(table.name())
                    + " WHERE sys_id = ?")
            .param(entry.sysId())
            .query()
            .listOfRows()
            .stream()
            .findFirst()
            .orElse(null);

    if (current == null) {
      insert(jdbc, table, entry.sysId(), values);
      return Outcome.INSERTED;
    }
    if ("protected".equals(current.get("sys_policy"))
        && !SYSTEM_USER.equals(current.get("sys_updated_by"))) {
      return Outcome.SKIPPED_TENANT_MODIFIED;
    }
    return update(jdbc, table, entry.sysId(), values) ? Outcome.UPDATED : Outcome.UNCHANGED;
  }

  private static void insert(
      JdbcClient jdbc, TenantSchemaCatalog.Table table, UUID sysId, Map<String, String> values) {
    List<String> cols = new ArrayList<>(List.of("sys_id", "sys_created_by", "sys_updated_by"));
    List<String> exprs = new ArrayList<>(List.of("?", "?", "?"));
    List<Object> params = new ArrayList<>(List.of(sysId, SYSTEM_USER, SYSTEM_USER));
    values.forEach((c, v) -> {
      cols.add(quote(c));
      exprs.add(cast(table, c));
      params.add(v);
    });
    String sql =
        "INSERT INTO "
            + quote(table.name())
            + " ("
            + String.join(", ", cols)
            + ") VALUES ("
            + String.join(", ", exprs)
            + ")";
    jdbc.sql(sql).params(params).update();
  }

  /** 값이 실제로 다를 때만 갱신한다(멱등: 같은 값이면 sys_mod_count 그대로). */
  private static boolean update(
      JdbcClient jdbc, TenantSchemaCatalog.Table table, UUID sysId, Map<String, String> values) {
    List<String> sets = new ArrayList<>();
    List<String> cols = new ArrayList<>();
    List<String> exprs = new ArrayList<>();
    values.forEach((c, v) -> {
      sets.add(quote(c) + " = " + cast(table, c));
      cols.add(quote(c));
      exprs.add(cast(table, c));
    });
    String sql =
        "UPDATE "
            + quote(table.name())
            + " SET "
            + String.join(", ", sets)
            + ", sys_mod_count = sys_mod_count + 1, sys_updated_on = now(), sys_updated_by = ?"
            + " WHERE sys_id = ? AND ROW("
            + String.join(", ", cols)
            + ") IS DISTINCT FROM ROW("
            + String.join(", ", exprs)
            + ")";
    List<Object> params = new ArrayList<>(values.values());
    params.add(SYSTEM_USER);
    params.add(sysId);
    params.addAll(values.values());
    return jdbc.sql(sql).params(params).update() > 0;
  }

  private static String cast(TenantSchemaCatalog.Table table, String column) {
    String udt = table.columns().get(column).udtName();
    String type = CASTS.get(udt);
    if (type == null) {
      throw new PackageIntegrityException(
          "unsupported column type " + udt + ": " + table.name() + "." + column);
    }
    return "CAST(? AS " + type + ")";
  }

  static String quote(String identifier) {
    if (!IDENTIFIER.matcher(identifier).matches()) {
      throw new PackageIntegrityException("invalid identifier: " + identifier);
    }
    return '"' + identifier + '"';
  }

  private static String text(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (node.isContainer()) {
      return node.toString();
    }
    return node.asString();
  }
}
