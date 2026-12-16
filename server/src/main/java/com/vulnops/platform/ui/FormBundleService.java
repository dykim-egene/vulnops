package com.vulnops.platform.ui;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.platform.approval.ApprovalService;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.AccessEvaluator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.sla.SlaDisplay;
import com.vulnops.platform.workflow.WorkflowProgress;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 폼 번들 API (P-08 §5.2). 메타데이터는 system 컨텍스트로 읽고, 권한 정보는 요청 사용자로 평가한다 (캐시하지 않음). 레코드 값은 Table API로 따로
 * 읽는다.
 */
@Service
public class FormBundleService {

  /** 폼에 렌더링하지 않는 타입 */
  static final Set<String> HIDDEN_TYPES = Set.of("collection");

  /**
   * @param table 필드를 정의한 테이블 (상속받은 필드면 부모). 번역 레코드는 이 이름으로 저장한다 (P-19 §7)
   */
  public record FieldInfo(
      String table,
      String label,
      String type,
      boolean mandatory,
      @JsonProperty("read_only") boolean readOnly,
      @JsonProperty("max_length") Integer maxLength,
      List<ChoiceLoader.Choice> choices,
      String reference,
      @JsonProperty("reference_display") String referenceDisplay,
      Map<String, String> attributes,
      @JsonProperty("default_value") String defaultValue,
      @JsonProperty("auto_number") boolean autoNumber,
      @JsonProperty("can_read") boolean canRead,
      @JsonProperty("can_write") boolean canWrite) {}

  public record Permissions(boolean create, boolean write, boolean delete) {}

  public record RelatedList(String table, String field, String label, String view) {}

  /**
   * @param approval 결재 탭 (P-23 §7: 양식이 있는 테이블이거나 결재 문서가 있는 레코드)
   * @param approvalLines 결재선 편집 패널 (P-23 §7: 결재 양식 레코드)
   * @param workflow 진행 표시줄·작업 버튼·진행 기록 탭 (P-13 §12: 게시된 워크플로우가 있는 테이블이거나 실행이 있는 레코드)
   * @param sla SLA 영역 (P-16 §9: SLA 정의가 있는 테이블)
   */
  public record Tabs(
      boolean history,
      boolean versions,
      boolean approval,
      boolean approvalLines,
      boolean workflow,
      boolean sla) {}

  /** P-08 §7: 액션 값은 {@code true}/{@code false}/{@code leave} */
  public record PolicyAction(
      String field, String visible, String mandatory, @JsonProperty("read_only") String readOnly) {}

  public record UiPolicy(
      @JsonProperty("sys_id") UUID sysId,
      String table,
      @JsonProperty("short_description") String shortDescription,
      String conditions,
      @JsonProperty("on_load") boolean onLoad,
      @JsonProperty("reverse_if_false") boolean reverseIfFalse,
      int order,
      List<PolicyAction> actions) {}

  /**
   * @param messages 스크립트의 Messages 필드에 적힌 키 → 사용자 언어 문구 (P-19 §4)
   */
  public record ClientScript(
      @JsonProperty("sys_id") UUID sysId,
      String name,
      String type,
      String field,
      int order,
      String script,
      Map<String, String> messages) {}

  public record UiScript(@JsonProperty("sys_id") UUID sysId, String name, String script) {}

  public record FormBundle(
      String table,
      String label,
      String view,
      @JsonProperty("resolved_from") String resolvedFrom,
      @JsonProperty("display_field") String displayField,
      JsonNode layout,
      Map<String, FieldInfo> fields,
      Permissions permissions,
      @JsonProperty("related_lists") List<RelatedList> relatedLists,
      Tabs tabs,
      @JsonProperty("ui_policies") List<UiPolicy> uiPolicies,
      @JsonProperty("client_scripts") List<ClientScript> clientScripts,
      @JsonProperty("ui_scripts") List<UiScript> uiScripts) {}

  private final RecordService records;
  private final DictionaryService dictionary;
  private final AccessEvaluator access;
  private final UiLayoutResolver layouts;
  private final ChoiceLoader choices;
  private final UiMetadataCache cache;
  private final TranslationService translations;

