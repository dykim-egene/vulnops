package com.vulnops.platform.ui;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * UI 메타데이터 레코드(뷰·폼·리스트·메뉴·UI Policy·Client Script·UI Script)의 테넌트별 캐시 (P-08 §5.2). 해당 테이블이 바뀐 트랜잭션이
 * 커밋되면 비운다. ACL 평가 결과는 캐시하지 않는다.
 */
@Component
public class UiMetadataCache implements RecordCommitListener {

  public static final String VIEW = "sys_ui_view";
  public static final String FORM = "sys_ui_form";
  public static final String LIST = "sys_ui_list";
  public static final String APPLICATION = "sys_app_application";
  public static final String MODULE = "sys_app_module";
  public static final String POLICY = "sys_ui_policy";
  public static final String POLICY_ACTION = "sys_ui_policy_action";
  public static final String CLIENT_SCRIPT = "sys_client_script";
  public static final String UI_SCRIPT = "sys_ui_script";
  public static final String DEFAULT_VIEW = "default";

  static final Set<String> TABLES =
      Set.of(
          VIEW, FORM, LIST, APPLICATION, MODULE, POLICY, POLICY_ACTION, CLIENT_SCRIPT, UI_SCRIPT);
  private static final int PAGE = RecordService.MAX_LIMIT;

  /** 활성 sys_ui_form 한 행 */
  public record FormDef(JsonNode layout, UUID scope) {}

  /** sys_ui_list 한 행 */
  public record ListDef(UUID sysId, List<String> columns, String defaultOrder, Integer pageSize) {}

  /** 메뉴 레코드 (표시 규칙 적용 전, order·title 순) */
  public record Menu(List<RecordData> applications, List<RecordData> modules) {}

  /** 활성 UI Policy·Client Script·전역 UI Script (P-08 §7·§8). 테이블별, order 순 */
  public record DynamicForm(
      Map<String, List<RecordData>> policies,
      Map<UUID, List<RecordData>> policyActions,
      Map<String, List<RecordData>> clientScripts,
      List<RecordData> uiScripts) {}

  record Snapshot(
      Map<String, UUID> viewIds,
      Map<String, FormDef> forms,
      Map<String, ListDef> lists,
      Menu menu,
      DynamicForm dynamic) {}

  private final ObjectProvider<RecordService> records;
  private final JsonMapper json;
  private final Map<TenantKey, Snapshot> cache = new ConcurrentHashMap<>();

  /** 테넌트별 무효화 횟수. 스냅샷을 읽는 사이에 커밋된 변경이 있으면 그 스냅샷은 캐시에 남기지 않는다. */
  private final Map<TenantKey, Long> generations = new ConcurrentHashMap<>();

  public UiMetadataCache(ObjectProvider<RecordService> records, JsonMapper json) {
    this.records = records;
    this.json = json;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    generations.merge(tenant, 1L, Long::sum);
    cache.remove(tenant);
  }

  public Optional<UUID> viewId(TenantKey tenant, String name) {
    return Optional.ofNullable(snapshot(tenant).viewIds().get(name));
  }

  /** 활성 폼 레이아웃 */
  public Optional<FormDef> form(TenantKey tenant, String table, UUID view) {
    return Optional.ofNullable(snapshot(tenant).forms().get(key(table, view)));
  }

  public Optional<ListDef> list(TenantKey tenant, String table, UUID view) {
    return Optional.ofNullable(snapshot(tenant).lists().get(key(table, view)));
  }

  public Menu menu(TenantKey tenant) {
    return snapshot(tenant).menu();
  }

  public DynamicForm dynamicForm(TenantKey tenant) {
    return snapshot(tenant).dynamic();
  }

  /** 컬럼 JSON → 필드 경로 목록 (형식이 틀린 항목은 건너뜀, 저장 시 검사됨) */
  public List<String> columns(Object raw) {
    JsonNode node = toJson(raw);
    List<String> out = new ArrayList<>();
    if (node != null && node.isArray()) {
      for (JsonNode c : node) {
        JsonNode f = c.get("field");
        if (f != null && f.isString()) {
          out.add(f.asString());
        }
      }
    }
    return out;
  }

