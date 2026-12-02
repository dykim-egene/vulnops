package com.vulnops.platform.ui;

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

  public static List<String> validate(
      JsonNode layout, TableMeta table, Map<String, TableMeta> all) {
    List<String> errors = new ArrayList<>();
    if (layout == null || !layout.isObject()) {
      errors.add("$: 객체여야 합니다");
      return errors;
    }
    unknownKeys(layout, ROOT_KEYS, "$", errors);
    JsonNode version = layout.get("version");
    if (version == null || !version.isInt() || version.asInt() != 1) {
      errors.add("version: 1이어야 합니다");
    }
    JsonNode sections = layout.get("sections");
    if (sections == null || !sections.isArray() || sections.isEmpty() || sections.size() > 20) {
      errors.add("sections: 1~20개 배열이어야 합니다");
    } else {
      sections(sections, table, errors);
    }
    JsonNode related = layout.get("related_lists");
    if (related != null) {
      if (!related.isArray() || related.size() > 10) {
        errors.add("related_lists: 0~10개 배열이어야 합니다");
      } else {
        for (int i = 0; i < related.size(); i++) {
          relatedList(related.get(i), "related_lists[" + i + "]", table, all, errors);
        }
      }
    }
    return errors;
  }

  private static void sections(JsonNode sections, TableMeta table, List<String> errors) {
    Set<String> ids = new HashSet<>();
    Set<String> fields = new HashSet<>();
    int total = 0;
    for (int s = 0; s < sections.size(); s++) {
      JsonNode section = sections.get(s);
      String path = "sections[" + s + "]";
      if (!section.isObject()) {
        errors.add(path + ": 객체여야 합니다");
        continue;
      }
      unknownKeys(section, SECTION_KEYS, path, errors);
      String id = text(section.get("id"));
      if (id == null || !SECTION_ID.matcher(id).matches()) {
        errors.add(path + ".id: ^[a-z][a-z0-9_]{0,39}$ 형식이어야 합니다");
      } else if (!ids.add(id)) {
        errors.add(path + ".id: 중복된 섹션 id입니다 (" + id + ")");
      }
      JsonNode title = section.get("title");
      if (title != null
          && !title.isNull()
          && (!title.isString() || title.asString().length() > 100)) {
        errors.add(path + ".title: 100자 이하 문자열 또는 null이어야 합니다");
      }
      JsonNode columns = section.get("columns");
      if (columns == null || !columns.isInt() || (columns.asInt() != 1 && columns.asInt() != 2)) {
        errors.add(path + ".columns: 1 또는 2여야 합니다");
      }
      JsonNode elements = section.get("elements");
      if (elements == null || !elements.isArray() || elements.size() > 100) {
        errors.add(path + ".elements: 0~100개 배열이어야 합니다");
        continue;
      }
      total += elements.size();
      for (int i = 0; i < elements.size(); i++) {
        element(elements.get(i), path + ".elements[" + i + "]", table, fields, errors);
      }
    }
    if (total > 200) {
      errors.add("sections: 요소는 폼 전체 200개 이하여야 합니다");
    }
  }

  private static void element(
      JsonNode el, String path, TableMeta table, Set<String> fields, List<String> errors) {
    if (!el.isObject()) {
      errors.add(path + ": 객체여야 합니다");
      return;
    }
    JsonNode span = el.get("span");
    if (span != null && !"full".equals(text(span))) {
      errors.add(path + ".span: \"full\"만 허용합니다");
    }
    if (el.has("field")) {
      unknownKeys(el, FIELD_KEYS, path, errors);
      String field = text(el.get("field"));
      if (field == null || field.contains(".")) {
        errors.add(path + ".field: 이 테이블의 필드 이름이어야 합니다 (dot-walk 불가)");
      } else if (table.activeField(field).isEmpty()) {
        errors.add(path + ".field: 딕셔너리에 없는 필드입니다 (" + field + ")");
      } else if (!fields.add(field)) {
        errors.add(path + ".field: 중복된 필드입니다 (" + field + ")");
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
        errors.add(path + ".text: 500자 이하 문자열이어야 합니다");
      }
    } else {
      errors.add(path + ": field 또는 type(spacer/annotation)이 필요합니다");
    }
  }

  private static void relatedList(
      JsonNode rl, String path, TableMeta table, Map<String, TableMeta> all, List<String> errors) {
    if (!rl.isObject()) {
      errors.add(path + ": 객체여야 합니다");
      return;
    }
    unknownKeys(rl, RELATED_KEYS, path, errors);
    TableMeta target = Optional.ofNullable(text(rl.get("table"))).map(all::get).orElse(null);
    if (target == null) {
      errors.add(path + ".table: 딕셔너리에 없는 테이블입니다");
    } else {
      String field = text(rl.get("field"));
      Optional<FieldMeta> f = field == null ? Optional.empty() : target.activeField(field);
      if (f.isEmpty()
          || !f.get().isReference()
          || !table.hierarchy().contains(f.get().reference())) {
        errors.add(path + ".field: " + target.name() + "에서 이 테이블을 가리키는 reference 필드여야 합니다");
      }
    }
    JsonNode label = rl.get("label");
    if (label != null
        && !label.isNull()
        && (!label.isString() || label.asString().length() > 100)) {
      errors.add(path + ".label: 100자 이하 문자열 또는 null이어야 합니다");
    }
    JsonNode view = rl.get("view");
    if (view != null) {
      String v = text(view);
      if (v == null || (!v.isEmpty() && !VIEW_NAME.matcher(v).matches())) {
        errors.add(path + ".view: 뷰 이름 또는 빈 값이어야 합니다");
      }
    }
  }

  private static void unknownKeys(
      JsonNode obj, Set<String> allowed, String path, List<String> errors) {
    for (String key : obj.propertyNames()) {
      if (!allowed.contains(key)) {
        errors.add(path + ": 알 수 없는 키 " + key);
      }
    }
  }

  private static String text(JsonNode n) {
    return n != null && n.isString() ? n.asString() : null;
  }
}
