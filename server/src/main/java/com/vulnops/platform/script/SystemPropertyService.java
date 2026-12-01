package com.vulnops.platform.script;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * System Property 조회 (P-06 §3, {@code gs.getProperty}). 테넌트별 캐시, sys_properties가 바뀌면 커밋 후 무효화한다. 서버
 * 스크립트는 {@code private=true} 속성도 읽는다 (클라이언트 노출 금지는 P-08 클라이언트 API에서 지킨다).
 */
@Component
public class SystemPropertyService implements RecordCommitListener {

  static final String TABLE = "sys_properties";

  private final ObjectProvider<RecordService> records;
  private final Map<TenantKey, Map<String, Property>> cache = new ConcurrentHashMap<>();

  public record Property(String name, String value, boolean privateProperty) {}

  public SystemPropertyService(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return TABLE.equals(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    cache.remove(tenant);
  }

  public Optional<Property> get(TenantKey tenant, String name) {
    return Optional.ofNullable(properties(tenant).get(name));
  }

  private Map<String, Property> properties(TenantKey tenant) {
    Map<String, Property> cached = cache.get(tenant);
    if (cached != null) {
      return cached;
    }
    Map<String, Property> loaded = new HashMap<>();
    for (RecordData r :
        records
            .getObject()
            .query(
                RecordContext.system(tenant),
                TABLE,
                EncodedQuery.parse("ORDERBYname"),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows()) {
      String name = (String) r.get("name");
      loaded.put(
          name, new Property(name, (String) r.get("value"), Boolean.TRUE.equals(r.get("private"))));
    }
    Map<String, Property> frozen = Map.copyOf(loaded);
    cache.put(tenant, frozen);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              if (status != STATUS_COMMITTED) {
                cache.remove(tenant, frozen);
              }
            }
          });
    }
    return frozen;
  }
}