  public JsonNode toJson(Object raw) {
    return switch (raw) {
      case null -> null;
      case JsonNode n -> n;
      case String s -> json.readTree(s);
      default -> json.valueToTree(raw);
    };
  }

  static String key(String table, UUID view) {
    return table + "/" + view;
  }

  private Snapshot snapshot(TenantKey tenant) {
    Snapshot cached = cache.get(tenant);
    if (cached != null) {
      return cached;
    }
    long generation = generations.getOrDefault(tenant, 0L);
    RecordContext system = RecordContext.system(tenant);
    Map<String, UUID> viewIds = new HashMap<>();
    for (RecordData r : all(system, VIEW, "ORDERBYname")) {
      viewIds.put((String) r.get("name"), r.sysId());
    }
    Map<String, FormDef> forms = new HashMap<>();
    for (RecordData r : all(system, FORM, "active=true^ORDERBYtable")) {
      forms.put(
          key((String) r.get("table"), (UUID) r.get("view")),
          new FormDef(toJson(r.get("layout")), (UUID) r.get("sys_scope")));
    }
    Map<String, ListDef> lists = new HashMap<>();
    for (RecordData r : all(system, LIST, "ORDERBYtable")) {
      lists.put(
          key((String) r.get("table"), (UUID) r.get("view")),
          new ListDef(
              r.sysId(),
              columns(r.get("columns")),
              (String) r.get("default_order"),
              (Integer) r.get("page_size")));
    }
    Menu menu =
        new Menu(
            all(system, APPLICATION, "ORDERBYorder^ORDERBYtitle"),
            all(system, MODULE, "ORDERBYorder^ORDERBYtitle"));
    Map<UUID, List<RecordData>> actions = new HashMap<>();
    for (RecordData r : all(system, POLICY_ACTION, "ORDERBYfield")) {
      actions.computeIfAbsent((UUID) r.get("ui_policy"), k -> new ArrayList<>()).add(r);
    }
    actions.replaceAll((k, v) -> List.copyOf(v));
    DynamicForm dynamic =
        new DynamicForm(
            byTable(all(system, POLICY, "active=true^ORDERBYorder^ORDERBYshort_description")),
            Map.copyOf(actions),
            byTable(all(system, CLIENT_SCRIPT, "active=true^ORDERBYorder^ORDERBYname")),
            all(system, UI_SCRIPT, "active=true^global=true^ORDERBYname"));
    Snapshot snapshot =
        new Snapshot(Map.copyOf(viewIds), Map.copyOf(forms), Map.copyOf(lists), menu, dynamic);
    cache.put(tenant, snapshot);
    // 읽는 동안 무효화가 지나갔으면 옛 값을 넣은 것일 수 있다 (put 뒤에 확인해야 경합이 닫힌다)
    if (generations.getOrDefault(tenant, 0L) != generation) {
      cache.remove(tenant, snapshot);
    }
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      // 롤백될 수 있는 트랜잭션 안에서 읽은 값은 커밋되지 않으면 버린다
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              if (status != STATUS_COMMITTED) {
                cache.remove(tenant, snapshot);
              }
            }
          });
    }
    return snapshot;
  }

  private static Map<String, List<RecordData>> byTable(List<RecordData> rows) {
    Map<String, List<RecordData>> out = new HashMap<>();
    for (RecordData r : rows) {
      out.computeIfAbsent((String) r.get("table"), k -> new ArrayList<>()).add(r);
    }
    out.replaceAll((k, v) -> List.copyOf(v));
    return Map.copyOf(out);
  }

  private List<RecordData> all(RecordContext ctx, String table, String query) {
    List<RecordData> out = new ArrayList<>();
    for (int offset = 0; ; offset += PAGE) {
      List<RecordData> page =
          records
              .getObject()
              .query(ctx, table, EncodedQuery.parse(query), PAGE, offset, DisplayMode.FALSE)
              .rows();
      out.addAll(page);
      if (page.size() < PAGE) {
        return List.copyOf(out);
      }
    }
  }
}
