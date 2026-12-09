package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;

/**
 * 쓰기 경로 7단계(BR after) 다음, 같은 트랜잭션에서 호출된다. 커밋 후에 할 일을 작업 큐에 등록하는 플랫폼 기능용 (알림, P-12 §B.3). 저장을 막지 않아야
 * 하므로 구현은 자기 오류를 직접 처리한다.
 */
public interface RecordWriteListener {

  /**
   * @param table 레코드의 실제 클래스
   * @param previous update·delete의 변경 전 (insert는 null)
   * @param current insert·update의 변경 후 (delete는 null)
   */
  void afterWrite(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current);
}
