package com.vulnops.platform.ui;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.FieldPaths;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.AccessEvaluator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.sla.SlaDisplay;
import com.vulnops.platform.workflow.WorkflowProgress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** 리스트 번들 API (P-09 §7.3). 컬럼 해석은 {@link UiLayoutResolver}, 권한은 요청 사용자로 평가한다. */
@Service
public class ListBundleService {

  /** 정렬·필터에 쓰지 않는 타입 */
  static final Set<String> UNSORTABLE =
      Set.of("json", "script", "html", "translated_html", "journal", "conditions");

  /** 목록의 현재 단계 컬럼 (P-13 §5): 딕셔너리 필드가 아닌 가상 컬럼. 값은 화면이 워크플로우 API로 따로 묻는다 */
  public static final String WORKFLOW_STAGE = "$workflow_stage";

  /** SLA 컬럼 (P-16 §9): 가장 급한 측정. 필드가 아니라 화면이 SLA API로 따로 묻는다 */
  public static final String SLA = "$sla";

  /** 딕셔너리 필드가 아닌 컬럼인지 */
  static boolean isComputed(String path) {
    return WORKFLOW_STAGE.equals(path) || SLA.equals(path);
  }

  public record Column(
      String field, String label, String type, String reference, boolean sortable) {}

  public record FilterField(
      String field,
      String label,
      String type,
      List<ChoiceLoader.Choice> choices,
      String reference,
      @JsonProperty("reference_display") String referenceDisplay) {}

  public record Permissions(boolean create, boolean delete) {}

  public record ListBundle(
      String table,
      String label,
      String view,
      @JsonProperty("view_sys_id") String viewSysId,
      @JsonProperty("display_field") String displayField,
      List<Column> columns,
      @JsonProperty("available_fields") List<Column> availableFields,
      @JsonProperty("default_order") String defaultOrder,
      @JsonProperty("page_size") int pageSize,
      boolean personalized,
      Permissions permissions,
      @JsonProperty("filter_fields") List<FilterField> filterFields) {}

  private final RecordService records;
  private final DictionaryService dictionary;
  private final AccessEvaluator access;
  private final UiLayoutResolver layouts;
  private final ChoiceLoader choices;
  private final TranslationService translations;
  private final WorkflowProgress workflows;
  private final SlaDisplay sla;

  public ListBundleService(
      RecordService records,
      DictionaryService dictionary,
      AccessEvaluator access,
      UiLayoutResolver layouts,
      ChoiceLoader choices,
      TranslationService translations,
      WorkflowProgress workflows,
      SlaDisplay sla) {
    this.sla = sla;
    this.translations = translations;
    this.workflows = workflows;
    this.records = records;
    this.dictionary = dictionary;
    this.access = access;
    this.layouts = layouts;
    this.choices = choices;
  }

  public ListBundle bundle(RecordContext ctx, String tableName, String viewName) {
    TableMeta table = records.table(ctx, tableName);
    if (access.readFilter(ctx, table).kind() == AccessEvaluator.ReadFilter.Kind.NONE) {
      throw RecordErrors.forbidden();
    }
    Map<String, TableMeta> all = dictionary.tables(ctx.tenant());
    UiLayoutResolver.ListLayout layout =
        layouts.list(ctx.tenant(), table, viewName, ctx.userSysId());
    List<Column> columns = new ArrayList<>();
    for (String path : layout.columns().stream().distinct().toList()) {
      if (WORKFLOW_STAGE.equals(path)) {
        columns.add(stageColumn(ctx));
      } else if (SLA.equals(path)) {
        columns.add(slaColumn(ctx));
      } else if (visible(ctx, table, path, all)) {
        column(ctx, table, path, all).ifPresent(columns::add);
      }
    }
    List<Column> available = new ArrayList<>();
    if (workflows.hasStages(ctx, table)) {
      available.add(stageColumn(ctx));
    }
    if (sla.applies(ctx, table)) {
      available.add(slaColumn(ctx));
    }
    List<FilterField> filters = new ArrayList<>();
    for (FieldMeta f : table.allFields()) {
      if (!f.active()
          || !f.type().hasColumn()
          || f.type().isSecret()
          || FormBundleService.HIDDEN_TYPES.contains(f.internalType())
          || !access.canQueryField(ctx, table, f.element())) {
        continue;
      }
      column(ctx, table, f.element(), all).ifPresent(available::add);
      if (!UNSORTABLE.contains(f.internalType())) {
        filters.add(
            new FilterField(
                f.element(),
                translations.fieldLabel(ctx, table, f),
                f.internalType(),
                f.isChoice() ? choices.choices(ctx, f) : null,
                f.isReference() ? f.reference() : null,
                f.isReference()
                    ? Optional.ofNullable(all.get(f.reference()))
                        .flatMap(TableMeta::displayField)
                        .map(FieldMeta::element)
                        .orElse(null)
                    : null));
      }
    }
    Permissions permissions =
        new Permissions(
            // 폼 번들과 같은 대상(정적 기본값)으로 판단해야 "새로 만들기" 표시가 폼과 어긋나지 않는다
            access.checkRecord(ctx, table, Operation.CREATE, FormBundleService.defaults(table)),
            canDeleteSome(ctx, table));
    return new ListBundle(
        table.name(),
        translations.tableLabel(ctx, table),
        layout.view().name(),
        layout.view().sysId() == null ? null : layout.view().sysId().toString(),
        table.displayField().map(FieldMeta::element).orElse(null),
        columns,
        available,
        queryableOrder(ctx, table, layout.defaultOrder(), all),
        layout.pageSize(),
        layout.personalized(),
        permissions,
        filters);
  }

