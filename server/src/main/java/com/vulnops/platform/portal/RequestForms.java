package com.vulnops.platform.portal;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 요청 양식·분류·바로가기 읽기 (P-15 §B.5·§C.5). 메타데이터는 Table API로 열지 않으므로 시스템 권한으로 읽고, 보이는지는 {@code roles}로
 * 판정한다. 문구는 사용자 언어로 바꾼다.
 */
@Service
public class RequestForms {

  public record Choice(String value, String label) {}

  public record Question(
      String name,
      String label,
      String help,
      String type,
      boolean mandatory,
      @JsonProperty("default_value") String defaultValue,
      List<Choice> choices,
      @JsonProperty("reference_table") String referenceTable,
      @JsonProperty("max_length") Integer maxLength,
      /** 참조 대상 테이블의 표시 필드 (화면 자동완성 검색 대상) */
      @JsonProperty("reference_display") String referenceDisplay,
      /** 참조 기본값의 표시 값. 제출자가 읽을 수 없으면 null */
      @JsonProperty("default_display") String defaultDisplay) {}

  public record FormSummary(
      @JsonProperty("form_id") String formId,
      String title,
      String description,
      @JsonProperty("category") UUID category) {}

  public record Definition(
      @JsonProperty("form_id") String formId,
      String title,
      String description,
      UUID category,
      List<Question> questions) {}

  public record Category(
      @JsonProperty("sys_id") UUID sysId,
      String title,
      String description,
      String icon,
      @JsonProperty("form_count") int formCount) {}

  public record Link(String title, String description, String url) {}

  /** 양식 하나: 원본(시스템 권한으로 읽은 값)과 사용자 언어의 문구 */
  record Form(RecordData raw, String title, String description, String successMessage) {

    UUID sysId() {
      return raw.sysId();
    }

    String formId() {
      return (String) raw.get("form_id");
    }

    String targetTable() {
      return (String) raw.get("target_table");
    }

    String requesterField() {
      return (String) raw.get("requester_field");
    }

    UUID category() {
      return (UUID) raw.get("category");
    }
  }

  /** 문자열 질문의 기본 최대 길이 (§C.2) */
  static final int STRING_LENGTH = 255;

  static final int TEXT_LENGTH = PortalWriteHook.MAX_TEXT;

  private final RecordService records;
  private final TranslationService translations;
  private final JsonMapper json;
  private final DictionaryService dictionary;

  public RequestForms(
      RecordService records,
      TranslationService translations,
      JsonMapper json,
      DictionaryService dictionary) {
    this.dictionary = dictionary;
    this.records = records;
    this.translations = translations;
    this.json = json;
  }

  // ---------------------------------------------------------------- 양식

