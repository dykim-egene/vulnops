package com.vulnops.platform.portal;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.BusinessTables;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.ValueConverter;
import com.vulnops.platform.script.ScriptRunner;
import com.vulnops.tenant.TenantJdbc;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 요청 양식 제출 (P-15 §C.6). 답 검사 → 새 레코드 값 → 제출 스크립트 → 레코드 엔진 insert를 한 트랜잭션에서 한다. 모든 조회·저장은 제출자 권한이다:
 * 양식이 보여도 대상 테이블의 create ACL이 없으면 403이다 (권한 상승 없음, Q-C1).
 */
@Service
public class RequestSubmitService {

  public record Submitted(
      String table, @JsonProperty("sys_id") UUID sysId, String number, String message) {}

  private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

  private final RequestForms forms;
  private final RecordService records;
  private final DictionaryService dictionary;
  private final ScriptRunner scripts;
  private final TranslationService translations;
  private final TenantJdbc tenantJdbc;
  private final JsonMapper json;

  public RequestSubmitService(
      RequestForms forms,
      RecordService records,
      DictionaryService dictionary,
      ScriptRunner scripts,
      TranslationService translations,
      TenantJdbc tenantJdbc,
      JsonMapper json) {
    this.forms = forms;
    this.records = records;
    this.dictionary = dictionary;
    this.scripts = scripts;
    this.translations = translations;
    this.tenantJdbc = tenantJdbc;
    this.json = json;
  }

  public Submitted submit(RecordContext ctx, String formId, Map<String, Object> answers) {
    return tenantJdbc.inTenant(ctx.tenant(), jdbc -> doSubmit(ctx, formId, answers));
  }

  private Submitted doSubmit(RecordContext ctx, String formId, Map<String, Object> input) {
    // 1. 보이는 양식
    RequestForms.Form form = forms.find(ctx, formId);
    TableMeta table =
        BusinessTables.target(dictionary, ctx.tenant(), form.targetTable())
            .orElseThrow(RequestSubmitService::broken);
    FieldMeta requester =
        PortalWriteHook.requesterField(table, form.requesterField())
            .orElseThrow(RequestSubmitService::broken);
    List<RecordData> questions = forms.questions(ctx, form.sysId());

    // 2. 답 검사
    Map<String, Object> in = input == null ? Map.of() : input;
    List<FieldError> errors = new ArrayList<>();
    Map<String, RecordData> byName = new LinkedHashMap<>();
    questions.forEach(q -> byName.put((String) q.get("name"), q));
    for (String name : in.keySet()) {
      if (!byName.containsKey(name)) {
        errors.add(new FieldError(name, Msg.of("server.field.unknown")));
      }
    }
    Map<String, Object> values = new LinkedHashMap<>();
    for (RecordData q : questions) {
      String name = (String) q.get("name");
      if ("label".equals(q.get("type"))) {
        continue;
      }
      try {
        values.put(name, answer(ctx, q, in.get(name)));
      } catch (Invalid e) {
        errors.add(new FieldError(name, e.msg));
      }
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }

    // 3. 새 레코드 값: 대상 필드가 있는 답 + 요청자
    RecordData current = new RecordData(table.name(), new LinkedHashMap<>());
    for (RecordData q : questions) {
      String field = (String) q.get("field");
      if (field == null || field.isBlank() || "label".equals(q.get("type"))) {
        continue;
      }
      if (PortalWriteHook.compatible(table, q, field) == null) {
        throw broken();
      }
      Object v = values.get((String) q.get("name"));
      if (v != null) {
        current.put(field, v);
      }
    }
    current.put(requester.element(), ctx.userSysId());

    // 4. 제출 스크립트 (제출자 권한, 외부 호출 금지)
    String script = (String) form.raw().get("script");
    if (script != null && !script.isBlank()) {
      ScriptRunner.RuleOutcome outcome =
          scripts.runRequestForm(
              ctx,
              form.sysId(),
              scopeName(ctx, form.raw()),
              script,
              table,
              current,
              json.writeValueAsString(jsonAnswers(values)),
              json.writeValueAsString(Map.of("form_id", form.formId(), "title", form.title())));
      if (outcome.aborted()) {
        Msg message =
            outcome.messages().isEmpty()
                ? Msg.of("server.script.aborted")
                : Msg.text(String.join("\n", outcome.messages()));
        throw new ApiException(HttpStatus.CONFLICT, "RECORD_ABORTED", message);
      }
      // 내 요청은 요청자 필드로 찾으므로 스크립트가 바꿀 수 없다 (§B.4)
      current.put(requester.element(), ctx.userSysId());
    }

    // 5. 레코드 엔진 insert: 제출자의 create ACL → BR → 저장 → 감사 → 워크플로우
    Map<String, Object> changes = new LinkedHashMap<>();
    for (Map.Entry<String, Object> v : current.values().entrySet()) {
      FieldMeta f = table.activeField(v.getKey()).orElse(null);
      if (f != null && !f.isSystem() && f.type().hasColumn() && v.getValue() != null) {
        changes.put(v.getKey(), v.getValue());
      }
    }
    RecordData saved = records.insert(ctx, table.name(), changes);
    String number =
        table.displayField().map(f -> saved.get(f.element())).map(String::valueOf).orElse(null);
    return new Submitted(table.name(), saved.sysId(), number, message(ctx, form, number));
  }