  /**
   * 기본 정렬 중 이 사용자가 조회 조건에 쓸 수 있는 필드만 남긴다. 그대로 내보내면 클라이언트가 모든 행 요청에 넣고, 레코드 엔진이 읽을 수 없는 필드 정렬을 400으로
   * 막아 리스트 전체가 열리지 않는다 (P-05 §3.4). 다 빠지면 기본 정렬, 그것도 안 되면 정렬 없음.
   */
  private String queryableOrder(
      RecordContext ctx, TableMeta table, String order, Map<String, TableMeta> all) {
    String kept =
        Arrays.stream((order == null ? "" : order).split("\\^"))
            .filter(part -> canSortBy(ctx, table, part, all))
            .collect(Collectors.joining("^"));
    if (!kept.isEmpty()) {
      return kept;
    }
    return canSortBy(ctx, table, UiLayoutResolver.DEFAULT_ORDER, all)
        ? UiLayoutResolver.DEFAULT_ORDER
        : "";
  }

  /**
   * 저장 뒤 비활성화·삭제된 필드도 걸러야 한다 (canQueryField는 모르는 필드를 막지 않는다). 저장 검사({@code
   * UiMetadataWriteHook.orderFields})와 같은 기준 + 이 사용자의 필드 조회 권한.
   */
  private boolean canSortBy(
      RecordContext ctx, TableMeta table, String part, Map<String, TableMeta> all) {
    String path = part.replaceFirst("^ORDERBY(DESC)?", "");
    return !path.isEmpty()
        && FieldPaths.resolve(table, path, all)
            .map(List::getLast)
            .filter(f -> !f.type().isSecret() && !UNSORTABLE.contains(f.internalType()))
            .isPresent()
        && access.canQueryField(ctx, table, path);
  }

  /** Table API {@code view}용 컬럼: 개인 설정 없이 해석, field read 거부 컬럼 제외 */
  public List<String> viewColumns(RecordContext ctx, TableMeta table, String viewName) {
    Map<String, TableMeta> all = dictionary.tables(ctx.tenant());
    return visibleColumns(
        ctx, table, layouts.list(ctx.tenant(), table, viewName, null).columns(), all);
  }

  private List<String> visibleColumns(
      RecordContext ctx, TableMeta table, List<String> paths, Map<String, TableMeta> all) {
    return paths.stream().distinct().filter(p -> visible(ctx, table, p, all)).toList();
  }

  private boolean visible(
      RecordContext ctx, TableMeta table, String path, Map<String, TableMeta> all) {
    return FieldPaths.resolve(table, path, all)
            .filter(chain -> !chain.getLast().type().isSecret())
            .isPresent()
        && access.canQueryField(ctx, table, path);
  }

  private Column slaColumn(RecordContext ctx) {
    return new Column(
        SLA, translations.message(ctx, Msg.of("server.sla.column")), "sla", null, false);
  }

  private Column stageColumn(RecordContext ctx) {
    return new Column(
        WORKFLOW_STAGE,
        translations.message(ctx, Msg.of("server.workflow.stageColumn")),
        "workflow_stage",
        null,
        false);
  }

  private Optional<Column> column(
      RecordContext ctx, TableMeta table, String path, Map<String, TableMeta> all) {
    return FieldPaths.resolve(table, path, all)
        .map(chain -> {
          FieldMeta last = chain.getLast();
          List<String> labels = new ArrayList<>();
          TableMeta owner = table;
          for (FieldMeta f : chain) {
            labels.add(translations.fieldLabel(ctx, owner, f));
            owner = f.isReference() ? all.get(f.reference()) : null;
          }
          String label = String.join(" > ", labels);
          return new Column(
              path,
              label,
              last.internalType(),
              last.isReference() ? last.reference() : null,
              !UNSORTABLE.contains(last.internalType()));
        });
  }

  /** 삭제 권한 표시 (빈 레코드 기준). 조건부 규칙은 여기서 거부로 보이고, 실제 판단은 서버가 건별로 한다 */
  private boolean canDeleteSome(RecordContext ctx, TableMeta table) {
    return access.checkRecord(
        ctx, table, Operation.DELETE, new RecordData(table.name(), new LinkedHashMap<>()));
  }
}
