package com.vulnops.platform.record;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.query.QuerySqlTranslator;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 참조·choice 표시값 (P-02 §6·§7). 페이지 단위로 대상 테이블마다 한 번씩 조회한다.
 *
 * <p>choice 언어: 시스템 속성 {@code vulnops.sys.default_language} → {@code en} → 값 그대로. 사용자별 언어는 P-17.
 */
@Component
public class DisplayValueResolver {

  static final String PROP_LANGUAGE = "vulnops.sys.default_language";

  public void resolve(
      JdbcClient jdbc,
      TableMeta table,
      Collection<RecordData> rows,
      Function<String, TableMeta> tables) {
    if (rows.isEmpty()) {
      return;
    }
    for (FieldMeta f : table.allFields()) {
      if (!f.active() || !f.type().hasColumn() || f.type().isSecret()) {
        continue;
      }
      if (f.isReference()) {
        resolveReference(jdbc, f, rows, tables.apply(f.reference()));
      } else if (f.isChoice()) {
        resolveChoice(jdbc, table, f, rows);
      }
    }
  }

  private static void resolveReference(
      JdbcClient jdbc, FieldMeta f, Collection<RecordData> rows, TableMeta target) {
    Set<UUID> ids = new HashSet<>();
    for (RecordData r : rows) {
      if (r.get(f.element()) instanceof UUID id) {
        ids.add(id);
      }
    }
    if (ids.isEmpty()) {
      return;
    }
    Map<UUID, String> labels = new HashMap<>();
    FieldMeta display = target == null ? null : target.displayField().orElse(null);
    if (target != null && display != null) {
      List<UUID> list = new ArrayList<>(ids);
      String marks = String.join(", ", list.stream().map(id -> "?").toList());
      jdbc.sql(
              "SELECT \"sys_id\", CAST("
                  + QuerySqlTranslator.quote(display.element())
                  + " AS text) AS label FROM "
                  + QuerySqlTranslator.quote(display.table())
                  + " WHERE \"sys_id\" IN ("
                  + marks
                  + ")")
          .params(new ArrayList<Object>(list))
          .query(rs -> {
            labels.put(rs.getObject("sys_id", UUID.class), rs.getString("label"));
          });
    }
    for (RecordData r : rows) {
      if (r.get(f.element()) instanceof UUID id) {
        r.putDisplayValue(f.element(), Objects.requireNonNullElse(labels.get(id), id.toString()));
      }
    }
  }

  private static void resolveChoice(
      JdbcClient jdbc, TableMeta table, FieldMeta f, Collection<RecordData> rows) {
    String language =
        jdbc.sql("SELECT value FROM sys_properties WHERE name = ?")
            .param(PROP_LANGUAGE)
            .query(String.class)
            .optional()
            .orElse("en");
    Map<String, String> preferred = new HashMap<>();
    Map<String, String> english = new HashMap<>();
    jdbc.sql(
            """
            SELECT value, label, language FROM sys_choice
             WHERE name = ? AND element = ? AND inactive = false
            """)
        .param(f.choiceSource())
        .param(f.element())
        .query(rs -> {
          String lang = rs.getString("language");
          if (language.equals(lang)) {
            preferred.put(rs.getString("value"), rs.getString("label"));
          } else if ("en".equals(lang)) {
            english.put(rs.getString("value"), rs.getString("label"));
          }
        });
    for (RecordData r : rows) {
      Object v = r.get(f.element());
      if (v != null) {
        String value = v.toString();
        r.putDisplayValue(
            f.element(), preferred.getOrDefault(value, english.getOrDefault(value, value)));
      }
    }
  }
}
