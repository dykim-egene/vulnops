package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;

/** 쓰기 경로 6단계 Update Set 캡처 (P-07 §3, P-03 §8). 구현은 M2 4단계. */
public interface UpdateSetCapture {

  /**
   * @param record insert·update는 변경 후, delete는 삭제 직전 레코드
   */
  void capture(RecordContext ctx, TableMeta table, Operation operation, RecordData record);
}
