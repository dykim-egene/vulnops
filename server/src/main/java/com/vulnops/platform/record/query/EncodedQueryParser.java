package com.vulnops.platform.record.query;

import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.query.EncodedQuery.Clause;
import com.vulnops.platform.record.query.EncodedQuery.Condition;
import com.vulnops.platform.record.query.EncodedQuery.Group;
import com.vulnops.platform.record.query.EncodedQuery.Order;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Encoded Query 문법 파서 (P-03 §6). 문법만 검사한다 — 필드 존재·타입은 {@link QuerySqlTranslator}가 딕셔너리로 확인한다.
 *
 * <ul>
 *   <li>조건 구분 {@code ^}, OR {@code ^OR}(바로 앞 조건과 OR), 새 묶음 {@code ^NQ}
 *   <li>조건 {@code {field}{operator}{value}}, 정렬 {@code ORDERBY{field}} / {@code ORDERBYDESC{field}}
 *   <li>값 안의 {@code ^}는 {@code ^^}
 * </ul>
 */
final class EncodedQueryParser {

  static final int MAX_LENGTH = 8000;
  static final int MAX_CONDITIONS = 100;

  /** element 경로: 소문자 식별자, dot-walk 최대 3단계 (필드 4개) */
  private static final Pattern FIELD =
      Pattern.compile("^[a-z][a-z0-9_]{0,79}(\\.[a-z][a-z0-9_]{0,79}){0,3}");

  private static final Pattern ORDER_FIELD =
      Pattern.compile("^[a-z][a-z0-9_]{0,79}(\\.[a-z][a-z0-9_]{0,79}){0,3}$");

  private EncodedQueryParser() {}

  static EncodedQuery parse(String query) {
    if (query == null || query.isBlank()) {
      return EncodedQuery.EMPTY;
    }
    if (query.length() > MAX_LENGTH) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.tooLong"));
    }
    List<Group> groups = new ArrayList<>();
    List<Order> orders = new ArrayList<>();
    List<Clause> clauses = new ArrayList<>();
    List<Condition> currentOr = null;
    int count = 0;

    for (String token : split(query)) {
      boolean or = false;
      if (token.startsWith("NQ")) {
        closeClause(clauses, currentOr);
        currentOr = null;
        if (!clauses.isEmpty()) {
          groups.add(new Group(clauses));
        }
        clauses = new ArrayList<>();
        token = token.substring(2);
      } else if (token.startsWith("OR") && !token.startsWith("ORDERBY")) {
        or = true;
        token = token.substring(2);
      }
      if (token.isEmpty()) {
        if (or) {
          throw RecordErrors.invalidQuery(Msg.of("server.query.orWithoutNext"));
        }
        continue;
      }
      if (token.startsWith("ORDERBYDESC")) {
        orders.add(new Order(orderField(token.substring(11)), true));
        continue;
      }
      if (token.startsWith("ORDERBY")) {
        orders.add(new Order(orderField(token.substring(7)), false));
        continue;
      }
      if (++count > MAX_CONDITIONS) {
        throw RecordErrors.invalidQuery(Msg.of("server.query.tooManyConditions"));
      }
      Condition condition = condition(token);
      if (or) {
        if (currentOr == null) {
          throw RecordErrors.invalidQuery(Msg.of("server.query.orWithoutPrevious"));
        }
        currentOr.add(condition);
      } else {
        closeClause(clauses, currentOr);
        currentOr = new ArrayList<>();
        currentOr.add(condition);
      }
    }
    closeClause(clauses, currentOr);
    if (!clauses.isEmpty()) {
      groups.add(new Group(clauses));
    }
    return new EncodedQuery(groups, orders);
  }

  private static void closeClause(List<Clause> clauses, List<Condition> currentOr) {
    if (currentOr != null && !currentOr.isEmpty()) {
      clauses.add(new Clause(currentOr));
    }
  }

  /** {@code ^}로 나누되 {@code ^^}는 값 안의 {@code ^} */
  static List<String> split(String query) {
    List<String> tokens = new ArrayList<>();
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < query.length(); i++) {
      char ch = query.charAt(i);
      if (ch == '^') {
        if (i + 1 < query.length() && query.charAt(i + 1) == '^') {
          sb.append('^');
          i++;
        } else {
          tokens.add(sb.toString());
          sb.setLength(0);
        }
      } else {
        sb.append(ch);
      }
    }
    tokens.add(sb.toString());
    return tokens;
  }

  private static Condition condition(String token) {
    Matcher m = FIELD.matcher(token);
    if (!m.find()) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.invalidField"));
    }
    String field = m.group();
    String rest = token.substring(field.length());
    for (Operator op : Operator.BY_LENGTH) {
      if (rest.startsWith(op.token())) {
        String value = rest.substring(op.token().length());
        if (op.isUnary() && !value.isEmpty()) {
          throw RecordErrors.invalidQuery(Msg.of("server.query.unaryValue", op.token()));
        }
        if (op == Operator.BETWEEN && value.indexOf('@') < 0) {
          throw RecordErrors.invalidQuery(Msg.of("server.query.between"));
        }
        return new Condition(field, op, value);
      }
    }
    throw RecordErrors.invalidQuery(Msg.of("server.query.invalidOperator"));
  }

  private static String orderField(String field) {
    if (!ORDER_FIELD.matcher(field).matches()) {
      throw RecordErrors.invalidQuery(Msg.of("server.query.invalidOrderField"));
    }
    return field;
  }
}
