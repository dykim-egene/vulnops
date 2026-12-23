package com.vulnops.platform.portal;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.BusinessTables;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 포털 메타데이터 저장 규칙 (P-15 §B.6·§C.2).
 *
 * <ul>
 *   <li>요청 양식: 대상은 업무 테이블만, 요청자 필드는 {@code sys_user} 참조, 상태 필드는 대상 테이블의 필드
 *   <li>질문: 질문 타입과 대상 필드 타입이 맞아야 하고, 한 필드에 질문 하나. 선택지·참조 테이블·동적 기본값 형식
 *   <li>바로가기: {@code /portal}·{@code /p/} 경로만 (외부 주소·{@code javascript:} 금지)
 * </ul>
 *
 * 스크립트 구문 검사는 스크립트 필드 공통 검사(ScriptSyntaxValidator)가 한다.
 */
@Component
class PortalWriteHook implements SchemaWriteHook {

  static final String FORM = "sys_request_form";
  static final String QUESTION = "sys_request_question";
  static final String CATEGORY = "sys_request_category";
  static final String LINK = "sys_portal_link";

  static final Pattern IDENTIFIER = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");

  /** 완료 상태 값: Encoded Query에 넣으므로 구분자({@code ^ , =})를 쓰지 않는다 */
  static final Pattern STATE_VALUE = Pattern.compile("^[A-Za-z0-9_.\\- ]{1,40}$");

  static final String DEFAULT_STATE_FIELD = "state";

  static final String USER_ID_TOKEN = "javascript:gs.getUserID()";
  static final int MAX_TEXT = 4000;

  private static final Pattern LINK_URL =
      Pattern.compile("^/(portal|p/[a-z][a-z0-9_]{0,79})([/?#][^\\s\\\\]*)?$");

  private final ObjectProvider<RecordService> records;
  private final DictionaryService dictionary;
  private final JsonMapper json;

  PortalWriteHook(
      ObjectProvider<RecordService> records, DictionaryService dictionary, JsonMapper json) {
    this.records = records;
    this.dictionary = dictionary;
    this.json = json;
  }

