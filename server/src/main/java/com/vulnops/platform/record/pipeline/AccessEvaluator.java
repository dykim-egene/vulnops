package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;

/** 쓰기 경로 1단계·읽기 경로의 ACL 판단 (P-05가 M3에서 구현을 교체한다). */
public interface AccessEvaluator {

  /** 테이블 수준. record는 create면 입력값, 그 외 대상 레코드(목록 조회는 null). */
  boolean canAccess(RecordContext ctx, TableMeta table, Operation operation, RecordData record);
}
