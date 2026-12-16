package com.vulnops.platform.sla;

import com.vulnops.tenant.TenantKey;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 다른 기능이 이름으로 고르는 활성 SLA 정의 (워크플로우 SLA 트리거, P-16 §7) */
@Component
public class SlaCatalog {

  /**
   * @param checkpoints 기준점(%). 초과(100)는 정의에 없어도 들어 있다
   */
  public record Entry(String table, Set<Integer> checkpoints) {}

  private final SlaCache cache;

  SlaCatalog(SlaCache cache) {
    this.cache = cache;
  }

  public Map<String, Entry> checkpoints(TenantKey tenant) {
    Map<String, Entry> out = new HashMap<>();
    for (SlaDefinition d : cache.definitions(tenant)) {
      if (d.active()) {
        out.put(d.name(), new Entry(d.table(), Set.copyOf(d.terms(null).checkpoints())));
      }
    }
    return out;
  }
}
