package com.vulnops.platform.sla;

import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 기준점에 닿은 뒤의 일 (P-16 §7): 알림 메일과 워크플로우 시작을 각각의 작업으로 등록한다. 측정 기록과 같은 트랜잭션이라 한 번만 등록되고, 작업이 실패해도 측정
 * 기록은 남는다.
 */
@Component
class SlaReached {

  private final RecordService records;
  private final ObjectProvider<JobQueue> queue;
  private final ObjectProvider<SlaListener> listeners;

  SlaReached(
      RecordService records,
      ObjectProvider<JobQueue> queue,
      ObjectProvider<SlaListener> listeners) {
    this.records = records;
    this.queue = queue;
    this.listeners = listeners;
  }

  /**
   * @param r 저장한 뒤의 측정 기록
   */
  void fire(RecordContext system, RecordData r) {
    RecordData row =
        records
            .get(system, SlaDefinition.TABLE, (UUID) r.get("sla"), DisplayMode.FALSE)
            .orElse(null);
    if (row == null) {
      return;
    }
    SlaDefinition d = SlaDefinition.of(row);
    int percent = ((Number) r.get("reached")).intValue();
    if (d.notifies()) {
      queue.getObject().enqueueDerived(system, SlaNotifyJob.request(d.name(), r.sysId(), percent));
    }
    SlaListener.Reached reached =
        new SlaListener.Reached(
            r.sysId(),
            d.name(),
            (String) r.get("table_name"),
            (UUID) r.get("document"),
            percent,
            percent >= SlaTerms.BREACH,
            SlaEngine.instant(r, "target_at"));
    listeners.forEach(l -> l.reached(system, reached));
  }
}
