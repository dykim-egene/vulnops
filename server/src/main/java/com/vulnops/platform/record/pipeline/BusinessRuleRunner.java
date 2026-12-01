package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.Map;

/** 쓰기 경로 2·7단계와 조회 BR (P-06). 구현: {@code platform/script/ScriptBusinessRuleRunner}. */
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

  /** query BR이 추가하는 조건 (AND). 없으면 null */
  default EncodedQuery queryFilter(RecordContext ctx, TableMeta table) {
    return null;
  }

  /** display BR의 g_scratchpad (폼 로드, P-08에서 사용) */
  default Map<String, Object> display(RecordContext ctx, TableMeta table, RecordData record) {
    return Map.of();
  }
}
