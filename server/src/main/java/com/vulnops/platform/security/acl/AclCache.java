package com.vulnops.platform.security.acl;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 테넌트별 ACL 규칙 캐시 (P-05 §5). 활성 {@code sys_security_acl}과 Role 연결을 (type, operation, name)으로 색인한다.
 *
 * <p>규칙 테이블이 레코드 엔진으로 바뀌면 커밋 후 그 테넌트 캐시를 비운다. 트랜잭션 안에서 적재했다가 롤백되면(미커밋 상태를 읽었을 수 있음) 그 적재분을 버린다. 적재는
 * 레코드 엔진(system 컨텍스트)으로 읽는다 — RecordService가 ACL 엔진에 의존하므로 처음 쓸 때 찾는다.
 */
@Component
public class AclCache implements RecordCommitListener {

  static final Set<String> ACL_TABLES =
      Set.of("sys_security_acl", "sys_security_acl_role", "sys_user_role");

  private final ObjectProvider<RecordService> records;
  private final Map<TenantKey, Rules> cache = new ConcurrentHashMap<>();

  public AclCache(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return ACL_TABLES.contains(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    cache.remove(tenant);
  }

  /** (type, operation, name)의 활성 규칙. 없으면 빈 목록. */
  public List<AclRule> rules(TenantKey tenant, String type, String operation, String name) {
    return rulesOf(tenant).byKey().getOrDefault(key(type, operation, name), List.of());
  }

  private Rules rulesOf(TenantKey tenant) {
    Rules cached = cache.get(tenant);
    if (cached != null) {
      return cached;
    }
    Rules loaded = load(tenant);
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

  private Rules load(TenantKey tenant) {
    RecordContext system = RecordContext.system(tenant);
    Map<UUID, String> roleNames = new HashMap<>();
    for (RecordData r : all(system, "sys_user_role", "")) {
      roleNames.put(r.sysId(), (String) r.get("name"));
    }
    Map<UUID, Set<String>> aclRoles = new HashMap<>();
    for (RecordData r : all(system, "sys_security_acl_role", "")) {
      String role = roleNames.get((UUID) r.get("role"));
      // 삭제된 Role에 연결된 규칙은 아무도 통과할 수 없도록 이름 없는 Role로 남긴다
      aclRoles
          .computeIfAbsent((UUID) r.get("acl"), k -> new HashSet<>())
          .add(role == null ? "\0missing" : role);
    }
    Map<String, List<AclRule>> byKey = new HashMap<>();
    for (RecordData r : all(system, "sys_security_acl", "active=true")) {
      AclRule rule =
          new AclRule(
              r.sysId(),
              (String) r.get("name"),
              (String) r.get("type"),
              (String) r.get("operation"),
              (String) r.get("condition"),
              (String) r.get("script"),
              Boolean.TRUE.equals(r.get("admin_overrides")),
              aclRoles.getOrDefault(r.sysId(), Set.of()));
      byKey
          .computeIfAbsent(key(rule.type(), rule.operation(), rule.name()), k -> new ArrayList<>())
          .add(rule);
    }
    byKey.replaceAll((k, v) -> List.copyOf(v));
    return new Rules(Map.copyOf(byKey));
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

  private static String key(String type, String operation, String name) {
    return type + '|' + operation + '|' + name;
  }

  private record Rules(Map<String, List<AclRule>> byKey) {}
}
