package com.vulnops.platform.sla;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.tenant.TenantKey;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 테넌트별 SLA 정의. 꺼진 정의도 담는다 (진행 중인 측정을 끝내야 한다) */
@Component
class SlaCache implements RecordCommitListener {

  private final SlaCalendars reader;
  private final Map<TenantKey, List<SlaDefinition>> cache = new ConcurrentHashMap<>();

  /** 비울 때마다 는다. 읽는 동안 비웠으면 읽은 목록을 넣지 않는다 */
  private final Map<TenantKey, AtomicLong> generations = new ConcurrentHashMap<>();

  SlaCache(SlaCalendars reader) {
    this.reader = reader;
  }

  @Override
  public boolean supports(String table) {
    return SlaDefinition.TABLE.equals(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    generation(tenant).incrementAndGet();
    cache.remove(tenant);
  }

  private AtomicLong generation(TenantKey tenant) {
    return generations.computeIfAbsent(tenant, t -> new AtomicLong());
  }

  List<SlaDefinition> definitions(TenantKey tenant) {
    List<SlaDefinition> cached = cache.get(tenant);
    if (cached != null) {
      return cached;
    }
    long generation = generation(tenant).get();
    List<SlaDefinition> loaded =
        reader
            .all(RecordContext.system(tenant), SlaDefinition.TABLE, "ORDERBYorder^ORDERBYname")
            .stream()
            .map(SlaDefinition::of)
            .toList();
    if (generation(tenant).get() != generation) {
      return loaded;
    }
    cache.put(tenant, loaded);
    if (generation(tenant).get() != generation) {
      cache.remove(tenant, loaded);
      return loaded;
    }
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      // 이 트랜잭션이 정의를 바꾼 뒤 읽었을 수 있다: 롤백되면 버린다
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              if (status != STATUS_COMMITTED) {
                cache.remove(tenant, loaded);
              }
            }
          });
    }
    return loaded;
  }
}
