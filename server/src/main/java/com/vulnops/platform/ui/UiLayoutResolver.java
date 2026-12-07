package com.vulnops.platform.ui;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 뷰·폼 레이아웃·리스트 컬럼 해석 (P-08 §5.1, P-09 §7.2). 권한 필터는 호출자(번들 서비스)가 적용한다. */
@Service
public class UiLayoutResolver {

  public static final String DEFAULT_ORDER = "ORDERBYDESCsys_updated_on";
  public static final int DEFAULT_PAGE_SIZE = 20;
  public static final int MAX_PAGE_SIZE = 100;
  static final int AUTO_LIST_COLUMNS = 6;
  static final String AUTO = "auto";

  /** 자동 폼에서 맨 끝에 읽기전용으로 두는 표준 컬럼 */
  static final List<String> AUTO_FORM_TRAILER =
      List.of("sys_created_on", "sys_created_by", "sys_updated_on", "sys_updated_by");

  private static final Set<String> AUTO_FORM_EXCLUDED = Set.of("collection");
  private static final Set<String> AUTO_LIST_EXCLUDED_TYPES =
      Set.of(
          "script",
          "json",
          "html",
          "translated_html",
          "journal",
          "password",
          "password2",
          "collection");

  public record ViewRef(String name, UUID sysId) {}

  /**
   * @param resolvedFrom {@code table/view} 또는 {@code auto}
   * @param scope 레이아웃 레코드의 스코프 (섹션 제목 번역용, P-19 §12.2). auto면 null
   */
  public record FormLayout(String view, String resolvedFrom, JsonNode layout, UUID scope) {}

  /**
   * @param source {@code user} / {@code table/view} / {@code auto}
   */
  public record ListLayout(
      ViewRef view,
      List<String> columns,
      String defaultOrder,
      int pageSize,
      boolean personalized,
      String source) {}

  private final UiMetadataCache cache;
  private final RecordService records;
  private final JsonMapper json;

  public UiLayoutResolver(UiMetadataCache cache, RecordService records, JsonMapper json) {
    this.cache = cache;
    this.records = records;
    this.json = json;
  }

  /** 뷰 이름 → 존재하는 뷰 (빈 값·없는 뷰 = default) */
  public ViewRef view(TenantKey tenant, String name) {
    String n = name == null || name.isBlank() ? UiMetadataCache.DEFAULT_VIEW : name;
    Optional<UUID> id = cache.viewId(tenant, n);
    if (id.isPresent()) {
      return new ViewRef(n, id.get());
    }
    return new ViewRef(
        UiMetadataCache.DEFAULT_VIEW,
        cache.viewId(tenant, UiMetadataCache.DEFAULT_VIEW).orElse(null));
  }

  // ---------------------------------------------------------------- 폼

  public FormLayout form(TenantKey tenant, TableMeta table, String viewName) {
    ViewRef view = view(tenant, viewName);
    UUID defaultView = cache.viewId(tenant, UiMetadataCache.DEFAULT_VIEW).orElse(null);
    for (String t : table.hierarchy().reversed()) {
      for (UUID v : candidates(view.sysId(), defaultView)) {
        Optional<UiMetadataCache.FormDef> form = cache.form(tenant, t, v);
        if (form.isPresent()) {
          String used = v.equals(view.sysId()) ? view.name() : UiMetadataCache.DEFAULT_VIEW;
          return new FormLayout(
              view.name(), t + "/" + used, form.get().layout(), form.get().scope());
        }
      }
    }
    return new FormLayout(view.name(), AUTO, autoForm(table), null);
  }

  /** 자동 레이아웃 (P-08 §5.1-3): 섹션 1개·2열 + 표준 시간·작성자 1열 */
  JsonNode autoForm(TableMeta table) {
    ObjectNode root = json.createObjectNode();
    root.put("version", 1);
    ArrayNode sections = root.putArray("sections");
    ObjectNode main = sections.addObject();
    main.put("id", "main");
    main.putNull("title");
    main.put("columns", 2);
    ArrayNode elements = main.putArray("elements");
    table.allFields().stream()
        .filter(FieldMeta::active)
        .filter(f -> !f.element().startsWith("sys_"))
        .filter(f -> !AUTO_FORM_EXCLUDED.contains(f.internalType()))
        .map(FieldMeta::element)
        .sorted()
        .forEach(e -> elements.addObject().put("field", e));
    ObjectNode sys = sections.addObject();
    sys.put("id", "sys_info");
    sys.putNull("title");
    sys.put("columns", 1);
    ArrayNode sysElements = sys.putArray("elements");
    for (String e : AUTO_FORM_TRAILER) {
      if (table.activeField(e).isPresent()) {
        sysElements.addObject().put("field", e);
      }
    }
    root.putArray("related_lists");
    return root;
  }

