package com.vulnops.platform.script;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.rest.outbound.RestMessageService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.graalvm.polyglot.Value;

/** 스크립트 API 객체({@code platform/script/api})가 쓰는 플랫폼 기능 */
public interface ScriptHost {

  RecordService records();

  /** include() — 스코프·접근·순환 검사 후 내보낸 값 */
  Value include(String name);

  /** Outbound REST 메시지 실행 (P-10 §6.6). 실패는 예외가 아니라 결과의 errorCode */
  RestMessageService.Result restMessage(RestMessageService.Call call);

  /** gs.eventQueue — 등록된 이벤트를 현재 트랜잭션에 넣는다 (P-12 §A.7) */
  void eventQueue(String name, TableMeta table, UUID document, String parm1, String parm2);

  /**
   * gs.startWorkflow — 수동·API 트리거 워크플로우를 현재 트랜잭션에 시작한다 (P-13 §14.1)
   *
   * @param inputs 입력 변수 JSON 객체 문자열
   * @return 실행 sys_id
   */
  String startWorkflow(String name, TableMeta table, UUID document, String inputs);

  /** System Property 값 (없으면 empty) */
  Optional<String> property(String name);

  /** gs.getMessage — 호출한 스크립트의 스코프 → global 순, 실행 사용자 언어 (P-19 §4) */
  String message(String key, List<String> args);

  /** 날짜·날짜시간 값의 표시 문자열 (실행 사용자 시간대·언어, P-19 §4.1). 다른 타입이면 empty */
  Optional<String> formatDate(Object value);
}
