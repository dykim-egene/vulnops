package com.vulnops.common;

import org.slf4j.MDC;

/**
 * 지금 처리하는 요청·작업의 ID (P-17 §A.1). 요청이면 서버가 만든 UUID, 작업 큐에서는 {@code job:{sys_id}}. 서버 로그의 MDC에 두므로 같은
 * 스레드에서만 보인다.
 */
public final class RequestId {

  public static final String HEADER = "X-Request-Id";
  static final String MDC_KEY = "request_id";

  private RequestId() {}

  /** 요청·작업 밖이면 null */
  public static String current() {
    return MDC.get(MDC_KEY);
  }

  public static String ofJob(Object jobId) {
    return "job:" + jobId;
  }

  /** 닫을 때까지 ID를 바꾼다. 닫으면 이전 값으로 되돌린다. */
  public static Scope open(String id) {
    String before = MDC.get(MDC_KEY);
    MDC.put(MDC_KEY, id);
    return () -> {
      if (before == null) {
        MDC.remove(MDC_KEY);
      } else {
        MDC.put(MDC_KEY, before);
      }
    };
  }

  public interface Scope extends AutoCloseable {
    @Override
    void close();
  }
}
