package com.vulnops.platform.workflow;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.RecordWriteListener;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/** 모의 실행 중에 레코드 엔진으로 저장한 변경을 모은다 (P-13 §10 "바뀔 필드"). 모의 실행이 아니면 아무것도 하지 않는다 */
@Component
class WorkflowSimulationChanges implements RecordWriteListener {

  /** 저장 하나. previous는 생성이면 null, current는 삭제면 null */
  record Captured(TableMeta table, Operation operation, RecordData previous, RecordData current) {}

  private static final ThreadLocal<List<Captured>> CURRENT = new ThreadLocal<>();

  static <T> T capture(List<Captured> sink, Supplier<T> work) {
    CURRENT.set(sink);
    try {
      return work.get();
    } finally {
      CURRENT.remove();
    }
  }

  @Override
  public void afterWrite(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current) {
    List<Captured> sink = CURRENT.get();
    if (sink != null && !table.name().startsWith(WorkflowService.WORKFLOW)) {
      sink.add(
          new Captured(
              table,
              operation,
              previous == null ? null : previous.copy(),
              current == null ? null : current.copy()));
    }
  }
}
