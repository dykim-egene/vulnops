package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 쓰기 경로 4a단계: 스키마 정의 테이블(sys_db_object·sys_dictionary) 쓰기에 따른 DDL (P-02). 레코드 엔진이 같은 트랜잭션에서 호출한다.
 */
public interface SchemaWriteHook {

  boolean supports(String table);

  /** 3단계(검증) 직후. 규칙 위반이면 예외. */
  default void beforeSave(Event event) {}

  /** 4단계(저장) 직후. DDL·파생 레코드 생성. */
  default void afterSave(Event event) {}

  /** null이 아니면 삭제 대신 이 변경으로 수정한다 (예: 필드 삭제 = active=false). */
  default Map<String, Object> deleteAsUpdate(Event event) {
    return null;
  }

  /**
   * @param previous update·delete의 변경 전 (insert는 null)
   * @param current insert·update의 변경 후 (delete는 null)
   */
  record Event(
      RecordContext ctx,
      JdbcClient jdbc,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current) {}
}