  private final ApprovalService approvals;
  private final WorkflowProgress workflows;
  private final SlaDisplay sla;

  public FormBundleService(
      RecordService records,
      DictionaryService dictionary,
      AccessEvaluator access,
      UiLayoutResolver layouts,
      ChoiceLoader choices,
      UiMetadataCache cache,
      TranslationService translations,
      ApprovalService approvals,
      WorkflowProgress workflows,
      SlaDisplay sla) {
    this.sla = sla;
    this.approvals = approvals;
    this.workflows = workflows;
    this.translations = translations;
    this.cache = cache;
    this.records = records;
    this.dictionary = dictionary;
    this.access = access;
    this.layouts = layouts;
    this.choices = choices;
  }

  /**
   * @param sourceLayout true면 레이아웃 안의 문구를 번역하지 않는다. 폼 디자이너가 번역문을 원문으로 저장하지 않도록 쓴다 (P-19 §12.3)
   */
  public FormBundle bundle(
      RecordContext ctx, String tableName, String viewName, UUID sysId, boolean sourceLayout) {
    TableMeta table = records.table(ctx, tableName);
    Map<String, TableMeta> all = dictionary.tables(ctx.tenant());
    if (access.readFilter(ctx, table).kind() == AccessEvaluator.ReadFilter.Kind.NONE) {
      throw RecordErrors.forbidden();
    }
    RecordData subject;
    boolean existing = sysId != null;
    if (existing) {
      // 사용자가 읽을 수 있는 레코드만 (없거나 거부면 404), 권한 판정은 전체 값으로
      records
          .get(ctx, table.name(), sysId, DisplayMode.FALSE)
          .orElseThrow(RecordErrors::recordNotFound);
      subject =
          records
              .get(RecordContext.system(ctx.tenant()), table.name(), sysId, DisplayMode.FALSE)
              .orElseThrow(RecordErrors::recordNotFound);
    } else {
      subject = defaults(table);
    }

    List<FieldMeta> candidates =
        table.allFields().stream()
            .filter(FieldMeta::active)
            .filter(f -> !HIDDEN_TYPES.contains(f.internalType()))
            .toList();
    List<String> elements = candidates.stream().map(FieldMeta::element).toList();
    Set<String> unreadable =
        new HashSet<>(access.checkFields(ctx, table, Operation.READ, subject, elements));
    Set<String> unwritable =
        new HashSet<>(
            access.checkFields(
                ctx, table, existing ? Operation.WRITE : Operation.CREATE, subject, elements));

    Map<String, FieldInfo> fields = new LinkedHashMap<>();
    for (FieldMeta f : candidates) {
      if (unreadable.contains(f.element())) {
        continue;
      }
      boolean canWrite = !unwritable.contains(f.element()) && !f.isSystem();
      TableMeta target = f.isReference() ? all.get(f.reference()) : null;
      fields.put(
          f.element(),
          new FieldInfo(
              f.table(),
              translations.fieldLabel(ctx, table, f),
              f.internalType(),
              f.mandatory(),
              f.readOnly() || !canWrite,
              f.maxLength(),
              f.isChoice() ? choices.choices(ctx, f) : null,
              f.isReference() ? f.reference() : null,
              target == null ? null : target.displayField().map(FieldMeta::element).orElse(null),
              f.attributes(),
              staticDefault(f.defaultValue()),
              "number".equals(f.element()) && table.numberPrefix() != null,
              true,
              canWrite));
    }

    UiLayoutResolver.FormLayout resolved = layouts.form(ctx.tenant(), table, viewName);
    JsonNode layout = visibleLayout(ctx, resolved, fields.keySet(), all, sourceLayout);
    boolean create =
        access.checkRecord(ctx, table, Operation.CREATE, existing ? defaults(table) : subject);
    Permissions permissions =
        new Permissions(
            create,
            existing && access.checkRecord(ctx, table, Operation.WRITE, subject),
            existing && access.checkRecord(ctx, table, Operation.DELETE, subject));
    Tabs tabs =
        new Tabs(
            existing && !table.noAudit(),
            existing && table.updateSynch() && (ctx.system() || ctx.hasRole("admin")),
            existing && sysId != null && approvals.showTab(ctx, table, sysId),
            existing && ApprovalService.TEMPLATE.equals(table.name()),
            existing && sysId != null && workflows.show(ctx, table, sysId),
            existing && sysId != null && sla.applies(ctx, table));
    return new FormBundle(
        table.name(),
        translations.tableLabel(ctx, table),
        resolved.view(),
        resolved.resolvedFrom(),
        table.displayField().map(FieldMeta::element).orElse(null),
        layout,
        fields,
        permissions,
        relatedLists(layout),
        tabs,
        policies(ctx, table, all, resolved.view(), fields.keySet()),
        clientScripts(ctx, table, all, resolved.view()),
        cache.dynamicForm(ctx.tenant()).uiScripts().stream()
            .map(r -> new UiScript(r.sysId(), (String) r.get("name"), str(r.get("script"))))
            .toList());
  }

