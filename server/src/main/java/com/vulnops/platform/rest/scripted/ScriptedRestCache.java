package com.vulnops.platform.rest.scripted;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 테넌트별 Scripted REST 라우팅 캐시 (P-10 §3.2). {@code ScriptCache}와 같은 방식: 레코드 엔진 system 컨텍스트로 적재, 두
 * 테이블·스코프가 바뀌면 커밋 후 비우고, 롤백된 트랜잭션에서 적재한 것은 버린다. 비활성 definition·operation과 형식이 틀린 경로는 라우팅하지 않는다.
 */
@Component
public class ScriptedRestCache implements RecordCommitListener {

  static final String DEFINITION = "sys_ws_definition";
  static final String OPERATION = "sys_ws_operation";
  private static final Set<String> TABLES = Set.of(DEFINITION, OPERATION, "sys_scope");

  private final ObjectProvider<RecordService> records;
  private final Map<TenantKey, Map<String, RestRoutes.Api>> cache = new ConcurrentHashMap<>();

  public ScriptedRestCache(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    cache.remove(tenant);
  }

  public Optional<RestRoutes.Api> api(TenantKey tenant, String scope, String apiId) {
    return Optional.ofNullable(snapshot(tenant).get(key(scope, apiId)));
  }

  private static String key(String scope, String apiId) {
    return scope + "/" + apiId;
  }

  private Map<String, RestRoutes.Api> snapshot(TenantKey tenant) {
    Map<String, RestRoutes.Api> cached = cache.get(tenant);
    if (cached != null) {
      return cached;
    }
    Map<String, RestRoutes.Api> loaded = load(tenant);
    cache.put(tenant, loaded);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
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

  private Map<String, RestRoutes.Api> load(TenantKey tenant) {
    RecordContext system = RecordContext.system(tenant);
    Map<UUID, String> scopes = new HashMap<>();
    for (RecordData r : all(system, "sys_scope", "")) {
      scopes.put(r.sysId(), (String) r.get("scope"));
    }
    Map<UUID, List<RestRoutes.Operation>> operations = new HashMap<>();
    for (RecordData r : all(system, OPERATION, "active=true")) {
      String method = (String) r.get("http_method");
      String version = (String) r.get("version");
      String path = (String) r.get("relative_path");
      Optional<List<String>> segments = RestRoutes.parsePath(path);
      if (!RestRoutes.METHODS.contains(method)
          || version == null
          || !RestRoutes.VERSION.matcher(version).matches()
          || segments.isEmpty()) {
        continue;
      }
      operations
          .computeIfAbsent((UUID) r.get("web_service_definition"), k -> new ArrayList<>())
          .add(
              new RestRoutes.Operation(
                  r.sysId(),
                  r.modCount(),
                  (String) r.get("name"),
                  method,
                  version,
                  path,
                  segments.get(),
                  (String) r.get("script"),
                  roles((String) r.get("roles"))));
    }
    Map<String, RestRoutes.Api> out = new HashMap<>();
    for (RecordData r : all(system, DEFINITION, "active=true")) {
      String apiId = (String) r.get("api_id");
      String scope = scopes.get((UUID) r.get("sys_scope"));
      if (scope == null || apiId == null || !RestRoutes.API_ID.matcher(apiId).matches()) {
        continue;
      }
      out.put(
          key(scope, apiId),
          new RestRoutes.Api(
              r.sysId(),
              scope,
              apiId,
              (String) r.get("name"),
              (String) r.get("default_version"),
              List.copyOf(operations.getOrDefault(r.sysId(), List.of()))));
    }
    return Map.copyOf(out);
  }

  /** 쉼표 구분 Role 이름 (빈 값 = 제한 없음) */
  static Set<String> roles(String roles) {
    if (roles == null || roles.isBlank()) {
      return Set.of();
    }
    Set<String> out = new LinkedHashSet<>();
    Arrays.stream(roles.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(out::add);
    return Set.copyOf(out);
  }

  private List<RecordData> all(RecordContext system, String table, String query) {
    RecordService rs = records.getObject();
    EncodedQuery q = EncodedQuery.parse(query + (query.isEmpty() ? "" : "^") + "ORDERBYsys_id");
    List<RecordData> out = new ArrayList<>();
    int offset = 0;
    while (true) {
      List<RecordData> page =
          rs.query(system, table, q, RecordService.MAX_LIMIT, offset, DisplayMode.FALSE).rows();
      out.addAll(page);
      if (page.size() < RecordService.MAX_LIMIT) {
        return out;
      }
      offset += page.size();
    }
  }
}