  @Override
  public boolean supports(String table) {
    return FORM.equals(table) || QUESTION.equals(table) || LINK.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    List<FieldError> errors = new ArrayList<>();
    switch (e.table().name()) {
      case FORM -> form(e, errors);
      case QUESTION -> question(e, errors);
      default -> link(e.current(), errors);
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  // ---------------------------------------------------------------- 요청 양식

  private void form(Event e, List<FieldError> errors) {
    RecordData r = e.current();
    if (!(r.get("form_id") instanceof String id) || !IDENTIFIER.matcher(id).matches()) {
      errors.add(new FieldError("form_id", Msg.of("server.portal.identifier")));
    }
    String name = (String) r.get("target_table");
    TableMeta table = BusinessTables.target(dictionary, e.ctx().tenant(), name).orElse(null);
    if (table == null) {
      errors.add(new FieldError("target_table", Msg.of("server.portal.targetTable", name)));
      return;
    }
    if (requesterField(table, (String) r.get("requester_field")).isEmpty()) {
      errors.add(new FieldError("requester_field", Msg.of("server.portal.requesterField")));
    }
    String state = (String) r.get("state_field");
    // 기본값(state)은 그 필드가 없는 테이블에서도 쓸 수 있다: 상태를 표시하지 않는다
    if (state != null
        && !state.isBlank()
        && !DEFAULT_STATE_FIELD.equals(state)
        && table.activeField(state).isEmpty()) {
      errors.add(new FieldError("state_field", Msg.of("server.portal.stateField", state)));
    }
    if (r.get("closed_states") instanceof String closed && !closed.isBlank()) {
      boolean ok = splitList(closed).stream().allMatch(v -> STATE_VALUE.matcher(v).matches());
      if (!ok) {
        errors.add(new FieldError("closed_states", Msg.of("server.portal.closedStates")));
      }
    }
    // 대상 테이블을 바꾸면 이미 있는 질문의 대상 필드를 다시 확인한다
    if (e.previous() != null && !Objects.equals(e.previous().get("target_table"), name)) {
      for (RecordData q : questions(e, r.sysId())) {
        String field = (String) q.get("field");
        if (field != null && !field.isBlank() && compatible(table, q, field) == null) {
          errors.add(
              new FieldError(
                  "target_table", Msg.of("server.portal.targetField", field, table.name())));
          break;
        }
      }
    }
  }

  /** 요청자 필드: 대상 테이블의 {@code sys_user} 참조 필드 */
  static Optional<FieldMeta> requesterField(TableMeta table, String name) {
    return BusinessTables.editableField(table, name)
        .filter(f -> f.isReference() && "sys_user".equals(f.reference()));
  }

  // ---------------------------------------------------------------- 질문

  private void question(Event e, List<FieldError> errors) {
    RecordData q = e.current();
    if (!(q.get("name") instanceof String n) || !IDENTIFIER.matcher(n).matches()) {
      errors.add(new FieldError("name", Msg.of("server.portal.identifier")));
    }
    String type = String.valueOf(q.get("type"));
    if ("choice".equals(type) && !validChoices(q.get("choices"))) {
      errors.add(new FieldError("choices", Msg.of("server.portal.choices")));
    }
    if ("reference".equals(type)) {
      String ref = (String) q.get("reference_table");
      if (ref == null || dictionary.table(e.ctx().tenant(), ref).isEmpty()) {
        errors.add(new FieldError("reference_table", Msg.of("server.portal.referenceTable")));
      }
    }
    if (q.get("max_length") instanceof Number max
        && (max.intValue() < 1 || max.intValue() > MAX_TEXT)) {
      errors.add(new FieldError("max_length", Msg.of("server.field.range", MAX_TEXT)));
    }
    if (q.get("default_value") instanceof String dv
        && dv.startsWith("javascript:")
        && !USER_ID_TOKEN.equals(dv)) {
      errors.add(new FieldError("default_value", Msg.of("server.portal.defaultValue")));
    }
    String field = (String) q.get("field");
    if (field == null || field.isBlank()) {
      return;
    }
    if ("label".equals(type)) {
      errors.add(new FieldError("field", Msg.of("server.portal.labelField")));
      return;
    }
    RecordData form = form(e, (UUID) q.get("form")).orElse(null);
    TableMeta table =
        form == null
            ? null
            : BusinessTables.target(dictionary, e.ctx().tenant(), (String) form.get("target_table"))
                .orElse(null);
    if (table == null) {
      errors.add(new FieldError("field", Msg.of("server.portal.formTable")));
      return;
    }
    if (BusinessTables.editableField(table, field).isEmpty()) {
      errors.add(new FieldError("field", Msg.of("server.portal.targetField", field, table.name())));
      return;
    }
    if (compatible(table, q, field) == null) {
      FieldMeta f = table.activeField(field).orElseThrow();
      errors.add(
          new FieldError(
              "field", Msg.of("server.portal.fieldType", type, field, f.internalType())));
      return;
    }
    if (field.equals(form.get("requester_field"))) {
      errors.add(new FieldError("field", Msg.of("server.portal.fieldTaken", field)));
      return;
    }
    for (RecordData other : questions(e, form.sysId())) {
      if (!other.sysId().equals(q.sysId())
          && Boolean.TRUE.equals(other.get("active"))
          && field.equals(other.get("field"))) {
        errors.add(new FieldError("field", Msg.of("server.portal.fieldTaken", field)));
        return;
      }
    }
  }

  /**
   * 질문이 대상 필드를 채울 수 있으면 그 필드
   *
   * @return 맞지 않으면 null
   */
  static FieldMeta compatible(TableMeta table, RecordData question, String field) {
    FieldMeta f = BusinessTables.editableField(table, field).orElse(null);
    if (f == null) {
      return null;
    }
    String type = String.valueOf(question.get("type"));
    boolean ok =
        switch (type) {
          case "string", "text", "email", "choice" ->
              f.type() == FieldType.STRING && !NOT_TEXT.contains(f.internalType());
          case "integer" ->
              f.type() == FieldType.INTEGER
                  || f.type() == FieldType.LONG
                  || f.type() == FieldType.DECIMAL;
          case "boolean" -> f.type() == FieldType.BOOLEAN;
          case "date" -> f.type() == FieldType.DATE;
          case "date_time" -> f.type() == FieldType.DATE_TIME;
          case "reference" ->
              f.isReference() && Objects.equals(f.reference(), question.get("reference_table"));
          default -> false;
        };
    return ok ? f : null;
  }

  /** 글을 넣지 않는 문자열 타입: 스크립트·조건·HTML은 질문으로 채우지 않는다 */
  private static final Set<String> NOT_TEXT =
      Set.of("script", "conditions", "html", "translated_html", "sys_class_name");

  private boolean validChoices(Object raw) {
    if (raw == null) {
      return false;
    }
    JsonNode node;
    try {
      node = raw instanceof String s ? json.readTree(s) : json.valueToTree(raw);
    } catch (RuntimeException ex) {
      return false;
    }
    if (!node.isArray() || node.isEmpty()) {
      return false;
    }
    Set<String> seen = new HashSet<>();
    for (JsonNode c : node) {
      if (!c.isObject()
          || !c.path("value").isString()
          || c.path("value").asString().isEmpty()
          || !c.path("label").isString()
          || !seen.add(c.path("value").asString())) {
        return false;
      }
    }
    return true;
  }

  // ---------------------------------------------------------------- 바로가기

  private static void link(RecordData r, List<FieldError> errors) {
    if (!validLink((String) r.get("url"))) {
      errors.add(new FieldError("url", Msg.of("server.portal.linkUrl")));
    }
  }

  static boolean validLink(String url) {
    return url != null && !url.contains("//") && LINK_URL.matcher(url).matches();
  }

  // ---------------------------------------------------------------- 조회

  private Optional<RecordData> form(Event e, UUID sysId) {
    if (sysId == null) {
      return Optional.empty();
    }
    return records
        .getObject()
        .get(RecordContext.system(e.ctx().tenant()), FORM, sysId, DisplayMode.FALSE);
  }

  private List<RecordData> questions(Event e, UUID form) {
    return records
        .getObject()
        .query(
            RecordContext.system(e.ctx().tenant()),
            QUESTION,
            EncodedQuery.parse("form=" + form),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  /** 쉼표 구분 목록 (빈 항목 제외) */
  static List<String> splitList(String value) {
    if (value == null) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    for (String s : value.split(",")) {
      if (!s.isBlank()) {
        out.add(s.trim());
      }
    }
    return out;
  }
}