  /**
   * P-08 §5.2: 이 테이블 것 + {@code inherit=true}인 조상 테이블 것, view가 비었거나 일치하는 것만, order 오름차순(같으면 가까운 테이블
   * 먼저). 액션은 사용자가 볼 수 있는 필드만.
   */
  private List<UiPolicy> policies(
      RecordContext ctx,
      TableMeta table,
      Map<String, TableMeta> all,
      String view,
      Set<String> visible) {
    UiMetadataCache.DynamicForm dyn = cache.dynamicForm(ctx.tenant());
    List<UiPolicy> out = new ArrayList<>();
    for (RecordData r : applicable(dyn.policies(), ctx, table, all, view)) {
      List<PolicyAction> actions =
          dyn.policyActions().getOrDefault(r.sysId(), List.of()).stream()
              .filter(a -> visible.contains((String) a.get("field")))
              .map(a ->
                  new PolicyAction(
                      (String) a.get("field"),
                      (String) a.get("visible"),
                      (String) a.get("mandatory"),
                      (String) a.get("read_only")))
              .toList();
      out.add(
          new UiPolicy(
              r.sysId(),
              (String) r.get("table"),
              (String) r.get("short_description"),
              str(r.get("conditions")),
              Boolean.TRUE.equals(r.get("on_load")),
              Boolean.TRUE.equals(r.get("reverse_if_false")),
              order(r),
              actions));
    }
    return out;
  }

  private List<ClientScript> clientScripts(
      RecordContext ctx, TableMeta table, Map<String, TableMeta> all, String view) {
    return applicable(cache.dynamicForm(ctx.tenant()).clientScripts(), ctx, table, all, view)
        .stream()
        .map(r ->
            new ClientScript(
                r.sysId(),
                (String) r.get("name"),
                (String) r.get("type"),
                (String) r.get("field"),
                order(r),
                str(r.get("script")),
                translations.messages(
                    ctx, (UUID) r.get("sys_scope"), messageKeys(str(r.get("messages"))))))
        .toList();
  }