  private String message(RecordContext ctx, RequestForms.Form form, String number) {
    if (form.successMessage() != null) {
      return form.successMessage();
    }
    return translations.message(
        ctx,
        number == null
            ? Msg.of("server.portal.submitted")
            : Msg.of("server.portal.submittedNumber", number));
  }

  // ---------------------------------------------------------------- 답

  /** 답 하나를 질문 타입의 값으로 바꾼다. 비어 있으면 null */
  private Object answer(RecordContext ctx, RecordData q, Object raw) throws Invalid {
    String type = (String) q.get("type");
    boolean empty = raw == null || (raw instanceof String s && s.isBlank());
    if (empty) {
      if (Boolean.TRUE.equals(q.get("mandatory"))) {
        throw new Invalid(Msg.of("server.field.required"));
      }
      return null;
    }
    Object value;
    try {
      value = ValueConverter.convert(field(q, type), raw);
    } catch (ValueConverter.ConversionException e) {
      throw new Invalid(e.msg());
    }
    switch (type) {
      case "string", "text", "email" -> {
        String s = (String) value;
        Integer max = RequestForms.maxLength(q);
        if (max != null && s.length() > max) {
          throw new Invalid(Msg.of("server.field.maxLength", max));
        }
        if ("email".equals(type) && !EMAIL.matcher(s).matches()) {
          throw new Invalid(Msg.of("server.portal.email"));
        }
      }
      case "choice" -> {
        boolean known = forms.choices(ctx, q).stream().anyMatch(c -> c.value().equals(value));
        if (!known) {
          throw new Invalid(Msg.of("server.field.invalidChoice"));
        }
      }
      case "reference" -> {
        // 고를 수 있는 레코드는 제출자가 읽을 수 있는 것만
        String ref = (String) q.get("reference_table");
        boolean readable =
            ref != null
                && dictionary.table(ctx.tenant(), ref).isPresent()
                && records.get(ctx, ref, (UUID) value, DisplayMode.FALSE).isPresent();
        if (!readable) {
          throw new Invalid(Msg.of("server.field.referenceMissing"));
        }
      }
      default -> {}
    }
    return value;
  }

  /** 질문 타입의 변환 규칙 (딕셔너리 필드와 같은 변환기를 쓴다) */
  private static FieldMeta field(RecordData q, String type) {
    FieldType ft =
        switch (type) {
          case "integer" -> FieldType.LONG;
          case "boolean" -> FieldType.BOOLEAN;
          case "date" -> FieldType.DATE;
          case "date_time" -> FieldType.DATE_TIME;
          case "reference" -> FieldType.UUID;
          default -> FieldType.STRING;
        };
    return new FieldMeta(
        PortalWriteHook.QUESTION,
        (String) q.get("name"),
        (String) q.get("name"),
        type,
        ft,
        null,
        null,
        false,
        false,
        false,
        false,
        null,
        true,
        null);
  }

  /** 스크립트의 {@code answers}: 날짜·sys_id는 문자열 */
  private static Map<String, Object> jsonAnswers(Map<String, Object> values) {
    Map<String, Object> out = new LinkedHashMap<>();
    values.forEach((k, v) ->
        out.put(
            k,
            v instanceof UUID || v instanceof LocalDate || v instanceof OffsetDateTime
                ? v.toString()
                : v));
    return out;
  }

  private String scopeName(RecordContext ctx, RecordData form) {
    return records
        .get(
            RecordContext.system(ctx.tenant()),
            "sys_scope",
            (UUID) form.get("sys_scope"),
            DisplayMode.FALSE)
        .map(s -> (String) s.get("scope"))
        .orElse(TranslationService.GLOBAL_SCOPE);
  }

  /** 양식 설정이 대상 테이블과 맞지 않음 (저장 뒤 딕셔너리가 바뀐 경우) */
  static ApiException broken() {
    return new ApiException(
        HttpStatus.CONFLICT, "FORM_UNAVAILABLE", Msg.of("server.portal.formBroken"));
  }

  private static final class Invalid extends Exception {
    private final transient Msg msg;

    Invalid(Msg msg) {
      super(null, null, false, false);
      this.msg = msg;
    }
  }
}
