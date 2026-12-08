package com.vulnops.platform.dictionary;

import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 테넌트 딕셔너리(테이블·필드) 조회 (P-02 §9). 테넌트별로 전체를 한 번에 읽어 캐시하고, 딕셔너리 테이블이 바뀐 트랜잭션이 커밋된 뒤 무효화한다. 단일 서버 기준.
 *
 * <p>SQL 식별자로 쓰는 테이블·컬럼 이름은 반드시 이 서비스가 돌려준 값만 쓴다 (security.md 동적 SQL).
 */
@Service
public class DictionaryService {

  /** 딕셔너리 캐시에 영향을 주는 테이블 */
  public static final Set<String> DICTIONARY_TABLES =
      Set.of("sys_db_object", "sys_dictionary", "sys_glide_object", "sys_choice");

  /** 테이블·컬럼 이름 형식 (P-02 §3·§5). 딕셔너리 확인 전 1차 필터 */
  public static final Pattern IDENTIFIER = Pattern.compile("^[a-z][a-z0-9_]{0,79}$");

  /** 상속 깊이 제한 (루트 포함 테이블 수, P-02 §4) */
  public static final int MAX_DEPTH = 5;

  private final TenantJdbc tenantJdbc;
  private final Map<TenantKey, Map<String, TableMeta>> cache = new ConcurrentHashMap<>();

  public DictionaryService(TenantJdbc tenantJdbc) {
    this.tenantJdbc = tenantJdbc;
  }

  public Optional<TableMeta> table(TenantKey tenant, String name) {
    if (name == null || !IDENTIFIER.matcher(name).matches()) {
      return Optional.empty();
    }
    return Optional.ofNullable(tables(tenant).get(name));
  }

  public Map<String, TableMeta> tables(TenantKey tenant) {
    Uncommitted uncommitted = uncommitted(tenant);
    if (uncommitted != null) {
      // 이 트랜잭션이 딕셔너리를 바꿨다: 미커밋 상태를 읽되 공용 캐시에 넣지 않는다 (롤백 대비)
      if (uncommitted.tables == null) {
        uncommitted.tables = tenantJdbc.inTenant(tenant, DictionaryService::load);
      }
      return uncommitted.tables;
    }
    Map<String, TableMeta> tables = cache.get(tenant);
    if (tables == null) {
      tables = tenantJdbc.inTenant(tenant, DictionaryService::load);
      cache.put(tenant, tables);
    }
    return tables;
  }

  public void evict(TenantKey tenant) {
    cache.remove(tenant);
  }

  /** 딕셔너리를 바꾼 트랜잭션이 보는 미커밋 상태. 다음 변경 전까지만 재사용한다 (패키지 적용은 한 트랜잭션에서 수천 번 조회한다) */
  private static final class Uncommitted {
    Map<String, TableMeta> tables;
  }

