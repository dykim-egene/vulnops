package com.vulnops.platform.event;

import com.vulnops.platform.record.RecordContext;
import java.util.UUID;

/**
 * 스크립트 액션 밖의 이벤트 받는 쪽 (알림 P-12 §B.3.1, 워크플로우 M8.4d). 이벤트를 나누는 트랜잭션에서 호출되며, 받을 것이 있으면 자기 작업을 등록한다.
 */
public interface EventReceiver {

  /**
   * @param ctx 나누는 작업의 실행 컨텍스트 (작업을 등록할 때 쓴다)
   */
  void dispatch(RecordContext ctx, UUID event, String eventName);
}
