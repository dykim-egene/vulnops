package com.vulnops.platform.job;

/** 관리자에게 보여 줄 이유가 있는 작업 실패. 메시지에 레코드 값·비밀값을 넣지 않는다 ({@code sys_job.last_error}에 저장). */
public class JobFailedException extends RuntimeException {

  public JobFailedException(String message) {
    super(message);
  }
}