  /** 한 줄에 키 하나. 빈 줄과 앞뒤 공백은 무시한다 */
  private static Set<String> messageKeys(String value) {
    return value == null
        ? Set.of()
        : value
            .lines()
            .map(String::strip)
            .filter(k -> !k.isEmpty())
            .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  private List<RecordData> applicable(
      Map<String, List<RecordData>> byTable,
      RecordContext ctx,
      TableMeta table,
      Map<String, TableMeta> all,
      String view) {
    UUID viewId = cache.viewId(ctx.tenant(), view).orElse(null);
    List<RecordData> out = new ArrayList<>();
    int depth = 0;
    Map<UUID, Integer> depths = new HashMap<>();
    Set<String> seen = new HashSet<>();
    for (TableMeta t = table; t != null && seen.add(t.name()); t = parent(t, all), depth++) {
      for (RecordData r : byTable.getOrDefault(t.name(), List.of())) {
        boolean inherited = depth > 0;
        Object v = r.get("view");
        if ((inherited && !Boolean.TRUE.equals(r.get("inherit")))
            || (v != null && !v.equals(viewId))) {
          continue;
        }
        out.add(r);
        depths.put(r.sysId(), depth);
      }
    }
    out.sort(
        Comparator.comparingInt(FormBundleService::order)
            .thenComparingInt(r -> depths.get(r.sysId())));
    return out;
  }

  private static TableMeta parent(TableMeta t, Map<String, TableMeta> all) {
    return t.superClass() == null ? null : all.get(t.superClass());
  }

  private static int order(RecordData r) {
    return r.get("order") instanceof Integer i ? i : 100;
  }

  private static String str(Object v) {
    return v == null ? null : v.toString();
  }

  /** 읽을 수 없는·삭제된 필드와 볼 수 없는 관련 목록을 빼고 문구를 번역한 레이아웃 사본 */
  private JsonNode visibleLayout(
      RecordContext ctx,
      UiLayoutResolver.FormLayout source,
      Set<String> visible,
      Map<String, TableMeta> all,
      boolean sourceLayout) {
    ObjectNode copy = (ObjectNode) source.layout().deepCopy();
    JsonNode sections = copy.get("sections");
    if (sections != null && sections.isArray()) {
      for (JsonNode s : sections) {
        if (!sourceLayout && s instanceof ObjectNode o && o.path("title").isString()) {
          o.put("title", translations.text(ctx, source.scope(), o.get("title").asString()));
        }
        JsonNode elements = s.get("elements");
        if (elements instanceof ArrayNode arr) {
          for (int i = arr.size() - 1; i >= 0; i--) {
            JsonNode f = arr.get(i).get("field");
            if (f != null && (!f.isString() || !visible.contains(f.asString()))) {
              arr.remove(i);
            } else if (!sourceLayout
                && arr.get(i) instanceof ObjectNode el
                && el.path("text").isString()) {
              el.put("text", translations.text(ctx, source.scope(), el.get("text").asString()));
            }
          }
        }
      }
    }
    ArrayNode related = copy.withArray("related_lists");
    for (int i = related.size() - 1; i >= 0; i--) {
      JsonNode rl = related.get(i);
      TableMeta target = all.get(rl.path("table").asString(""));
      String field = rl.path("field").asString("");
      boolean ok =
          target != null
              && target.activeField(field).filter(FieldMeta::isReference).isPresent()
              && access.readFilter(ctx, target).kind() != AccessEvaluator.ReadFilter.Kind.NONE
              && access.canQueryField(ctx, target, field);
      if (!ok) {
        related.remove(i);
      } else if (rl instanceof ObjectNode o) {
        if (!o.hasNonNull("label") || o.get("label").asString("").isEmpty()) {
          o.put("label", sourceLayout ? target.label() : translations.tableLabel(ctx, target));
        } else if (!sourceLayout) {
          o.put("label", translations.text(ctx, source.scope(), o.get("label").asString("")));
        }
        if (!o.has("view")) {
          o.put("view", "");
        }
      }
    }
    return copy;
  }

  private static List<RelatedList> relatedLists(JsonNode layout) {
    List<RelatedList> out = new ArrayList<>();
    for (JsonNode rl : layout.withArray("related_lists")) {
      out.add(
          new RelatedList(
              rl.path("table").asString(""),
              rl.path("field").asString(""),
              rl.path("label").asString(""),
              rl.path("view").asString("")));
    }
    return out;
  }

  /**
   * 새 레코드 기본값 (정적 값만, {@code javascript:}는 서버가 insert 시 계산). create ACL 판단 대상으로 리스트 번들도 같은 값을 쓴다.
   */
  static RecordData defaults(TableMeta table) {
    Map<String, Object> values = new LinkedHashMap<>();
    for (FieldMeta f : table.allFields()) {
      String d = staticDefault(f.defaultValue());
      if (f.active() && d != null) {
        values.put(f.element(), d);
      }
    }
    return new RecordData(table.name(), values);
  }

  private static String staticDefault(String value) {
    return value == null || value.startsWith("javascript:") ? null : value;
  }
}
