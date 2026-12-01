package com.vulnops.platform.record.query;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Encoded Query 허용 연산자 (P-03 §6). 이 목록 밖의 연산자는 400. */
public enum Operator {
  EQ("="),
  NE("!="),
  LT("<"),
  LE("<="),
  GT(">"),
  GE(">="),
  IN("IN"),
  NOT_IN("NOT IN"),
  STARTSWITH("STARTSWITH"),
  ENDSWITH("ENDSWITH"),
  LIKE("LIKE"),
  NOT_LIKE("NOT LIKE"),
  ISEMPTY("ISEMPTY"),
  ISNOTEMPTY("ISNOTEMPTY"),
  BETWEEN("BETWEEN"),
  SAMEAS("SAMEAS"),
  NSAMEAS("NSAMEAS"),
  ANYTHING("ANYTHING");

  /** 긴 것부터 매칭 (NOT IN > IN, <= > <, ISNOTEMPTY > ISEMPTY) */
  static final List<Operator> BY_LENGTH =
      Arrays.stream(values())
          .sorted(Comparator.comparingInt((Operator o) -> o.token.length()).reversed())
          .toList();

  private final String token;

  Operator(String token) {
    this.token = token;
  }

  public String token() {
    return token;
  }

  /** 값이 없는 연산자 */
  public boolean isUnary() {
    return this == ISEMPTY || this == ISNOTEMPTY || this == ANYTHING;
  }
}
