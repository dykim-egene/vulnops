package com.vulnops.platform.record.query;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Encoded Query AST (P-03 §6). {@code groups}는 {@code ^NQ}로 나뉜 묶음(전체 OR), 묶음 안은 AND로 묶인 절, 절 안은
 * {@code ^OR}로 묶인 조건.
 *
 * <p>{@link #toString()}은 다시 Encoded Query 문자열로 직렬화한다 (리스트 필터 UI·저장용).
 */
public record EncodedQuery(List<Group> groups, List<Order> orderBy) {

  public static final EncodedQuery EMPTY = new EncodedQuery(List.of(), List.of());

  public EncodedQuery {
    groups = List.copyOf(groups);
    orderBy = List.copyOf(orderBy);
  }

  public static EncodedQuery parse(String query) {
    return EncodedQueryParser.parse(query);
  }

  /** AND로 묶인 절들 */
  public record Group(List<Clause> clauses) {
    public Group {
      clauses = List.copyOf(clauses);
    }
  }

  /** OR로 묶인 조건들 */
  public record Clause(List<Condition> conditions) {
    public Clause {
      conditions = List.copyOf(conditions);
    }
  }

  /**
   * @param field element 또는 dot-walk 경로 ({@code assigned_to.name})
   */
  public record Condition(String field, Operator operator, String value) {}

  public record Order(String field, boolean descending) {}

  @Override
  public String toString() {
    String where =
        groups.stream()
            .map(g ->
                g.clauses().stream()
                    .map(c ->
                        c.conditions().stream()
                            .map(EncodedQuery::condition)
                            .collect(Collectors.joining("^OR")))
                    .collect(Collectors.joining("^")))
            .collect(Collectors.joining("^NQ"));
    String order =
        orderBy.stream()
            .map(o -> (o.descending() ? "ORDERBYDESC" : "ORDERBY") + o.field())
            .collect(Collectors.joining("^"));
    if (where.isEmpty()) {
      return order;
    }
    return order.isEmpty() ? where : where + "^" + order;
  }

  private static String condition(Condition c) {
    String value = c.value() == null ? "" : c.value().replace("^", "^^");
    return c.field() + c.operator().token() + value;
  }
}
