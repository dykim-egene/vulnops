package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import org.springframework.stereotype.Component;

/** 쓰기 경로 5단계 sys_audit (P-11, M3). M2는 아무것도 하지 않는다. */
public interface AuditWriter {

  void record(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current);

  @Component
  class NoOp implements AuditWriter {
    @Override
    public void record(
        RecordContext ctx,
        TableMeta table,
        Operation operation,
        RecordData previous,
        RecordData current) {}
  }
}
