package com.vulnops.platform.sla;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import org.springframework.stereotype.Component;

/** 업무 폼의 SLA 영역과 목록의 SLA 컬럼을 보일지 (P-16 §9) */
@Component
public class SlaDisplay {

  private final SlaCache cache;

  SlaDisplay(SlaCache cache) {
    this.cache = cache;
  }

  /** 이 테이블에 쓰는 정의가 있는지. 꺼진 정의도 측정 기록이 남아 있을 수 있어 포함한다 */
  public boolean applies(RecordContext ctx, TableMeta table) {
    return !table.name().startsWith("sys")
        && cache.definitions(ctx.tenant()).stream()
            .anyMatch(d -> table.hierarchy().contains(d.table()));
  }
}
