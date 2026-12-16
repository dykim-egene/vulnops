package com.vulnops.platform.sla;

import com.vulnops.platform.record.RecordContext;
import java.time.Instant;
import java.util.UUID;

/** SLA 기준점에 닿은 것을 받는 쪽 (P-16 §7). 측정을 기록하는 트랜잭션에서 부르므로 작업만 등록한다. */
public interface SlaListener {

  /**
   * @param sla 정의 이름 (지금 이름)
   * @param percent 새로 지난 기준점 가운데 가장 높은 것
   * @param due 기한
   */
  record Reached(
      UUID measurement,
      String sla,
      String table,
      UUID document,
      int percent,
      boolean breached,
      Instant due) {}

  void reached(RecordContext system, Reached r);
}
