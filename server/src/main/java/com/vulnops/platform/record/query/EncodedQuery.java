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

  /** 조건·정렬에 쓰인 필드 경로 전부 (SAMEAS/NSAMEAS의 비교 대상 필드 포함). 필드 read ACL 검사용 (P-05 §3.4). */
  public java.util.Set<String> fieldPaths() {
    java.util.Set<String> paths = new java.util.LinkedHashSet<>();
    for (Group g : groups) {
      for (Clause c : g.clauses()) {
        for (Condition cond : c.conditions()) {
          paths.add(cond.field());
          if (cond.operator() == Operator.SAMEAS || cond.operator() == Operator.NSAMEAS) {
            paths.add(cond.value());
          }
        }
      }
    }
    orderBy.forEach(o -> paths.add(o.field()));
    return paths;
  }

  /** 두 쿼리의 OR (묶음 합치기). 정렬은 버린다. */
  public EncodedQuery or(EncodedQuery other) {
    List<Group> all = new java.util.ArrayList<>(groups);
    all.addAll(other.groups());
    return new EncodedQuery(all, List.of());
  }

  /** 두 쿼리의 AND (묶음끼리 곱). 정렬은 이 쿼리 것만 남긴다. 한쪽이 비어 있으면 다른 쪽 조건. */
  public EncodedQuery and(EncodedQuery other) {
    if (other.groups().isEmpty()) {
      return this;
    }
    if (groups.isEmpty()) {
      return new EncodedQuery(other.groups(), orderBy);
    }
    List<Group> product = new java.util.ArrayList<>();
    for (Group a : groups) {
      for (Group b : other.groups()) {
        List<Clause> clauses = new java.util.ArrayList<>(a.clauses());
        clauses.addAll(b.clauses());
        product.add(new Group(clauses));
      }
    }
    return new EncodedQuery(product, orderBy);
  }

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
