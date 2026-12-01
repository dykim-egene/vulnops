package com.vulnops.platform.record.pipeline;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import org.springframework.stereotype.Component;

/** 4단계(Update Set 캡처)에서 실제 구현으로 교체한다. */
@Component
public class NoOpUpdateSetCapture implements UpdateSetCapture {

  @Override
  public void capture(RecordContext ctx, TableMeta table, Operation operation, RecordData record) {}
}
