package com.vulnops.platform.record.query;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.ValueConverter;
import com.vulnops.platform.record.ValueConverter.ConversionException;
import com.vulnops.platform.record.query.EncodedQuery.Clause;
import com.vulnops.platform.record.query.EncodedQuery.Condition;
import com.vulnops.platform.record.query.EncodedQuery.Group;
import com.vulnops.platform.record.query.EncodedQuery.Order;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Encoded Query AST → SQL 조각 (P-03 §6). 식별자는 딕셔너리에서 찾은 이름만 인용해서 쓰고, 값은 모두 바인딩한다.
 *
 * <p>조회 테이블 별칭은 {@code t0}, 그 조상 테이블은 {@code t0_0}(루트), {@code t0_1} … (ADR-006: INNER JOIN, sys_id
 * 공유). dot-walk는 참조 필드마다 {@code LEFT JOIN}을 하나씩 추가한다 (같은 경로는 재사용, 대상의 조상도 LEFT JOIN).
 */
public final class QuerySqlTranslator {

  public static final String ROOT_ALIAS = "t0";
  private static final Set<FieldType> COMPARABLE =
      Set.of(
          FieldType.STRING,
          FieldType.INTEGER,
          FieldType.LONG,
          FieldType.DECIMAL,
          FieldType.DATE_TIME,
          FieldType.DATE);

  private final TableMeta root;
  private final Function<String, TableMeta> tables;
  private final Map<String, String> joinAliases = new LinkedHashMap<>();
  private final StringBuilder joins = new StringBuilder();
  private final List<Object> params = new ArrayList<>();

  /**
   * @param tables 참조 대상 테이블 이름 → 메타 (없으면 null)
   */
  public QuerySqlTranslator(TableMeta root, Function<String, TableMeta> tables) {
    this.root = root;
    this.tables = tables;
  }

  /**
   * WHERE 조건 SQL (조건이 없으면 {@code TRUE}). 이 호출로 생긴 JOIN·파라미터는 {@link #joins()}, {@link #params()}.
   */
  public String where(EncodedQuery query) {
    if (query.groups().isEmpty()) {
      return "TRUE";
    }
    List<String> groups = new ArrayList<>();
    for (Group g : query.groups()) {
      List<String> ands = new ArrayList<>();
      for (Clause c : g.clauses()) {
        List<String> ors = new ArrayList<>();
        for (Condition cond : c.conditions()) {
          ors.add(condition(cond));
        }
        ands.add(ors.size() == 1 ? ors.getFirst() : "(" + String.join(" OR ", ors) + ")");
      }
      groups.add("(" + String.join(" AND ", ands) + ")");
    }
    return groups.size() == 1 ? groups.getFirst() : "(" + String.join(" OR ", groups) + ")";
  }

  /** ORDER BY 목록 (항상 마지막에 t0.sys_id로 안정 정렬). */
  public String orderBy(EncodedQuery query) {
    List<String> parts = new ArrayList<>();
    for (Order o : query.orderBy()) {
      Column col = resolve(o.field());
      if (col.field().type() == FieldType.JSON) {
        throw RecordErrors.invalidQuery(Msg.of("server.query.notSortable", o.field()));
      }
      parts.add(col.sql() + (o.descending() ? " DESC" : " ASC"));
    }
    parts.add(ROOT_ALIAS + ".\"sys_id\"");
    return String.join(", ", parts);
  }

  /** dot-walk로 추가된 JOIN (조회 테이블 자신의 상속 JOIN은 제외) */
  public String joins() {
    return joins.toString();
  }

  /** FROM 절 전체: 조회 테이블 + 조상 JOIN + dot-walk JOIN. where/orderBy 호출 뒤에 쓴다. */
  public String from() {
    return quote(root.name()) + " " + ROOT_ALIAS + hierarchyJoins(root, ROOT_ALIAS, false) + joins;
  }

  /** 테이블의 조상 테이블 JOIN. {@code alias}는 자기 테이블 별칭. */
  public static String hierarchyJoins(TableMeta table, String alias, boolean left) {
    StringBuilder sb = new StringBuilder();
    List<String> hierarchy = table.hierarchy();
    for (int i = 0; i < hierarchy.size() - 1; i++) {
      String a = alias + "_" + i;
      sb.append(left ? " LEFT JOIN " : " JOIN ")
          .append(quote(hierarchy.get(i)))
          .append(' ')
          .append(a)
          .append(" ON ")
          .append(a)
          .append(".\"sys_id\" = ")
          .append(alias)
          .append(".\"sys_id\"");
    }
    return sb.toString();
  }

  /** 필드 컬럼 참조: 필드를 소유한 계층 테이블의 별칭을 쓴다. */
  public static String column(TableMeta table, String alias, FieldMeta field) {
    String owner = field.table();
    if (owner.equals(table.name())) {
      return alias + "." + quote(field.element());
    }
    int index = table.hierarchy().indexOf(owner);
    if (index < 0) {
      throw new IllegalStateException("field owner not in hierarchy: " + owner);
    }
    return alias + "_" + index + "." + quote(field.element());
  }

  public List<Object> params() {
    return List.copyOf(params);
  }

