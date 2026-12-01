package com.vulnops.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import com.vulnops.AbstractIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 스키마-딕셔너리 정합성 (server/CLAUDE.md 필수 테스트, P-01 인수 조건). 코어 Flyway를 바꾸고 baseline-core의
 * sys_db_object/sys_dictionary를 갱신하지 않으면 실패한다.
 */
class SchemaDictionaryConsistencyTests extends AbstractIntegrationTest {

  @Autowired TenantJdbc tenantJdbc;

  record PhysicalColumn(String table, String column, String udt, Integer length, boolean notNull) {}

  record DictColumn(
      String table,
      String column,
      String type,
      Integer maxLength,
      boolean mandatory,
      String sqlType,
      String reference) {}

  @Test
  void sysUserDictionaryMatchesPhysicalColumnsOneToOne() {
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j -> {
          assertThat(names(physical(j), "sys_user")).isEqualTo(names(dictionary(j), "sys_user"));
          return null;
        });
  }

  @Test
  void everyCoreTableIsSelfDescribed() {
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j -> {
          Set<String> physicalTables =
              new TreeSet<>(
                  j.sql(
                          """
                          SELECT table_name FROM information_schema.tables
                           WHERE table_schema = current_schema() AND table_type = 'BASE TABLE'
                             AND table_name <> 'flyway_schema_history'
                          """)
                      .query(String.class)
                      .list());
          Set<String> definedTables =
              new TreeSet<>(j.sql("SELECT name FROM sys_db_object").query(String.class).list());
          assertThat(definedTables).isEqualTo(physicalTables);

          Set<String> tableRecords =
              new TreeSet<>(
                  j.sql("SELECT name FROM sys_dictionary WHERE element = ''")
                      .query(String.class)
                      .list());
          assertThat(tableRecords).isEqualTo(physicalTables);

          Set<String> baselineTables =
              new TreeSet<>(
                  j.sql("SELECT name FROM sys_db_object WHERE sys_policy = 'protected'")
                      .query(String.class)
                      .list());
          List<PhysicalColumn> phys = physical(j);
          List<DictColumn> dict = dictionary(j);
          for (String table : physicalTables) {
            assertThat(names(dict, table)).as(table).isEqualTo(names(phys, table));
          }

          Map<String, DictColumn> byKey =
              dict.stream().collect(Collectors.toMap(d -> d.table() + "." + d.column(), d -> d));
          for (PhysicalColumn p : phys) {
            DictColumn d = byKey.get(p.table() + "." + p.column());
            String key = p.table() + "." + p.column();
            assertThat(d.sqlType()).as(key + " type " + d.type()).isEqualTo(p.udt());
            // 코어(baseline) 테이블은 mandatory = NOT NULL. 런타임 테이블의 일반 필드는 nullable이고
            // mandatory는 레코드 엔진이 검증한다 (P-02 §5). 표준 컬럼은 어느 쪽이든 NOT NULL
            if (baselineTables.contains(p.table()) || p.column().startsWith("sys_")) {
              assertThat(d.mandatory()).as(key + " mandatory").isEqualTo(p.notNull());
            }
            if ("varchar".equals(p.udt())) {
              assertThat(d.maxLength()).as(key + " max_length").isEqualTo(p.length());
            }
            if ("reference".equals(d.type())) {
              assertThat(definedTables).as(key + " reference").contains(d.reference());
            }
          }
          return null;
        });
  }

  private static Set<String> names(List<? extends Record> cols, String table) {
    return cols.stream()
        .map(c ->
            c instanceof PhysicalColumn p
                ? (p.table().equals(table) ? p.column() : null)
                : ((DictColumn) c).table().equals(table) ? ((DictColumn) c).column() : null)
        .filter(n -> n != null)
        .collect(Collectors.toCollection(TreeSet::new));
  }

  private static List<PhysicalColumn> physical(JdbcClient j) {
    return j.sql(
            """
            SELECT c.table_name, c.column_name, c.udt_name, c.character_maximum_length,
                   c.is_nullable = 'NO' AS not_null
              FROM information_schema.columns c
              JOIN information_schema.tables t
                ON t.table_schema = c.table_schema AND t.table_name = c.table_name
             WHERE c.table_schema = current_schema() AND t.table_type = 'BASE TABLE'
               AND c.table_name <> 'flyway_schema_history'
            """)
        .query((rs, i) ->
            new PhysicalColumn(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                (Integer) rs.getObject(4),
                rs.getBoolean(5)))
        .list();
  }

  private static List<DictColumn> dictionary(JdbcClient j) {
    return j.sql(
            """
            SELECT d.name, d.element, d.internal_type, d.max_length, d.mandatory, g.sql_type,
                   d.reference
              FROM sys_dictionary d
              LEFT JOIN sys_glide_object g ON g.name = d.internal_type
             WHERE d.element <> ''
            """)
        .query((rs, i) ->
            new DictColumn(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                (Integer) rs.getObject(4),
                rs.getBoolean(5),
                rs.getString(6),
                rs.getString(7)))
        .list();
  }
}
