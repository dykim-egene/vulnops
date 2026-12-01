package com.vulnops.platform.record.query;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.ValueConverter;
import com.vulnops.platform.record.ValueConverter.ConversionException;
import com.vulnops.platform.record.query.EncodedQuery.Clause;
import com.vulnops.platform.record.query.EncodedQuery.Condition;
import com.vulnops.platform.record.query.EncodedQuery.Group;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Encoded Query 메모리 평가기 (P-05 §4). {@link QuerySqlTranslator}와 같은 연산자·의미(NULL 처리, 대소문자 무시 패턴)를 Java
 * 값에 적용한다. ACL condition과 BR condition(P-06)이 쓴다.
 *
 * <p>dot-walk는 참조 레코드를 {@code lookup}으로 조회해서 평가한다 (파서가 최대 3단계로 제한). 한 matcher 인스턴스 안에서 조회 결과를
 * 재사용한다.
 */
public final class RecordMatcher {

  private static final Set<FieldType> COMPARABLE =
      Set.of(
          FieldType.STRING,
          FieldType.INTEGER,
          FieldType.LONG,
          FieldType.DECIMAL,
          FieldType.DATE_TIME,
          FieldType.DATE);

  private final Function<String, TableMeta> tables;
  private final BiFunction<String, UUID, Optional<RecordData>> lookup;
  private final Map<String, Optional<RecordData>> fetched = new HashMap<>();

  /**
   * @param tables 테이블 이름 → 메타 (없으면 null)
   * @param lookup 참조 레코드 조회 (테이블, sys_id). ACL 없이 읽는다
   */
  public RecordMatcher(
      Function<String, TableMeta> tables, BiFunction<String, UUID, Optional<RecordData>> lookup) {
    this.tables = tables;
    this.lookup = lookup;
  }

  /** 레코드가 쿼리를 만족하는지. 쿼리가 비어 있으면 true. 필드·값 오류는 INVALID_QUERY. */
  public boolean matches(TableMeta table, RecordData record, EncodedQuery query) {
    if (query.groups().isEmpty()) {
      return true;
    }
    for (Group g : query.groups()) {
      if (matches(table, record, g)) {
        return true;
      }
    }
    return false;
  }

  private boolean matches(TableMeta table, RecordData record, Group group) {
    for (Clause c : group.clauses()) {
      boolean any = false;
      for (Condition cond : c.conditions()) {
        if (condition(table, record, cond)) {
          any = true;
          break;
        }
      }
      if (!any) {
        return false;
      }
    }
    return true;
  }

  private boolean condition(TableMeta table, RecordData record, Condition c) {
    Resolved col = resolve(table, record, c.field());
    FieldType type = col.field().type();
    if (type == FieldType.JSON
        && !Set.of(Operator.ISEMPTY, Operator.ISNOTEMPTY, Operator.ANYTHING)
            .contains(c.operator())) {
      throw RecordErrors.invalidQuery(c.field() + ": JSON 필드는 비어 있음 여부만 조회할 수 있습니다");
    }
    Object actual = col.value();
    String raw = c.value();
    return switch (c.operator()) {
      case EQ ->
          raw.isEmpty() ? isEmpty(actual) : actual != null && same(actual, convert(col, raw));
      case NE ->
          raw.isEmpty() ? !isEmpty(actual) : actual == null || !same(actual, convert(col, raw));
      case LT -> compare(col, raw, r -> r < 0);
      case LE -> compare(col, raw, r -> r <= 0);
      case GT -> compare(col, raw, r -> r > 0);
      case GE -> compare(col, raw, r -> r >= 0);
      case IN -> actual != null && in(col, actual, raw);
      case NOT_IN -> actual == null || !in(col, actual, raw);
      case STARTSWITH -> text(col, actual) != null && text(col, actual).startsWith(lower(raw));
      case ENDSWITH -> text(col, actual) != null && text(col, actual).endsWith(lower(raw));
      case LIKE -> text(col, actual) != null && text(col, actual).contains(lower(raw));
      case NOT_LIKE -> text(col, actual) == null || !text(col, actual).contains(lower(raw));
      case ISEMPTY -> isEmpty(actual);
      case ISNOTEMPTY -> !isEmpty(actual);
      case BETWEEN -> {
        requireComparable(col);
        int at = raw.indexOf('@');
        yield actual != null
            && cmp(actual, convert(col, raw.substring(0, at))) >= 0
            && cmp(actual, convert(col, raw.substring(at + 1))) <= 0;
      }
      case SAMEAS -> {
        Object other = other(table, record, col, raw);
        yield actual != null && other != null && same(actual, other);
      }
      case NSAMEAS -> {
        Object other = other(table, record, col, raw);
        yield actual == null ? other != null : other == null || !same(actual, other);
      }
      case ANYTHING -> true;
    };
  }

