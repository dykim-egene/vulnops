package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;

/** 쓰기 경로 6단계 Update Set 캡처 (P-07 §3, P-03 §8). 레코드 쓰기와 같은 트랜잭션에서 호출된다. */
public interface UpdateSetCapture {

  /**
   * @param table 실제 클래스 (상속 시 하위 테이블)
   * @param previous 변경 전 레코드 (insert는 null)
   * @param current 변경 후 레코드 (delete는 null)
   */
  void capture(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current);
}
