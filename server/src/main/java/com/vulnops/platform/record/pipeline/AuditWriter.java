package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import java.util.Set;
import java.util.UUID;

/**
 * 쓰기 경로 5단계 sys_audit (P-11 §A). 레코드 쓰기와 같은 트랜잭션에서 기록하고, 여기서 던진 예외는 저장까지 롤백한다. 구현은 {@code
 * platform/audit}.
 */
public interface AuditWriter {

  /** 감사 테이블. 레코드 엔진은 이 테이블에 대한 쓰기를 항상 거부한다 (§A.3). */
  String TABLE = "sys_audit";

  /**
   * 레코드 변경 기록.
   *
   * @param table 실제 클래스 (상속 시 자식 테이블)
   * @param secretFields 이번 쓰기로 값이 바뀐 비밀 타입 필드. 값은 기록하지 않는다
   */
  void record(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current,
      Set<String> secretFields);

  /**
   * 레코드 변경이 아닌 이벤트 기록 (§A.6, 예: elevate·impersonate). 호출자는 테넌트 트랜잭션 안에 있어야 한다.
   *
   * @param user 이벤트 주체 user_name
   */
  void event(
      String table,
      UUID documentKey,
      String field,
      String oldValue,
      String newValue,
      String user,
      String reason);
}