  /** SQL처럼 NULL과의 크기 비교는 거짓 */
  private boolean compare(Resolved col, String raw, java.util.function.IntPredicate test) {
    requireComparable(col);
    if (raw.isEmpty()) {
      throw RecordErrors.invalidQuery(col.path() + ": 비교 값이 없습니다");
    }
    Object expected = convert(col, raw);
    return col.value() != null && test.test(cmp(col.value(), expected));
  }

  private boolean in(Resolved col, Object actual, String raw) {
    List<String> items = List.of(raw.split(",", -1));
    if (raw.isEmpty() || items.size() > 1000) {
      throw RecordErrors.invalidQuery(col.path() + ": IN 목록이 비었거나 너무 깁니다");
    }
    for (String item : items) {
      if (same(actual, convert(col, item.trim()))) {
        return true;
      }
    }
    return false;
  }

  private static String text(Resolved col, Object actual) {
    if (!col.field().type().isText()) {
      throw RecordErrors.invalidQuery(col.path() + ": 문자열 필드만 패턴 검색할 수 있습니다");
    }
    return actual == null ? null : lower(actual.toString());
  }

  private static String lower(String s) {
    return s.toLowerCase(Locale.ROOT);
  }

  private Object other(TableMeta table, RecordData record, Resolved col, String path) {
    Resolved other = resolve(table, record, path);
    if (other.field().type() != col.field().type()) {
      throw RecordErrors.invalidQuery(path + ": 비교할 필드의 타입이 다릅니다");
    }
    return other.value();
  }

  private static void requireComparable(Resolved col) {
    if (!COMPARABLE.contains(col.field().type())) {
      throw RecordErrors.invalidQuery(col.path() + ": 크기 비교를 할 수 없는 필드입니다");
    }
  }

  private static boolean isEmpty(Object v) {
    return v == null || (v instanceof String s && s.isEmpty());
  }

  private static Object convert(Resolved col, String raw) {
    try {
      Object v = ValueConverter.convert(col.field(), raw);
      if (v == null) {
        throw new ConversionException("값이 비어 있습니다");
      }
      return v;
    } catch (ConversionException e) {
      throw RecordErrors.invalidQuery(col.path() + ": " + e.getMessage());
    }
  }

  /** 값 동등 비교 (숫자·시각은 크기 비교로) */
  static boolean same(Object a, Object b) {
    if (a instanceof BigDecimal || a instanceof OffsetDateTime) {
      return cmp(a, b) == 0;
    }
    if (a instanceof Number x && b instanceof Number y) {
      return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString())) == 0;
    }
    return a.equals(b);
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  static int cmp(Object a, Object b) {
    if (a instanceof Number x && b instanceof Number y) {
      return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString()));
    }
    if (a instanceof OffsetDateTime x && b instanceof OffsetDateTime y) {
      return x.toInstant().compareTo(y.toInstant());
    }
    if (a instanceof Comparable ca && a.getClass().isInstance(b)) {
      return ca.compareTo(b);
    }
    throw RecordErrors.invalidQuery("비교할 수 없는 값입니다");
  }

  /** dot-walk 경로 → (필드, 값). 중간 참조가 비었으면 값은 null. */
  private Resolved resolve(TableMeta root, RecordData record, String path) {
    String[] parts = path.split("\\.");
    TableMeta table = root;
    RecordData current = record;
    for (int i = 0; i < parts.length; i++) {
      FieldMeta field =
          table
              .activeField(parts[i])
              .filter(f -> !f.type().isSecret())
              .orElseThrow(() -> RecordErrors.invalidQuery(path + ": 알 수 없는 필드입니다"));
      Object value = current == null ? null : current.get(field.element());
      if (i == parts.length - 1) {
        return new Resolved(field, value, path);
      }
      if (!field.isReference()) {
        throw RecordErrors.invalidQuery(path + ": 참조 필드가 아니라 dot-walk 할 수 없습니다");
      }
      TableMeta target = tables.apply(field.reference());
      if (target == null) {
        throw RecordErrors.invalidQuery(path + ": 참조 테이블이 없습니다");
      }
      current = value instanceof UUID id ? fetch(target, id) : null;
      table = target;
    }
    throw new IllegalStateException("unreachable");
  }

  private RecordData fetch(TableMeta table, UUID id) {
    return fetched
        .computeIfAbsent(table.name() + ":" + id, k -> lookup.apply(table.name(), id))
        .orElse(null);
  }

  private record Resolved(FieldMeta field, Object value, String path) {}
}