  /** 레이아웃의 필드 이름 (순서대로) */
  public static List<String> layoutFields(JsonNode layout) {
    List<String> out = new ArrayList<>();
    JsonNode sections = layout == null ? null : layout.get("sections");
    if (sections != null && sections.isArray()) {
      for (JsonNode s : sections) {
        JsonNode elements = s.get("elements");
        if (elements != null && elements.isArray()) {
          for (JsonNode el : elements) {
            JsonNode f = el.get("field");
            if (f != null && f.isString()) {
              out.add(f.asString());
            }
          }
        }
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- 리스트

  /**
   * @param user null이면 개인 설정을 보지 않는다 (Table API {@code view}, P-08 §5.3)
   */
  public ListLayout list(TenantKey tenant, TableMeta table, String viewName, UUID user) {
    ViewRef view = view(tenant, viewName);
    Optional<RecordData> personal =
        user == null ? Optional.empty() : personal(tenant, table, view, user);
    List<String> personalColumns =
        personal.map(p -> cache.columns(p.get("columns"))).filter(c -> !c.isEmpty()).orElse(null);
    Integer personalPageSize = personal.map(p -> (Integer) p.get("page_size")).orElse(null);

    UiMetadataCache.ListDef def = null;
    String source = AUTO;
    UUID defaultView = cache.viewId(tenant, UiMetadataCache.DEFAULT_VIEW).orElse(null);
    search:
    for (String t : table.hierarchy().reversed()) {
      for (UUID v : candidates(view.sysId(), defaultView)) {
        Optional<UiMetadataCache.ListDef> found = cache.list(tenant, t, v);
        if (found.isPresent()) {
          def = found.get();
          source = t + "/" + (v.equals(view.sysId()) ? view.name() : UiMetadataCache.DEFAULT_VIEW);
          break search;
        }
      }
    }
    List<String> columns =
        personalColumns != null
            ? personalColumns
            : def != null && !def.columns().isEmpty() ? def.columns() : autoColumns(table);
    if (personalColumns != null) {
      source = "user";
    }
    String order =
        def != null && def.defaultOrder() != null && !def.defaultOrder().isBlank()
            ? def.defaultOrder()
            : DEFAULT_ORDER;
    int pageSize =
        clampPageSize(
            personalPageSize != null
                ? personalPageSize
                : def != null && def.pageSize() != null ? def.pageSize() : DEFAULT_PAGE_SIZE);
    return new ListLayout(view, columns, order, pageSize, personal.isPresent(), source);
  }

  /** 자동 컬럼 (P-09 §7.2-5): 표시 필드 + 딕셔너리 순 활성 필드, 최대 6개 + sys_updated_on */
  List<String> autoColumns(TableMeta table) {
    List<String> out = new ArrayList<>();
    table.displayField().ifPresent(f -> out.add(f.element()));
    table.allFields().stream()
        .filter(FieldMeta::active)
        .filter(f -> f.type().hasColumn())
        .filter(f -> !f.isSystem() && !f.element().startsWith("sys_"))
        .filter(f -> !AUTO_LIST_EXCLUDED_TYPES.contains(f.internalType()))
        .filter(f -> !f.type().isSecret())
        .map(FieldMeta::element)
        .filter(e -> !out.contains(e))
        .limit(Math.max(0, AUTO_LIST_COLUMNS - out.size()))
        .forEach(out::add);
    if (table.activeField("sys_updated_on").isPresent()) {
      out.add("sys_updated_on");
    }
    return out;
  }

  private Optional<RecordData> personal(
      TenantKey tenant, TableMeta table, ViewRef view, UUID user) {
    if (view.sysId() == null) {
      return Optional.empty();
    }
    EncodedQuery q =
        EncodedQuery.parse("user=" + user + "^table=" + table.name() + "^view=" + view.sysId());
    return records
        .query(
            RecordContext.system(tenant), UserDataWriteHook.LIST_USER, q, 1, 0, DisplayMode.FALSE)
        .rows()
        .stream()
        .findFirst();
  }

  static int clampPageSize(int size) {
    return Math.max(1, Math.min(MAX_PAGE_SIZE, size));
  }

  private static List<UUID> candidates(UUID view, UUID defaultView) {
    List<UUID> out = new ArrayList<>();
    if (view != null) {
      out.add(view);
    }
    if (defaultView != null && !defaultView.equals(view)) {
      out.add(defaultView);
    }
    return out;
  }
}
