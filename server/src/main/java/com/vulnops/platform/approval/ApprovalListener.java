package com.vulnops.platform.approval;

import com.vulnops.platform.record.RecordContext;
import java.util.UUID;

/**
 * 결재 결과를 받는 쪽 (P-23 §6·§15). 결재 기능은 받는 쪽을 모르고, 결재 문서의 {@code source}가 같은 받는 쪽만 부른다. 결정과 같은 트랜잭션에서
 * 부르므로 예외를 던지면 결정도 저장되지 않는다.
 */
public interface ApprovalListener {

  /** 결재 문서의 {@code source} 값 (예: {@code workflow}) */
  String source();

  /**
   * @param ctx 결정한 사람 (회수는 요청자, 취소는 취소한 쪽)
   */
  void onResult(RecordContext ctx, ApprovalResult result);

  /**
   * 이 결재의 알림 메일을 대신 받을 사용자 (워크플로우 실제 실행 시험, P-13 §14.14). 바꾸지 않으면 null
   *
   * @param sourceRef 결재 문서의 {@code source_ref}
   */
  default UUID mailTo(RecordContext ctx, UUID sourceRef) {
    return null;
  }
}