  private String condition(Condition c) {
    Column col = resolve(c.field());
    FieldType type = col.field().type();
    String value = c.value();
    if (type == FieldType.JSON
        && !Set.of(Operator.ISEMPTY, Operator.ISNOTEMPTY, Operator.ANYTHING)
            .contains(c.operator())) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.jsonField", c.field()));
    }
    return switch (c.operator()) {
      case EQ -> value.isEmpty() ? empty(col, true) : col.sql() + " = " + bind(col, value);
      case NE ->
          value.isEmpty() ? empty(col, false) : col.sql() + " IS DISTINCT FROM " + bind(col, value);
      case LT -> compare(col, "<", value);
      case LE -> compare(col, "<=", value);
      case GT -> compare(col, ">", value);
      case GE -> compare(col, ">=", value);
      case IN -> col.sql() + " IN (" + bindList(col, value) + ")";
      case NOT_IN ->
          "(" + col.sql() + " NOT IN (" + bindList(col, value) + ") OR " + col.sql() + " IS NULL)";
      case STARTSWITH -> like(col, escapeLike(value) + "%", false);
      case ENDSWITH -> like(col, "%" + escapeLike(value), false);
      case LIKE -> like(col, "%" + escapeLike(value) + "%", false);
      case NOT_LIKE -> like(col, "%" + escapeLike(value) + "%", true);
      case ISEMPTY -> empty(col, true);
      case ISNOTEMPTY -> empty(col, false);
      case BETWEEN -> {
        requireComparable(col, c.field());
        int at = value.indexOf('@');
        yield col.sql()
            + " BETWEEN "
            + bind(col, value.substring(0, at))
            + " AND "
            + bind(col, value.substring(at + 1));
      }
      case SAMEAS -> col.sql() + " = " + other(col, value).sql();
      case NSAMEAS -> col.sql() + " IS DISTINCT FROM " + other(col, value).sql();
      case ANYTHING -> "TRUE";
    };
  }

  private String compare(Column col, String op, String value) {
    requireComparable(col, col.path());
    if (value.isEmpty()) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.noValue", col.path()));
    }
    return col.sql() + " " + op + " " + bind(col, value);
  }

  private String like(Column col, String pattern, boolean negate) {
    if (!col.field().type().isText()) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.textOnly", col.path()));
    }
    params.add(pattern);
    String expr = col.sql() + " ILIKE ? ESCAPE '\\'";
    return negate ? "(NOT (" + expr + ") OR " + col.sql() + " IS NULL)" : expr;
  }

  private static String empty(Column col, boolean isEmpty) {
    if (col.field().type().isText()) {
      return isEmpty
          ? "(" + col.sql() + " IS NULL OR " + col.sql() + " = '')"
          : "(" + col.sql() + " IS NOT NULL AND " + col.sql() + " <> '')";
    }
    return col.sql() + (isEmpty ? " IS NULL" : " IS NOT NULL");
  }

  private Column other(Column col, String path) {
    Column other = resolve(path);
    if (other.field().type() != col.field().type()) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.typeMismatch", path));
    }
    return other;
  }

  private static void requireComparable(Column col, String path) {
    if (!COMPARABLE.contains(col.field().type())) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.notComparable", path));
    }
  }

  private String bind(Column col, String raw) {
    params.add(convert(col, raw));
    return col.field().type() == FieldType.JSON ? "CAST(? AS jsonb)" : "?";
  }

  private String bindList(Column col, String raw) {
    List<String> items = List.of(raw.split(",", -1));
    if (raw.isEmpty() || items.size() > 1000) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.inList", col.path()));
    }
    List<String> marks = new ArrayList<>();
    for (String item : items) {
      marks.add(bind(col, item.trim()));
    }
    return String.join(", ", marks);
  }

  private static Object convert(Column col, String raw) {
    try {
      Object v = ValueConverter.convert(col.field(), raw);
      if (v == null) {
        throw new ConversionException(Msg.of("server.value.empty"));
      }
      return v;
    } catch (ConversionException e) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.value", col.path(), e.msg()));
    }
  }

  static String escapeLike(String value) {
    return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
  }

  /** dot-walk 경로 → 컬럼. 중간 필드는 모두 참조 필드여야 한다. */
  private Column resolve(String path) {
    String[] parts = path.split("\\.");
    TableMeta table = root;
    String alias = ROOT_ALIAS;
    StringBuilder prefix = new StringBuilder();
    for (int i = 0; i < parts.length; i++) {
      FieldMeta field = queryableField(table, parts[i], path);
      String columnSql = column(table, alias, field);
      if (i == parts.length - 1) {
        return new Column(columnSql, field, path);
      }
      if (!field.isReference()) {
        throw RecordErrors.invalidQuery(Msg.of("server.query.notReference", path));
      }
      TableMeta target = tables.apply(field.reference());
      if (target == null) {
        throw RecordErrors.invalidQuery(Msg.of("server.query.referenceMissing", path));
      }
      prefix.append(prefix.isEmpty() ? "" : ".").append(parts[i]);
      alias =
          joinAliases.computeIfAbsent(
              prefix.toString(),
              k -> {
                String a = "t" + (joinAliases.size() + 1);
                joins
                    .append(" LEFT JOIN ")
                    .append(quote(target.name()))
                    .append(' ')
                    .append(a)
                    .append(" ON ")
                    .append(a)
                    .append(".\"sys_id\" = ")
                    .append(columnSql)
                    .append(hierarchyJoins(target, a, true));
                return a;
              });
      table = target;
    }
    throw new IllegalStateException("unreachable");
  }

  private static FieldMeta queryableField(TableMeta table, String element, String path) {
    FieldMeta field =
        table
            .activeField(element)
            .orElseThrow(
                () -> RecordErrors.invalidQuery(Msg.of("server.query.unknownField", path)));
    if (field.type().isSecret()) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.unknownField", path));
    }
    return field;
  }

  /** 딕셔너리에서 확인한 식별자만 인용한다 (식별자 형식상 큰따옴표가 들어갈 수 없음). */
  public static String quote(String identifier) {
    return '"' + identifier + '"';
  }

  private record Column(String sql, FieldMeta field, String path) {}
}
