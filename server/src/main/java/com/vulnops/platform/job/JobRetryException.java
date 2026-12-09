package com.vulnops.platform.job;

import java.time.Duration;

/** 나중에 다시 실행할 작업. 메시지는 {@code sys_job.last_error}에 저장하므로 레코드 값·비밀값을 넣지 않는다. */
public class JobRetryException extends RuntimeException {

  private final Duration postpone;

  private JobRetryException(String message, Duration postpone) {
    super(message);
    this.postpone = postpone;
  }

  /** 실패했다. 시도 횟수가 남았으면 간격을 늘려 다시 실행한다. */
  public static JobRetryException failed(String message) {
    return new JobRetryException(message, null);
  }

  /** 아직 시도하지 않았다. 횟수를 세지 않고 {@code delay} 뒤로 미룬다. */
  public static JobRetryException postponed(String message, Duration delay) {
    return new JobRetryException(message, delay);
  }

  Duration postpone() {
    return postpone;
  }
}
