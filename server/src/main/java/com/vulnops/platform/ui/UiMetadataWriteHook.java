package com.vulnops.platform.ui;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.FieldPaths;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordValidator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * UI 메타데이터 저장 검사 (P-08 §4·§5, P-09 §3·§7.1): 뷰 이름, 폼 레이아웃, 리스트 컬럼, 메뉴 모듈 대상. 오류는 400 {@code
 * errors[].field}.
 */
@Component
public class UiMetadataWriteHook implements SchemaWriteHook {

  static final int MAX_COLUMNS = 20;
  private static final Pattern ORDER =
      Pattern.compile("^ORDERBY(DESC)?[a-z][a-z0-9_.]*(\\^ORDERBY(DESC)?[a-z][a-z0-9_.]*)*$");
  private static final Set<String> TABLES =
      Set.of(
          UiMetadataCache.VIEW,
          UiMetadataCache.FORM,
          UiMetadataCache.LIST,
          UiMetadataCache.MODULE,
          UserDataWriteHook.LIST_USER);

  private final DictionaryService dictionary;
  private final UiMetadataCache cache;

  public UiMetadataWriteHook(DictionaryService dictionary, UiMetadataCache cache) {
    this.dictionary = dictionary;
    this.cache = cache;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData r = e.current();
    Map<String, TableMeta> all = dictionary.tables(e.ctx().tenant());
    List<FieldError> errors = new ArrayList<>();
    switch (e.table().name()) {
      case UiMetadataCache.VIEW -> {
        String name = (String) r.get("name");
        if (name == null || !FormLayoutValidator.VIEW_NAME.matcher(name).matches()) {
          errors.add(new FieldError("name", Msg.of("server.ui.viewName")));
        }
      }
      case UiMetadataCache.FORM -> {
        TableMeta table = table(r, all, errors);
        if (table != null && touched(e, "layout", "table")) {
          JsonNode layout = json(r.get("layout"), "layout", errors);
          if (layout != null) {
            FormLayoutValidator.validate(layout, table, all)
                .forEach(m -> errors.add(new FieldError("layout", m)));
          }
        }
      }
      case UiMetadataCache.LIST, UserDataWriteHook.LIST_USER -> {
        TableMeta table = table(r, all, errors);
        if (table != null && r.get("columns") != null && touched(e, "columns", "table")) {
          JsonNode columns = json(r.get("columns"), "columns", errors);
          if (columns != null) {
            columns(columns, table, all, errors);
          }
        }
        Object pageSize = r.get("page_size");
        if (pageSize instanceof Integer size
            && (size < 1 || size > UiLayoutResolver.MAX_PAGE_SIZE)) {
          errors.add(
              new FieldError(
                  "page_size", Msg.of("server.ui.pageSize", UiLayoutResolver.MAX_PAGE_SIZE)));
        }
        Object order = r.get("default_order");
        if (order instanceof String o && !o.isBlank() && touched(e, "default_order", "table")) {
          if (!ORDER.matcher(o).matches()) {
            errors.add(new FieldError("default_order", Msg.of("server.ui.order.format")));
          } else if (table != null) {
            orderFields(o, table, all, errors);
          }
        }
      }
      case UiMetadataCache.MODULE -> {
        if (touched(e, "link_type", "name", "query")) {
          module(r, all, errors);
        }
      }
      default -> {}
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  /**
   * insert이거나 update에서 이 필드들이 바뀌었을 때만 검사한다. 저장 뒤 비활성화된 필드가 남은 레이아웃은 조회 시 빠지고, 다른 값만 바꾸는 수정(페이지 크기,
   * active 등)까지 막지 않는다.
   */
  private static boolean touched(Event e, String... fields) {
    if (e.operation() != Operation.WRITE) {
      return true;
    }
    for (String f : fields) {
      if (RecordValidator.differs(e.previous().get(f), e.current().get(f))) {
        return true;
      }
    }
    return false;
  }

  private static TableMeta table(
      RecordData r, Map<String, TableMeta> all, List<FieldError> errors) {
    TableMeta table = all.get((String) r.get("table"));
    if (table == null) {
      errors.add(new FieldError("table", Msg.of("server.ui.tableMissing")));
    }
    return table;
  }

  private JsonNode json(Object raw, String field, List<FieldError> errors) {
    try {
      return cache.toJson(raw);
    } catch (JacksonException ex) {
      errors.add(new FieldError(field, Msg.of("server.value.json")));
      return null;
    }
  }

  /** 정렬 필드가 실제로 있고 정렬 가능한지. 없으면 그 리스트를 여는 모든 요청이 400이 된다 */
  private static void orderFields(
      String order, TableMeta table, Map<String, TableMeta> all, List<FieldError> errors) {
    for (String part : order.split("\\^")) {
      String path = part.replaceFirst("^ORDERBY(DESC)?", "");
      boolean ok =
          FieldPaths.resolve(table, path, all)
              .map(List::getLast)
              .filter(f ->
                  !f.type().isSecret() && !ListBundleService.UNSORTABLE.contains(f.internalType()))
              .isPresent();
      if (!ok) {
        errors.add(new FieldError("default_order", Msg.of("server.ui.order.field", path)));
      }
    }
  }

  /** P-09 §7.1: {@code [{"field": "a.b"}]}, 최대 20개, dot-walk 3단계 */
  private static void columns(
      JsonNode columns, TableMeta table, Map<String, TableMeta> all, List<FieldError> errors) {
    if (!columns.isArray() || columns.size() > MAX_COLUMNS) {
      errors.add(new FieldError("columns", Msg.of("server.ui.columns.array", MAX_COLUMNS)));
      return;
    }
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < columns.size(); i++) {
      JsonNode c = columns.get(i);
      JsonNode f = c.isObject() && c.size() == 1 ? c.get("field") : null;
      String path = f != null && f.isString() ? f.asString() : null;
      boolean ok =
          ListBundleService.WORKFLOW_STAGE.equals(path)
              || path != null
                  && FieldPaths.resolve(table, path, all)
                      .filter(chain -> !chain.getLast().type().isSecret())
                      .isPresent();
      if (!ok) {
        errors.add(new FieldError("columns", Msg.of("server.ui.columns.missing", i)));
      } else if (!seen.add(path)) {
        errors.add(new FieldError("columns", Msg.of("server.ui.columns.duplicate", i, path)));
      }
    }
  }

  /** P-09 §3: LIST/NEW 대상 테이블, URL 스킴 */
  private static void module(RecordData r, Map<String, TableMeta> all, List<FieldError> errors) {
    String linkType = (String) r.get("link_type");
    if ("LIST".equals(linkType) || "NEW".equals(linkType)) {
      String name = (String) r.get("name");
      // tables()는 불변 Map이라 containsKey(null)이 NPE → null을 먼저 거른다
      if (name == null || !all.containsKey(name)) {
        errors.add(new FieldError("name", Msg.of("server.ui.tableMissing")));
      }
    } else if ("URL".equals(linkType)) {
      String q = (String) r.get("query");
      boolean ok = q != null && (UserDataWriteHook.isAppPath(q) || NavigatorService.isHttp(q));
      if (!ok) {
        errors.add(new FieldError("query", Msg.of("server.ui.moduleUrl")));
      }
    }
  }
}
