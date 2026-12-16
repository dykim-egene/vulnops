package com.vulnops.platform.sla;

import java.time.Instant;

/**
 * 측정 하나의 시간 계산 (P-16 §6). 저장하지 않고 읽을 때·기준점을 정할 때 계산한다.
 *
 * @param target 날짜 필드가 기한일 때 그 값 (목표 시간 방식이면 null)
 * @param pausedSeconds 끝난 정지 구간의 업무 시간
 * @param pausedAt 지금 정지 중이면 정지한 시각
 */
record SlaClock(
    SlaTerms terms, Instant started, Instant target, long pausedSeconds, Instant pausedAt) {

  /** 정지 중에는 정지한 시각에서 멈춘다 */
  private Instant effective(Instant now) {
    return pausedAt != null && pausedAt.isBefore(now) ? pausedAt : now;
  }

  private WorkCalendar calendar() {
    return terms.calendar();
  }

  long elapsed(Instant now) {
    return Math.max(0, calendar().between(started, effective(now)) - pausedSeconds);
  }

  /** 기한. 목표 시간 방식은 멈춘 업무 시간만큼 미룬다 */
  Instant due() {
    return terms.byField() ? target : calendar().add(started, terms.seconds() + pausedSeconds);
  }

  long total() {
    return terms.byField() ? calendar().between(started, target) : terms.seconds();
  }

  /** 남은 업무 시간(초). 지났으면 음수 */
  long remaining(Instant now) {
    if (!terms.byField()) {
      return terms.seconds() - elapsed(now);
    }
    Instant at = effective(now);
    return at.isAfter(target) ? -calendar().between(target, at) : calendar().between(at, target);
  }

  /** 기준점(%)에 닿는 시각 */
  Instant at(int percent) {
    if (percent == SlaTerms.BREACH) {
      return due();
    }
    if (!terms.byField()) {
      return calendar().add(started, terms.seconds() * percent / 100 + pausedSeconds);
    }
    long total = total();
    return total == 0 ? target : calendar().add(started, total * percent / 100);
  }

  boolean passed(int percent, Instant now) {
    return !at(percent).isAfter(effective(now));
  }

  /** 기한을 넘겼는지 (기한과 같은 시각은 넘긴 것이 아니다) */
  boolean late(Instant now) {
    return due().isBefore(effective(now));
  }

  int percent(Instant now) {
    long total = total();
    boolean over = passed(SlaTerms.BREACH, now);
    if (total == 0) {
      return over ? 100 : 0;
    }
    long used = terms.byField() ? calendar().between(started, effective(now)) : elapsed(now);
    long percent = used * 100 / total;
    return (int) Math.min(Integer.MAX_VALUE, over ? Math.max(100, percent) : Math.min(99, percent));
  }
}
