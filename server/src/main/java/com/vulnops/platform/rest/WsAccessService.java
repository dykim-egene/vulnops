package com.vulnops.platform.rest;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * {@code sys_db_object.ws_access} (P-10 §4.1): false인 테이블은 OAuth(연계) 토큰으로 Table API·OpenAPI에 접근할 수
 * 없다. UI 세션에는 적용하지 않는다. 테넌트별로 ws_access=false인 테이블 이름만 캐시하고, {@code sys_db_object}가 바뀌면 커밋 후 비운다.
 * 자식 테이블은 자기 값만 본다.
 */
@Component
public class WsAccessService implements RecordCommitListener {

  private final ObjectProvider<RecordService> records;
  private final Map<TenantKey, Set<String>> denied = new ConcurrentHashMap<>();

  public WsAccessService(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return "sys_db_object".equals(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    denied.remove(tenant);
  }

  /** 연계 토큰으로 이 테이블에 접근할 수 있는지 (없는 테이블은 true — 404는 Table API가 판단) */
  public boolean allowed(TenantKey tenant, String table) {
    return !denied.computeIfAbsent(tenant, this::load).contains(table);
  }

  private Set<String> load(TenantKey tenant) {
    return records
        .getObject()
        .query(
            RecordContext.system(tenant),
            "sys_db_object",
            EncodedQuery.parse("ws_access=false^ORDERBYname"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .map(r -> String.valueOf(r.get("name")))
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
  }
}
