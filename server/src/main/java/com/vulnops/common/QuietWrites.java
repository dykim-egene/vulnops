package com.vulnops.common;

import java.util.function.Supplier;

/**
 * 레코드 등록·수정 알림을 보내지 않는 저장 (P-14 §9, P-12 §B.3.1). 데이터 가져오기처럼 한 번에 많은 레코드를 저장할 때 쓴다. 이벤트 알림·SLA
 * 알림·async BR·워크플로우는 그대로 실행한다.
 *
 * <p>같은 스레드에서만 유효하다. 알림 조건은 저장 트랜잭션 안에서 검사하므로 충분하다.
 */
public final class QuietWrites {

  private static final ThreadLocal<Boolean> ACTIVE = new ThreadLocal<>();

  private QuietWrites() {}

  public static boolean active() {
    return ACTIVE.get() != null;
  }

  public static <T> T run(Supplier<T> work) {
    Boolean previous = ACTIVE.get();
    ACTIVE.set(Boolean.TRUE);
    try {
      return work.get();
    } finally {
      if (previous == null) {
        ACTIVE.remove();
      }
    }
  }
}
