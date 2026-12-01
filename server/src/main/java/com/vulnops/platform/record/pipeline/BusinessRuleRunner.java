package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import org.springframework.stereotype.Component;

/** 쓰기 경로 2·7단계 (P-06, M3). M2는 아무것도 하지 않는다. */
public interface BusinessRuleRunner {

  enum When {
    BEFORE,
    AFTER
  }

  /**
   * @param previous update·delete의 변경 전 레코드 (insert는 null)
   * @param current insert·update의 변경 후 레코드 (delete는 null). BEFORE에서는 수정 가능
   */
  void run(
      RecordContext ctx,
      TableMeta table,
      When when,
      Operation operation,
      RecordData previous,
      RecordData current);

  @Component
  class NoOp implements BusinessRuleRunner {
    @Override
    public void run(
        RecordContext ctx,
        TableMeta table,
        When when,
        Operation operation,
        RecordData previous,
        RecordData current) {}
  }
}