  /**
   * 현재 트랜잭션이 딕셔너리를 바꿨음을 표시한다. <b>딕셔너리 레코드를 쓸 때마다</b> 호출해야 이후 조회가 그 변경을 본다. 커밋되면 공용 캐시를 비운다. 트랜잭션
   * 밖이면 즉시 비운다.
   */
  public void evictAfterCommit(TenantKey tenant) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      Object key = dirtyKey(tenant);
      if (TransactionSynchronizationManager.getResource(key) instanceof Uncommitted u) {
        u.tables = null;
        return;
      }
      TransactionSynchronizationManager.bindResource(key, new Uncommitted());
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              evict(tenant);
            }

            @Override
            public void afterCompletion(int status) {
              TransactionSynchronizationManager.unbindResourceIfPossible(key);
            }
          });
    } else {
      evict(tenant);
    }
  }

  /** 루트 → 자기 순. 순환·깊이 초과(P-02 §4: 5)는 데이터 오류이므로 자기 테이블만 쓴다. */
  static List<String> hierarchy(TableMeta table, Map<String, TableMeta> own) {
    List<String> chain = new ArrayList<>();
    TableMeta current = table;
    while (current != null) {
      if (chain.contains(current.name()) || chain.size() >= MAX_DEPTH) {
        return List.of(table.name());
      }
      chain.addFirst(current.name());
      current = current.superClass() == null ? null : own.get(current.superClass());
    }
    return chain;
  }

  private static String choiceTable(List<String> hierarchy, String element, Set<String> choices) {
    for (int i = hierarchy.size() - 1; i >= 0; i--) {
      if (choices.contains(hierarchy.get(i) + "." + element)) {
        return hierarchy.get(i);
      }
    }
    return null;
  }

  /** 이 트랜잭션이 딕셔너리를 바꾸지 않았으면 null */
  private static Uncommitted uncommitted(TenantKey tenant) {
    return TransactionSynchronizationManager.isSynchronizationActive()
        ? (Uncommitted) TransactionSynchronizationManager.getResource(dirtyKey(tenant))
        : null;
  }

  private static String dirtyKey(TenantKey tenant) {
    return DictionaryService.class.getName() + ".dirty." + tenant.value();
  }

  private static Map<String, TableMeta> load(JdbcClient jdbc) {
    Map<String, String[]> glide = new HashMap<>();
    jdbc.sql("SELECT name, sql_type, scalar_length FROM sys_glide_object")
        .query(rs -> {
          glide.put(
              rs.getString("name"),
              new String[] {rs.getString("sql_type"), rs.getString("scalar_length")});
        });

    Set<String> choiceFields = new HashSet<>();
    jdbc.sql("SELECT DISTINCT name, element FROM sys_choice WHERE inactive = false")
        .query(rs -> {
          choiceFields.add(rs.getString("name") + "." + rs.getString("element"));
        });

    Map<String, Map<String, FieldMeta>> fieldsByTable = new HashMap<>();
    jdbc.sql(
            """
            SELECT name, element, column_label, internal_type, max_length, reference, mandatory,
                   read_only, "unique", display, default_value, active, attributes
              FROM sys_dictionary WHERE element <> '' ORDER BY name, sys_id
            """)
        .query(rs -> {
          String internalType = rs.getString("internal_type");
          String[] g = glide.getOrDefault(internalType, new String[2]);
          FieldType type = FieldType.of(internalType, g[0]);
          Integer maxLength = (Integer) rs.getObject("max_length");
          if (type == FieldType.STRING && maxLength == null && g[1] != null) {
            maxLength = Integer.valueOf(g[1]);
          }
          if (type != FieldType.STRING && type != FieldType.PASSWORD) {
            maxLength = null;
          }
          FieldMeta f =
              new FieldMeta(
                  rs.getString("name"),
                  rs.getString("element"),
                  rs.getString("column_label"),
                  internalType,
                  type,
                  maxLength,
                  rs.getString("reference"),
                  rs.getBoolean("mandatory"),
                  rs.getBoolean("read_only"),
                  rs.getBoolean("unique"),
                  rs.getBoolean("display"),
                  rs.getString("default_value"),
                  rs.getBoolean("active"),
                  null,
                  FieldAttributes.parse(rs.getString("attributes")));
          fieldsByTable.computeIfAbsent(f.table(), k -> new LinkedHashMap<>()).put(f.element(), f);
        });

    Map<UUID, String> namesById = new HashMap<>();
    jdbc.sql("SELECT sys_id, name FROM sys_db_object")
        .query(rs -> {
          namesById.put(rs.getObject("sys_id", UUID.class), rs.getString("name"));
        });

    Map<String, TableMeta> own = new HashMap<>();
    jdbc.sql(
            """
            SELECT sys_id, name, label, super_class, is_extendable, number_prefix, update_synch, no_audit
              FROM sys_db_object
            """)
        .query(rs -> {
          String name = rs.getString("name");
          UUID superId = rs.getObject("super_class", UUID.class);
          own.put(
              name,
              new TableMeta(
                  rs.getObject("sys_id", UUID.class),
                  name,
                  rs.getString("label"),
                  superId == null ? null : namesById.get(superId),
                  rs.getBoolean("is_extendable"),
                  rs.getString("number_prefix"),
                  rs.getBoolean("update_synch"),
                  Map.of(),
                  List.of(name),
                  rs.getBoolean("no_audit")));
        });

    Map<String, TableMeta> tables = new HashMap<>();
    for (TableMeta t : own.values()) {
      List<String> hierarchy = hierarchy(t, own);
      // 루트 → 자기 순으로 병합. 같은 element(상속 테이블의 sys_id)는 조상 정의를 유지한다
      Map<String, FieldMeta> merged = new LinkedHashMap<>();
      for (String table : hierarchy) {
        fieldsByTable.getOrDefault(table, new LinkedHashMap<>()).forEach(merged::putIfAbsent);
      }
      merged.replaceAll(
          (element, f) -> f.withChoiceTable(choiceTable(hierarchy, element, choiceFields)));
      tables.put(
          t.name(),
          new TableMeta(
              t.sysId(),
              t.name(),
              t.label(),
              t.superClass(),
              t.extendable(),
              t.numberPrefix(),
              t.updateSynch(),
              Collections.unmodifiableMap(merged),
              hierarchy,
              t.noAudit()));
    }
    return Map.copyOf(tables);
  }
}
