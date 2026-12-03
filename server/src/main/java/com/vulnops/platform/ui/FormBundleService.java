package com.vulnops.platform.ui;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.AccessEvaluator;
import com.vulnops.platform.record.pipeline.Operation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
  static final Set<String> HIDDEN_TYPES = Set.of("collection", "password2");

  public record FieldInfo(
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

  public record Tabs(boolean history, boolean versions) {}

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
      @JsonProperty("ui_policies") List<Object> uiPolicies,
      @JsonProperty("client_scripts") List<Object> clientScripts,
      @JsonProperty("ui_scripts") List<Object> uiScripts) {}

  private final RecordService records;
  private final DictionaryService dictionary;
  private final AccessEvaluator access;
  private final UiLayoutResolver layouts;
  private final ChoiceLoader choices;

  public FormBundleService(
      RecordService records,
      DictionaryService dictionary,
      AccessEvaluator access,
      UiLayoutResolver layouts,
      ChoiceLoader choices) {
    this.records = records;
    this.dictionary = dictionary;
    this.access = access;
    this.layouts = layouts;
    this.choices = choices;
  }

  public FormBundle bundle(RecordContext ctx, String tableName, String viewName, UUID sysId) {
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
              f.label(),
              f.internalType(),
              f.mandatory(),
              f.readOnly() || !canWrite,
              f.maxLength(),
              f.isChoice() ? choices.choices(ctx.tenant(), f) : null,
              f.isReference() ? f.reference() : null,
              target == null ? null : target.displayField().map(FieldMeta::element).orElse(null),
              f.attributes(),
              staticDefault(f.defaultValue()),
              "number".equals(f.element()) && table.numberPrefix() != null,
              true,
              canWrite));
    }

    UiLayoutResolver.FormLayout resolved = layouts.form(ctx.tenant(), table, viewName);
    JsonNode layout = visibleLayout(ctx, resolved.layout(), fields.keySet(), table, all);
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
            existing && table.updateSynch() && (ctx.system() || ctx.hasRole("admin")));
    return new FormBundle(
        table.name(),
        table.label(),
        resolved.view(),
        resolved.resolvedFrom(),
        table.displayField().map(FieldMeta::element).orElse(null),
        layout,
        fields,
        permissions,
        relatedLists(layout),
        tabs,
        List.of(),
        List.of(),
        List.of());
  }

  /** 읽을 수 없는·삭제된 필드와 볼 수 없는 관련 목록을 뺀 레이아웃 사본 */
  private JsonNode visibleLayout(
      RecordContext ctx,
      JsonNode source,
      Set<String> visible,
      TableMeta table,
      Map<String, TableMeta> all) {
    ObjectNode copy = (ObjectNode) source.deepCopy();
    JsonNode sections = copy.get("sections");
    if (sections != null && sections.isArray()) {
      for (JsonNode s : sections) {
        JsonNode elements = s.get("elements");
        if (elements instanceof ArrayNode arr) {
          for (int i = arr.size() - 1; i >= 0; i--) {
            JsonNode f = arr.get(i).get("field");
            if (f != null && (!f.isString() || !visible.contains(f.asString()))) {
              arr.remove(i);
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
          o.put("label", target.label());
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
