package com.vulnops.platform.job;

import com.vulnops.platform.record.RecordContext;
import java.time.Duration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 작업 종류 하나의 처리 (P-12 §A.2). 서버 코드만 등록한다 — 스크립트나 API로 종류를 추가할 수 없다. */
public interface JobHandler {

  enum Mode {
    /** 처리와 완료 표시를 한 트랜잭션으로 저장한다. 서버가 꺼지면 다시 실행해도 중복 반영이 없다. */
    TRANSACTIONAL,
    /** 트랜잭션 밖에서 실행한다 (스크립트, 외부 호출). 서버가 꺼지면 어디까지 했는지 알 수 없다. */
    EXTERNAL
  }

  /** {@code sys_job.type} */
  String type();

  Mode mode();

  /** 실행 시간 상한. 임대 시간의 기준이며, 실제로 멈추는 일은 처리 코드가 한다. */
  Duration timeout();

  /** 실패했을 때 포함 최대 시도 횟수. 1이면 자동 재시도하지 않는다. */
  default int maxAttempts() {
    return 1;
  }

  /** EXTERNAL 작업을 다시 실행해도 안전한지. false면 서버가 꺼졌을 때 {@code needs_check}로 남긴다. */
  default boolean retrySafe() {
    return false;
  }

  /**
   * @param ctx 실행 사용자 (Role은 실행 직전에 계산). 테넌트는 작업이 들어 있던 스키마다
   */
  void run(RecordContext ctx, Job job);

  /**
   * 실행기가 작업을 확인할 때마다 호출한다. 서버가 꺼지거나 관리자가 취소해 {@link #run}이 마무리하지 못한 일을 작업 상태에 맞춘다.
   *
   * @param jdbc 중단된 작업을 정리한 트랜잭션
   */
  default void reconcile(JdbcClient jdbc) {}
}
