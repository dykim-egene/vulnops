package com.vulnops.platform.ui;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * {@code sys_ui_form.layout} 검사 (`docs/platform/form-schema.md`). JSON Schema 라이브러리 없이 같은 규칙을 코드로
 * 검사한다 (P-08 결정 로그). 오류는 JSON 경로가 붙은 메시지 목록.
 */
public final class FormLayoutValidator {

  static final Pattern SECTION_ID = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");
  static final Pattern VIEW_NAME = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");
  private static final Set<String> ROOT_KEYS = Set.of("version", "sections", "related_lists");
  private static final Set<String> SECTION_KEYS = Set.of("id", "title", "columns", "elements");
  private static final Set<String> FIELD_KEYS = Set.of("field", "span");
  private static final Set<String> SPACER_KEYS = Set.of("type", "span");
  private static final Set<String> ANNOTATION_KEYS = Set.of("type", "text", "span");
  private static final Set<String> RELATED_KEYS = Set.of("table", "field", "label", "view");

  private FormLayoutValidator() {}

  public static List<Msg> validate(JsonNode layout, TableMeta table, Map<String, TableMeta> all) {
    List<Msg> errors = new ArrayList<>();
    if (layout == null || !layout.isObject()) {
      errors.add(Msg.of("server.ui.layout.rootObject"));
      return errors;
    }
    unknownKeys(layout, ROOT_KEYS, "$", errors);
    JsonNode version = layout.get("version");
    if (version == null || !version.isInt() || version.asInt() != 1) {
      errors.add(Msg.of("server.ui.layout.version"));
    }
    JsonNode sections = layout.get("sections");
    if (sections == null || !sections.isArray() || sections.isEmpty() || sections.size() > 20) {
      errors.add(Msg.of("server.ui.layout.sections"));
    } else {
      sections(sections, table, errors);
    }
    JsonNode related = layout.get("related_lists");
    if (related != null) {
      if (!related.isArray() || related.size() > 10) {
        errors.add(Msg.of("server.ui.layout.relatedLists"));
      } else {
        for (int i = 0; i < related.size(); i++) {
          relatedList(related.get(i), "related_lists[" + i + "]", table, all, errors);
        }
      }
    }
    return errors;
  }

  private static void sections(JsonNode sections, TableMeta table, List<Msg> errors) {
    Set<String> ids = new HashSet<>();
    Set<String> fields = new HashSet<>();
    int total = 0;
    for (int s = 0; s < sections.size(); s++) {
      JsonNode section = sections.get(s);
      String path = "sections[" + s + "]";
      if (!section.isObject()) {
        errors.add(Msg.of("server.ui.layout.object", path));
        continue;
      }
      unknownKeys(section, SECTION_KEYS, path, errors);
      String id = text(section.get("id"));
      if (id == null || !SECTION_ID.matcher(id).matches()) {
        errors.add(Msg.of("server.ui.layout.id", path));
      } else if (!ids.add(id)) {
        errors.add(Msg.of("server.ui.layout.idDuplicate", path, id));
      }
      JsonNode title = section.get("title");
      if (title != null
          && !title.isNull()
          && (!title.isString() || title.asString().length() > 100)) {
        errors.add(Msg.of("server.ui.layout.title", path));
      }
      JsonNode columns = section.get("columns");
      if (columns == null || !columns.isInt() || (columns.asInt() != 1 && columns.asInt() != 2)) {
        errors.add(Msg.of("server.ui.layout.columns", path));
      }
      JsonNode elements = section.get("elements");
      if (elements == null || !elements.isArray() || elements.size() > 100) {
        errors.add(Msg.of("server.ui.layout.elements", path));
        continue;
      }
      total += elements.size();
      for (int i = 0; i < elements.size(); i++) {
        element(elements.get(i), path + ".elements[" + i + "]", table, fields, errors);
      }
    }
    if (total > 200) {
      errors.add(Msg.of("server.ui.layout.elementsTotal"));
    }
  }

  private static void element(
      JsonNode el, String path, TableMeta table, Set<String> fields, List<Msg> errors) {
    if (!el.isObject()) {
      errors.add(Msg.of("server.ui.layout.object", path));
      return;
    }
    JsonNode span = el.get("span");
    if (span != null && !"full".equals(text(span))) {
      errors.add(Msg.of("server.ui.layout.span", path));
    }
    if (el.has("field")) {
      unknownKeys(el, FIELD_KEYS, path, errors);
      String field = text(el.get("field"));
      if (field == null || field.contains(".")) {
        errors.add(Msg.of("server.ui.layout.field", path));
      } else if (table.activeField(field).isEmpty()) {
        errors.add(Msg.of("server.ui.layout.fieldMissing", path, field));
      } else if (!fields.add(field)) {
        errors.add(Msg.of("server.ui.layout.fieldDuplicate", path, field));
      }
      return;
    }
    String type = text(el.get("type"));
    if ("spacer".equals(type)) {
      unknownKeys(el, SPACER_KEYS, path, errors);
    } else if ("annotation".equals(type)) {
      unknownKeys(el, ANNOTATION_KEYS, path, errors);
      String t = text(el.get("text"));
      if (t == null || t.length() > 500) {
        errors.add(Msg.of("server.ui.layout.text", path));
      }
    } else {
      errors.add(Msg.of("server.ui.layout.elementType", path));
    }
  }

  private static void relatedList(
      JsonNode rl, String path, TableMeta table, Map<String, TableMeta> all, List<Msg> errors) {
    if (!rl.isObject()) {
      errors.add(Msg.of("server.ui.layout.object", path));
      return;
    }
    unknownKeys(rl, RELATED_KEYS, path, errors);
    TableMeta target = Optional.ofNullable(text(rl.get("table"))).map(all::get).orElse(null);
    if (target == null) {
      errors.add(Msg.of("server.ui.layout.tableMissing", path));
    } else {
      String field = text(rl.get("field"));
      Optional<FieldMeta> f = field == null ? Optional.empty() : target.activeField(field);
      if (f.isEmpty()
          || !f.get().isReference()
          || !table.hierarchy().contains(f.get().reference())) {
        errors.add(Msg.of("server.ui.layout.relatedField", path, target.name()));
      }
    }
    JsonNode label = rl.get("label");
    if (label != null
        && !label.isNull()
        && (!label.isString() || label.asString().length() > 100)) {
      errors.add(Msg.of("server.ui.layout.label", path));
    }
    JsonNode view = rl.get("view");
    if (view != null) {
      String v = text(view);
      if (v == null || (!v.isEmpty() && !VIEW_NAME.matcher(v).matches())) {
        errors.add(Msg.of("server.ui.layout.view", path));
      }
    }
  }

  private static void unknownKeys(
      JsonNode obj, Set<String> allowed, String path, List<Msg> errors) {
    for (String key : obj.propertyNames()) {
      if (!allowed.contains(key)) {
        errors.add(Msg.of("server.ui.layout.unknownKey", path, key));
      }
    }
  }

  private static String text(JsonNode n) {
    return n != null && n.isString() ? n.asString() : null;
  }
}
