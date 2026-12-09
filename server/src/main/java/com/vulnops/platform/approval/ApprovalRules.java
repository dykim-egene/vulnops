package com.vulnops.platform.approval;

/**
 * 결재선 한 칸의 결정 규칙 (P-23 §4·§8). 순수 계산만 한다.
 *
 * <ul>
 *   <li>승인 규칙: {@code one} 한 명 / {@code all} 모두 / {@code count} N명 / {@code percent} 비율
 *   <li>반려 규칙: {@code any} 한 명이 반려하면 / {@code impossible} 승인이 불가능해지면
 * </ul>
 */
final class ApprovalRules {

  enum Outcome {
    PENDING,
    APPROVED,
    REJECTED
  }

  static final String ONE = "one";
  static final String ALL = "all";
  static final String COUNT = "count";
  static final String PERCENT = "percent";
  static final String REJECT_ANY = "any";
  static final String REJECT_IMPOSSIBLE = "impossible";

  private ApprovalRules() {}

  /** 승인에 필요한 사람 수 (1 이상, 전체 이하) */
  static int required(String rule, Integer value, int total) {
    int n =
        switch (rule) {
          case ALL -> total;
          case COUNT -> value == null ? 1 : value;
          case PERCENT -> (int) Math.ceil(total * (value == null ? 100 : value) / 100.0);
          default -> 1;
        };
    return Math.max(1, Math.min(n, total));
  }

  /**
   * @param total 이 칸의 결재자 수
   * @param approved 승인한 수
   * @param rejected 반려한 수
   */
  static Outcome evaluate(
      String rule, Integer value, String rejectRule, int total, int approved, int rejected) {
    int required = required(rule, value, total);
    if (approved >= required) {
      return Outcome.APPROVED;
    }
    if (REJECT_IMPOSSIBLE.equals(rejectRule)) {
      return total - rejected < required ? Outcome.REJECTED : Outcome.PENDING;
    }
    return rejected > 0 ? Outcome.REJECTED : Outcome.PENDING;
  }
}
