package com.vulnops.platform.record;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.DateTimeFormats;
import com.vulnops.platform.i18n.TranslationService;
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
 * 참조·choice·번역·날짜 필드 표시값 (P-02 §6·§7, P-19). 페이지 단위로 대상 테이블마다 한 번씩 조회한다.
 *
 * <p>choice·translated 필드는 사용자 언어 → 테넌트 기본 언어 → {@code en} → 값 그대로 (P-19).
 */
@Component
public class DisplayValueResolver {

  /** 번역을 레코드별로 저장하는 타입 */
  public static final Set<String> TRANSLATED_TEXT_TYPES =
      Set.of("translated_text", "translated_html");

  private final TranslationService translations;
  private final DateTimeFormats dateTimeFormats;

  public DisplayValueResolver(TranslationService translations, DateTimeFormats dateTimeFormats) {
    this.translations = translations;
    this.dateTimeFormats = dateTimeFormats;
  }

  public void resolve(
      RecordContext ctx,
      JdbcClient jdbc,
      TableMeta table,
      Collection<RecordData> rows,
      Function<String, TableMeta> tables) {
    if (rows.isEmpty()) {
      return;
    }
    List<String> chain = translations.chain(ctx);
    DateTimeFormats.Formatter dates = dateTimeFormats.formatter(ctx);
    for (FieldMeta f : table.allFields()) {
      if (!f.active() || !f.type().hasColumn() || f.type().isSecret()) {
        continue;
      }
      if (f.isReference()) {
        resolveReference(ctx, jdbc, f, rows, tables.apply(f.reference()));
      } else if (f.isChoice()) {
        resolveChoice(jdbc, chain, f, rows);
      } else if ("translated_field".equals(f.internalType())) {
        resolveTranslatedField(ctx, table, f, rows);
      } else if (TRANSLATED_TEXT_TYPES.contains(f.internalType())) {
        resolveTranslatedText(jdbc, chain, f, rows);
      } else if (f.type() == FieldType.DATE_TIME || f.type() == FieldType.DATE) {
        rows.forEach(r ->
            dates
                .format(r.get(f.element()))
                .ifPresent(text -> r.putDisplayValue(f.element(), text)));
      }
    }
  }

  private void resolveReference(
      RecordContext ctx,
      JdbcClient jdbc,
      FieldMeta f,
      Collection<RecordData> rows,
      TableMeta target) {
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
      if ("translated_field".equals(display.internalType())) {
        labels.replaceAll((id, v) -> translations.value(ctx, target, display, v));
      }
    }
    for (RecordData r : rows) {
      if (r.get(f.element()) instanceof UUID id) {
        r.putDisplayValue(f.element(), Objects.requireNonNullElse(labels.get(id), id.toString()));
      }
    }
  }

  private static void resolveChoice(
      JdbcClient jdbc, List<String> chain, FieldMeta f, Collection<RecordData> rows) {
    // 값 → 언어 → 라벨
    Map<String, Map<String, String>> labels = new HashMap<>();
    jdbc.sql(
            """
            SELECT value, label, language FROM sys_choice
             WHERE name = ? AND element = ? AND inactive = false
            """)
        .param(f.choiceSource())
        .param(f.element())
        .query(rs -> {
          labels
              .computeIfAbsent(rs.getString("value"), k -> new HashMap<>())
              .put(rs.getString("language"), rs.getString("label"));
        });
    for (RecordData r : rows) {
      Object v = r.get(f.element());
      if (v != null) {
        String value = v.toString();
        Map<String, String> byLanguage = labels.getOrDefault(value, Map.of());
        r.putDisplayValue(
            f.element(),
            chain.stream().map(byLanguage::get).filter(Objects::nonNull).findFirst().orElse(value));
      }
    }
  }

  private void resolveTranslatedField(
      RecordContext ctx, TableMeta table, FieldMeta f, Collection<RecordData> rows) {
    for (RecordData r : rows) {
      if (r.get(f.element()) instanceof String v) {
        r.putDisplayValue(f.element(), translations.value(ctx, table, f, v));
      }
    }
  }

  /** 레코드별 번역. 값이 있는 행만 찾으므로 필드 ACL로 빠진 값의 번역은 나가지 않는다 (P-19 §12.4) */
  private static void resolveTranslatedText(
      JdbcClient jdbc, List<String> chain, FieldMeta f, Collection<RecordData> rows) {
    List<Object> ids = new ArrayList<>();
    for (RecordData r : rows) {
      if (r.get(f.element()) instanceof String && r.sysId() != null) {
        ids.add(r.sysId());
      }
    }
    if (ids.isEmpty()) {
      return;
    }
    Map<UUID, Map<String, String>> texts = new HashMap<>();
    List<Object> params = new ArrayList<>(List.of(f.table(), f.element()));
    params.addAll(ids);
    jdbc.sql(
            "SELECT documentkey, language, value FROM sys_translated_text"
                + " WHERE tablename = ? AND fieldname = ? AND documentkey IN ("
                + String.join(", ", ids.stream().map(id -> "?").toList())
                + ")")
        .params(params)
        .query(rs -> {
          texts
              .computeIfAbsent(rs.getObject("documentkey", UUID.class), k -> new HashMap<>())
              .put(rs.getString("language"), rs.getString("value"));
        });
    for (RecordData r : rows) {
      if (r.get(f.element()) instanceof String v && r.sysId() != null) {
        Map<String, String> byLanguage = texts.getOrDefault(r.sysId(), Map.of());
        r.putDisplayValue(f.element(), TranslationService.resolve(chain, byLanguage::get, v));
      }
    }
  }
}
