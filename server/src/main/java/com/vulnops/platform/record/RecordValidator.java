package com.vulnops.platform.record;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.ValueConverter.ConversionException;
import com.vulnops.platform.record.query.QuerySqlTranslator;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 쓰기 경로 3단계: 딕셔너리 검증 (P-03 §5). 오류는 모아서 한 번에 400 {@code VALIDATION_FAILED}.
 *
 * <ul>
 *   <li>알 수 없는·비활성 필드, 타입 변환 실패, max_length, choice, reference, unique, mandatory
 *   <li>read_only 필드 변경은 system 컨텍스트만
 *   <li>시스템 필드(sys_id 등)는 입력을 무시한다. 단 insert의 sys_id는 형식 검사 후 허용
 * </ul>
 */
@Component
public class RecordValidator {

  private static final Set<String> HTML_TYPES = Set.of("html", "translated_html");

  /** 입력(JSON 값) → 변환된 변경 값. 오류가 있으면 400. */
  public Map<String, Object> convertInput(
      RecordContext ctx, TableMeta table, Map<String, Object> input, boolean insert) {
    Map<String, Object> changes = new LinkedHashMap<>();
    List<FieldError> errors = new ArrayList<>();
    for (Map.Entry<String, Object> e : input.entrySet()) {
      String element = e.getKey();
      FieldMeta field = table.activeField(element).orElse(null);
      if (field == null) {
        errors.add(new FieldError(element, Msg.of("server.field.unknown")));
        continue;
      }
      if (field.isSystem()) {
        if (insert && "sys_id".equals(element) && e.getValue() != null) {
          convert(field, e.getValue(), errors).ifPresent(v -> changes.put(element, v));
        } else if (ctx.packageApply() && "sys_policy".equals(element)) {
          // baseline protected 표시는 Package Loader만 쓴다 (P-01)
          convert(field, e.getValue() == null ? "" : e.getValue(), errors)
              .ifPresent(v -> changes.put(element, v));
        }
        continue;
      }
      if (field.readOnly() && !ctx.system()) {
        errors.add(new FieldError(element, Msg.of("server.field.readOnly")));
        continue;
      }
      Object value;
      try {
        value = ValueConverter.convert(field, e.getValue());
      } catch (ConversionException ex) {
        errors.add(new FieldError(element, ex.msg()));
        continue;
      }
      if (value instanceof String s
          && field.maxLength() != null
          && field.type() == FieldType.STRING
          && s.length() > field.maxLength()) {
        errors.add(new FieldError(element, Msg.of("server.field.maxLength", field.maxLength())));
        continue;
      }
      changes.put(element, value);
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
    return changes;
  }

  /**
   * html 필드 정리 (P-08 §6.6). BR before 뒤·검증 전에 호출한다 — 이번에 바뀐 html 필드를 허용 목록으로 정리해 레코드와 변경 값 모두에
   * 반영한다. 거부하지 않고 제거한다. {@code translated_html}의 레코드별 번역도 같은 규칙이다 (P-19 §12.4).
   */
  public void sanitizeHtml(
      TableMeta table,
      RecordData record,
      Map<String, Object> changed,
      Function<String, TableMeta> tables) {
    if (TranslationService.TRANSLATED_TEXT.equals(table.name()) && translatesHtml(record, tables)) {
      // 대상 필드만 바꿔 정리를 피할 수 없도록 값이 바뀌지 않았어도 정리한다
      changed.putIfAbsent("value", record.get("value"));
      clean("value", record, changed);
    }
    for (String element : List.copyOf(changed.keySet())) {
      FieldMeta f = table.field(element).orElse(null);
      if (f == null || !HTML_TYPES.contains(f.internalType())) {
        continue;
      }
      clean(element, record, changed);
    }
  }

  private static void clean(String element, RecordData record, Map<String, Object> changed) {
    if (changed.get(element) instanceof String s) {
      String clean = HtmlSanitizer.sanitize(s);
      if (!clean.equals(s)) {
        changed.put(element, clean);
        record.put(element, clean);
      }
    }
  }

  private static boolean translatesHtml(RecordData text, Function<String, TableMeta> tables) {
    if (!(text.get("tablename") instanceof String t)
        || !(text.get("fieldname") instanceof String f)) {
      return false;
    }
    TableMeta target = tables.apply(t);
    return target != null
        && target.field(f).map(m -> HTML_TYPES.contains(m.internalType())).orElse(false);
  }

  /** 저장 직전 레코드 전체 검사: mandatory, choice, reference, unique. {@code changed}는 이번에 바뀐 필드. */
  public void validateRecord(
      JdbcClient jdbc,
      TableMeta table,
      RecordData record,
      Map<String, Object> changed,
      Function<String, TableMeta> tables) {
    List<FieldError> errors = new ArrayList<>();
    for (FieldMeta f : table.allFields()) {
      if (!f.active() || !f.type().hasColumn() || f.isSystem()) {
        continue;
      }
      Object value = record.get(f.element());
      // 기본값이 빈 문자열인 필드(sys_dictionary.element 등)는 빈 값이 정상 값이다 — DB 기본값 ''가 채운다
      boolean emptyAllowed = "".equals(f.defaultValue());
      if (f.mandatory() && !emptyAllowed && (value == null || "".equals(value))) {
        // 비밀번호는 응답·이전 값에 없으므로 이번 입력만 본다 (기존 해시는 DB에 있음)
        if (!f.type().isSecret() || changed.containsKey(f.element())) {
          errors.add(new FieldError(f.element(), Msg.of("server.field.required")));
        }
        continue;
      }
      if (!changed.containsKey(f.element()) || value == null) {
        continue;
      }
      if (f.isChoice() && !validChoice(jdbc, table, f, value.toString())) {
        errors.add(new FieldError(f.element(), Msg.of("server.field.invalidChoice")));
      } else if (f.isReference() && !referenceExists(jdbc, tables.apply(f.reference()), value)) {
        errors.add(new FieldError(f.element(), Msg.of("server.field.referenceMissing")));
      } else if (f.unique() && duplicateExists(jdbc, table, f, value, record.sysId())) {
        errors.add(new FieldError(f.element(), Msg.of("server.field.duplicate")));
      }
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  /** 값이 바뀌었는지 (BigDecimal은 scale 무시) */
  public static boolean differs(Object a, Object b) {
    if (a instanceof BigDecimal x && b instanceof BigDecimal y) {
      return x.compareTo(y) != 0;
    }
    return !Objects.equals(a, b);
  }

  private static java.util.Optional<Object> convert(
      FieldMeta field, Object raw, List<FieldError> errors) {
    try {
      return java.util.Optional.ofNullable(ValueConverter.convert(field, raw));
    } catch (ConversionException ex) {
      errors.add(new FieldError(field.element(), ex.msg()));
      return java.util.Optional.empty();
    }
  }

  /** choice 목록이 정의돼 있지 않으면 값을 제한하지 않는다 (P-03 결정 로그). */
  private static boolean validChoice(JdbcClient jdbc, TableMeta table, FieldMeta f, String value) {
    List<String> values =
        jdbc.sql(
                """
                SELECT value FROM sys_choice
                 WHERE name = ? AND element = ?
                 GROUP BY value HAVING NOT bool_or(inactive)
                """)
            .param(f.choiceSource())
            .param(f.element())
            .query(String.class)
            .list();
    return values.isEmpty() || values.contains(value);
  }

  private static boolean referenceExists(JdbcClient jdbc, TableMeta target, Object value) {
    if (target == null || !(value instanceof UUID id)) {
      return false;
    }
    return jdbc.sql(
                "SELECT count(*) FROM "
                    + QuerySqlTranslator.quote(target.name())
                    + " WHERE \"sys_id\" = ?")
            .param(id)
            .query(Long.class)
            .single()
        > 0;
  }

  private static boolean duplicateExists(
      JdbcClient jdbc, TableMeta table, FieldMeta f, Object value, UUID selfId) {
    String cast = f.type() == FieldType.JSON ? "CAST(? AS jsonb)" : "?";
    return jdbc.sql(
                "SELECT count(*) FROM "
                    + QuerySqlTranslator.quote(f.table())
                    + " WHERE "
                    + QuerySqlTranslator.quote(f.element())
                    + " = "
                    + cast
                    + " AND \"sys_id\" IS DISTINCT FROM ?")
            .param(value)
            .param(selfId)
            .query(Long.class)
            .single()
        > 0;
  }
}