  /** 활성 양식 전체 (보이는지 판정 전). 순서는 {@code order} → 제목 */
  List<Form> activeForms(RecordContext ctx) {
    return records
        .query(
            reader(ctx),
            PortalWriteHook.FORM,
            EncodedQuery.parse("active=true^ORDERBYorder^ORDERBYform_id"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.ALL)
        .rows()
        .stream()
        .map(RequestForms::toForm)
        .toList();
  }

  /** 사용자에게 보이는 활성 양식 */
  List<Form> visibleForms(RecordContext ctx) {
    return activeForms(ctx).stream().filter(f -> visible(ctx, f.raw())).toList();
  }

  public List<FormSummary> list(RecordContext ctx, String category) {
    return visibleForms(ctx).stream()
        .filter(f -> category == null || category.isBlank() || matches(f, category))
        .map(f -> new FormSummary(f.formId(), f.title(), f.description(), f.category()))
        .toList();
  }

  private static boolean matches(Form f, String category) {
    if ("none".equals(category)) {
      return f.category() == null;
    }
    return f.category() != null && f.category().toString().equals(category);
  }

  /** 보이는 활성 양식. 없음·비활성·안 보임은 모두 404 */
  Form find(RecordContext ctx, String formId) {
    if (formId == null || !PortalWriteHook.IDENTIFIER.matcher(formId).matches()) {
      throw notFound();
    }
    return records
        .query(
            reader(ctx),
            PortalWriteHook.FORM,
            EncodedQuery.parse("active=true^form_id=" + formId),
            1,
            0,
            DisplayMode.ALL)
        .rows()
        .stream()
        .filter(r -> visible(ctx, r))
        .findFirst()
        .map(RequestForms::toForm)
        .orElseThrow(RequestForms::notFound);
  }

  public Definition definition(RecordContext ctx, String formId) {
    return definition(ctx, find(ctx, formId));
  }

  /**
   * 관리 화면의 미리보기 (§C.4): 저장된 양식을 {@code lang} 언어로. 비활성·Role 조건과 상관없이 보인다. admin이 아니면 404 (양식 테이블을
   * Table API로 열지 않는 것과 같은 규칙, §B.8)
   *
   * @param lang 활성 언어가 아니거나 비었으면 테넌트 기본 언어
   */
  public Definition preview(RecordContext ctx, String sysId, String lang) {
    if (!ctx.hasRole("admin")) {
      throw notFound();
    }
    UUID id;
    try {
      id = UUID.fromString(sysId);
    } catch (IllegalArgumentException e) {
      throw notFound();
    }
    RecordContext local = ctx.withLanguage(lang == null || lang.isBlank() ? null : lang);
    Form form =
        records
            .get(reader(local), PortalWriteHook.FORM, id, DisplayMode.ALL)
            .map(RequestForms::toForm)
            .orElseThrow(RequestForms::notFound);
    return definition(local, form);
  }

  private Definition definition(RecordContext ctx, Form form) {
    List<Question> questions = new ArrayList<>();
    for (RecordData q : questions(ctx, form.sysId())) {
      questions.add(toQuestion(ctx, q));
    }
    return new Definition(
        form.formId(), form.title(), form.description(), form.category(), questions);
  }

  /** 활성 질문 (순서대로), 사용자 언어 */
  List<RecordData> questions(RecordContext ctx, UUID form) {
    return records
        .query(
            reader(ctx),
            PortalWriteHook.QUESTION,
            EncodedQuery.parse("active=true^form=" + form + "^ORDERBYorder^ORDERBYname"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.ALL)
        .rows();
  }

  private Question toQuestion(RecordContext ctx, RecordData q) {
    String type = (String) q.get("type");
    String defaultValue = defaultValue(ctx, (String) q.get("default_value"));
    String referenceTable = "reference".equals(type) ? (String) q.get("reference_table") : null;
    TableMeta target =
        referenceTable == null ? null : dictionary.table(ctx.tenant(), referenceTable).orElse(null);
    String displayField =
        target == null ? null : target.displayField().map(FieldMeta::element).orElse(null);
    return new Question(
        (String) q.get("name"),
        text(q, "label"),
        text(q, "help"),
        type,
        Boolean.TRUE.equals(q.get("mandatory")),
        defaultValue,
        "choice".equals(type) ? choices(ctx, q) : List.of(),
        referenceTable,
        maxLength(q),
        displayField,
        target == null ? null : referenceDisplay(ctx, target, displayField, defaultValue));
  }

  /** 참조 기본값의 표시 값. 제출자의 read ACL로 읽는다 (읽을 수 없으면 null) */
  private String referenceDisplay(
      RecordContext ctx, TableMeta target, String displayField, String sysId) {
    if (displayField == null || sysId == null) {
      return null;
    }
    UUID id;
    try {
      id = UUID.fromString(sysId);
    } catch (IllegalArgumentException e) {
      return null;
    }
    return records
        .get(ctx, target.name(), id, DisplayMode.ALL)
        .map(r -> r.get(displayField))
        .map(String::valueOf)
        .orElse(null);
  }

  /** {@code javascript:gs.getUserID()}만 동적 값 (§C.2) */
  static String defaultValue(RecordContext ctx, String value) {
    if (value == null || value.isEmpty()) {
      return null;
    }
    if (PortalWriteHook.USER_ID_TOKEN.equals(value)) {
      return ctx.userSysId() == null ? null : ctx.userSysId().toString();
    }
    return value.startsWith("javascript:") ? null : value;
  }

  static Integer maxLength(RecordData q) {
    String type = (String) q.get("type");
    if (!"string".equals(type) && !"text".equals(type) && !"email".equals(type)) {
      return null;
    }
    if (q.get("max_length") instanceof Number n) {
      return n.intValue();
    }
    return "text".equals(type) ? TEXT_LENGTH : STRING_LENGTH;
  }

  /** 선택지. label은 레이아웃 JSON 안의 문구처럼 영어 원문을 키로 번역한다 (P-19 §12.2) */
  List<Choice> choices(RecordContext ctx, RecordData q) {
    List<Choice> out = new ArrayList<>();
    Object raw = q.get("choices");
    if (raw == null) {
      return out;
    }
    JsonNode node = raw instanceof String s ? json.readTree(s) : json.valueToTree(raw);
    UUID scope = (UUID) q.get("sys_scope");
    for (JsonNode c : node) {
      String value = c.path("value").asString();
      out.add(new Choice(value, translations.text(ctx, scope, c.path("label").asString(value))));
    }
    return out;
  }

  // ---------------------------------------------------------------- 분류·바로가기

  public List<Category> categories(RecordContext ctx) {
    List<Form> forms = visibleForms(ctx);
    List<Category> out = new ArrayList<>();
    for (RecordData c :
        records
            .query(
                reader(ctx),
                PortalWriteHook.CATEGORY,
                EncodedQuery.parse("active=true^ORDERBYorder^ORDERBYtitle"),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.ALL)
            .rows()) {
      int count = (int) forms.stream().filter(f -> c.sysId().equals(f.category())).count();
      if (count > 0) {
        out.add(
            new Category(
                c.sysId(),
                text(c, "title"),
                text(c, "description"),
                (String) c.get("icon"),
                count));
      }
    }
    return out;
  }

  /** 분류가 없거나 비활성 분류에 든 보이는 양식 수 ("기타") */
  public int uncategorized(RecordContext ctx, List<Category> categories) {
    return (int)
        visibleForms(ctx).stream()
            .filter(f ->
                f.category() == null
                    || categories.stream().noneMatch(c -> c.sysId().equals(f.category())))
            .count();
  }

  public List<Link> links(RecordContext ctx) {
    return records
        .query(
            reader(ctx),
            PortalWriteHook.LINK,
            EncodedQuery.parse("active=true^ORDERBYorder^ORDERBYtitle"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.ALL)
        .rows()
        .stream()
        .filter(l -> visible(ctx, l))
        // 저장 검사를 거치지 않은 값(패키지 직접 적용 등)도 화면에 내보내지 않는다
        .filter(l -> PortalWriteHook.validLink((String) l.get("url")))
        .map(l -> new Link(text(l, "title"), text(l, "description"), (String) l.get("url")))
        .toList();
  }

  // ---------------------------------------------------------------- 공통

  /** {@code roles}가 비었거나 사용자가 그중 하나라도 가지면 보인다 (§C.5). 보이는지만 정하고 권한은 넓히지 않는다 */
  static boolean visible(RecordContext ctx, RecordData r) {
    List<String> roles = PortalWriteHook.splitList((String) r.get("roles"));
    return roles.isEmpty() || roles.stream().anyMatch(ctx.roles()::contains);
  }

  /** 메타데이터 읽기: 시스템 권한, 사용자 언어 */
  static RecordContext reader(RecordContext ctx) {
    return ctx.elevated();
  }

  private static Form toForm(RecordData r) {
    return new Form(r, text(r, "title"), text(r, "description"), text(r, "success_message"));
  }

  /** 번역한 표시값. 비어 있으면 null */
  static String text(RecordData r, String field) {
    String v = r.displayValue(field).orElse(r.get(field) instanceof String s ? s : null);
    return v == null || v.isEmpty() ? null : v;
  }

  static ApiException notFound() {
    return new ApiException(
        HttpStatus.NOT_FOUND, "FORM_NOT_FOUND", Msg.of("server.portal.formNotFound"));
  }
}
