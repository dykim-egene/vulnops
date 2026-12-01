package com.vulnops.platform.script;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
 * 테넌트별 활성 Business Rule·Script Include·스코프 이름 캐시 (P-06). 테이블이 레코드 엔진으로 바뀌면 커밋 후 비우고, 트랜잭션 안에서 적재했다가
 * 롤백되면 그 적재분을 버린다 ({@code AclCache}와 같은 방식). 적재는 레코드 엔진 system 컨텍스트로 읽는다.
 */
@Component
public class ScriptCache implements RecordCommitListener {

  static final Set<String> TABLES = Set.of("sys_script", "sys_script_include", "sys_scope");

  private final ObjectProvider<RecordService> records;
  private final Map<TenantKey, Snapshot> cache = new ConcurrentHashMap<>();

  public ScriptCache(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  /** Business Rule (sys_script) */
  public record BusinessRule(
      UUID sysId,
      int modCount,
      String name,
      String collection,
      String when,
      int order,
      boolean onInsert,
      boolean onUpdate,
      boolean onDelete,
      boolean onQuery,
      String condition,
      String script,
      String scope) {}

  /** Script Include (sys_script_include) */
  public record Include(
      UUID sysId,
      int modCount,
      String name,
      String apiName,
      String script,
      boolean clientCallable,
      String access,
      String scope) {

    public boolean packagePrivate() {
      return "package_private".equals(access);
    }
  }

  private record Snapshot(
      Map<String, List<BusinessRule>> rulesByTable,
      Map<String, Include> includes,
      Map<UUID, String> scopes) {}

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    cache.remove(tenant);
  }

  /** 테이블 하나에 직접 정의된 활성 BR (order, name 순) */
  public List<BusinessRule> rules(TenantKey tenant, String table) {
    return snapshot(tenant).rulesByTable().getOrDefault(table, List.of());
  }

  public Optional<Include> include(TenantKey tenant, String apiName) {
    return Optional.ofNullable(snapshot(tenant).includes().get(apiName));
  }

  /** sys_scope sys_id → scope 이름 (없으면 global) */
  public String scopeName(TenantKey tenant, UUID scopeSysId) {
    return snapshot(tenant).scopes().getOrDefault(scopeSysId, "global");
  }

  private Snapshot snapshot(TenantKey tenant) {
    Snapshot cached = cache.get(tenant);
    if (cached != null) {
      return cached;
    }
    Snapshot loaded = load(tenant);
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

  private Snapshot load(TenantKey tenant) {
    RecordContext system = RecordContext.system(tenant);
    Map<UUID, String> scopes = new HashMap<>();
    for (RecordData r : all(system, "sys_scope", "")) {
      scopes.put(r.sysId(), (String) r.get("scope"));
    }
    Map<String, List<BusinessRule>> rules = new HashMap<>();
    for (RecordData r : all(system, "sys_script", "active=true")) {
      BusinessRule br =
          new BusinessRule(
              r.sysId(),
              r.modCount(),
              (String) r.get("name"),
              (String) r.get("collection"),
              (String) r.get("when"),
              r.get("order") instanceof Number n ? n.intValue() : 100,
              Boolean.TRUE.equals(r.get("action_insert")),
              Boolean.TRUE.equals(r.get("action_update")),
              Boolean.TRUE.equals(r.get("action_delete")),
              Boolean.TRUE.equals(r.get("action_query")),
              (String) r.get("condition"),
              (String) r.get("script"),
              scopes.getOrDefault((UUID) r.get("sys_scope"), "global"));
      rules.computeIfAbsent(br.collection(), k -> new ArrayList<>()).add(br);
    }
    Comparator<BusinessRule> byOrder =
        Comparator.comparingInt(BusinessRule::order)
            .thenComparing(BusinessRule::name)
            .thenComparing(BusinessRule::sysId);
    rules.replaceAll((k, v) -> v.stream().sorted(byOrder).toList());
    Map<String, Include> includes = new HashMap<>();
    for (RecordData r : all(system, "sys_script_include", "active=true")) {
      Include inc =
          new Include(
              r.sysId(),
              r.modCount(),
              (String) r.get("name"),
              (String) r.get("api_name"),
              (String) r.get("script"),
              Boolean.TRUE.equals(r.get("client_callable")),
              (String) r.get("access"),
              scopes.getOrDefault((UUID) r.get("sys_scope"), "global"));
      includes.put(inc.apiName(), inc);
    }
    return new Snapshot(Map.copyOf(rules), Map.copyOf(includes), Map.copyOf(scopes));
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
