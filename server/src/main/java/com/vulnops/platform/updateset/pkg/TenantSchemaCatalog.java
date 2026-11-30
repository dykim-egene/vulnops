package com.vulnops.platform.updateset.pkg;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 현재 테넌트 스키마의 물리 테이블·컬럼 목록. Package Loader가 SQL 식별자를 만들 때 쓰는 화이트리스트다.
 *
 * <p>M1에는 딕셔너리 기반 화이트리스트(P-02/P-03)가 아직 없으므로 information_schema를 기준으로 한다.
 */
final class TenantSchemaCatalog {

  record Column(String name, String udtName, boolean generated) {}

  record Table(String name, Map<String, Column> columns) {
    boolean has(String column) {
      return columns.containsKey(column);
    }
  }

  private final Map<String, Table> tables;

  private TenantSchemaCatalog(Map<String, Table> tables) {
    this.tables = tables;
  }

  static TenantSchemaCatalog load(JdbcClient jdbc) {
    Map<String, Map<String, Column>> cols = new LinkedHashMap<>();
    jdbc.sql(
            """
            SELECT c.table_name, c.column_name, c.udt_name, c.is_generated
              FROM information_schema.columns c
              JOIN information_schema.tables t
                ON t.table_schema = c.table_schema AND t.table_name = c.table_name
             WHERE c.table_schema = current_schema() AND t.table_type = 'BASE TABLE'
             ORDER BY c.table_name, c.ordinal_position
            """)
        .query(rs -> {
          cols.computeIfAbsent(rs.getString(1), k -> new LinkedHashMap<>())
              .put(
                  rs.getString(2),
                  new Column(rs.getString(2), rs.getString(3), "ALWAYS".equals(rs.getString(4))));
        });
    Map<String, Table> tables = new LinkedHashMap<>();
    cols.forEach((name, c) -> tables.put(name, new Table(name, Map.copyOf(c))));
    return new TenantSchemaCatalog(tables);
  }

  Optional<Table> table(String name) {
    return Optional.ofNullable(tables.get(name));
  }
}
