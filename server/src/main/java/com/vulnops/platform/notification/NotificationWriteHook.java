package com.vulnops.platform.notification;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.FieldPaths;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.Operator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 알림·템플릿·레이아웃의 저장 검증 (P-12 §B.3·B.4). 템플릿은 알림에 연결할 때 알림의 테이블·발송 시점·변수로 다시 검사한다. 사용 중인 템플릿과 레이아웃은
 * 삭제할 수 없다.
 */
@Component
class NotificationWriteHook implements SchemaWriteHook {

  private static final Set<String> SEND_WHEN =
      Set.of(Notification.RECORD, Notification.EVENT, Notification.CALLED);
  private static final Set<String> FREQUENCY =
      Set.of("on_match", "on_change", "first_only", "every");
  private static final Set<String> VARIABLE_TYPES =
      Set.of("string", "integer", "boolean", "date_time");
  private static final Pattern VARIABLE_NAME = Pattern.compile("^[a-z_][a-z0-9_]{0,39}$");
  private static final Set<String> CONTENT = Set.of("subject", "body");

  private final ObjectProvider<RecordService> records;
  private final DictionaryService dictionary;

  NotificationWriteHook(ObjectProvider<RecordService> records, DictionaryService dictionary) {
    this.records = records;
    this.dictionary = dictionary;
  }

  @Override
  public boolean supports(String table) {
    return Notification.TABLE.equals(table)
        || NotificationSender.TEMPLATE_TABLE.equals(table)
        || NotificationSender.LAYOUT_TABLE.equals(table)
        || TranslationService.TRANSLATED_TEXT.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData r = e.current();
    Map<String, TableMeta> tables = dictionary.tables(e.ctx().tenant());
    List<FieldError> errors = new ArrayList<>();
    switch (e.table().name()) {
      case Notification.TABLE -> notification(e.ctx(), r, tables, errors);
      case NotificationSender.TEMPLATE_TABLE -> template(r, tables, errors);
      case NotificationSender.LAYOUT_TABLE ->
          check(errors, "body", new TemplateRules(null, null, null, true, tables), text(r, "body"));
      default -> translation(e.ctx(), r, tables, errors);
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  @Override
  public void afterSave(Event e) {
    if (e.operation() != Operation.DELETE) {
      return;
    }
    String table = e.table().name();
    String using =
        NotificationSender.TEMPLATE_TABLE.equals(table)
            ? Notification.TABLE
            : NotificationSender.LAYOUT_TABLE.equals(table)
                ? NotificationSender.TEMPLATE_TABLE
                : null;
    if (using == null) {
      return;
    }
    String field = Notification.TABLE.equals(using) ? "template" : "layout";
    List<RecordData> rows =
        records
            .getObject()
            .query(
                RecordContext.system(e.ctx().tenant()),
                using,
                EncodedQuery.parse(field + "=" + e.previous().sysId() + "^ORDERBYname"),
                1,
                0,
                DisplayMode.FALSE)
            .rows();
    if (!rows.isEmpty()) {
      throw new ApiException(
          org.springframework.http.HttpStatus.CONFLICT,
          "NOTIFICATION_IN_USE",
          Msg.of("server.notification.inUse", rows.getFirst().get("name")));
    }
  }

  private void notification(
      RecordContext ctx, RecordData r, Map<String, TableMeta> tables, List<FieldError> errors) {
    String when = text(r, "send_when").isEmpty() ? Notification.RECORD : text(r, "send_when");
    if (!SEND_WHEN.contains(when)) {
      errors.add(new FieldError("send_when", Msg.of("server.notification.sendWhen")));
      return;
    }
    TableMeta table = null;
    String tableName = text(r, "table_name");
    if (!tableName.isEmpty()) {
      table = tables.get(tableName);
      if (table == null) {
        errors.add(new FieldError("table_name", Msg.of("server.notification.table", tableName)));
        return;
      }
    } else if (Notification.RECORD.equals(when)) {
      errors.add(new FieldError("table_name", Msg.of("server.notification.tableRequired")));
      return;
    }
    if (Notification.RECORD.equals(when)) {
      if (!bool(r, "action_insert", true) && !bool(r, "action_update", false)) {
        errors.add(new FieldError("action_insert", Msg.of("server.notification.action")));
      }
      String frequency = text(r, "frequency").isEmpty() ? "on_match" : text(r, "frequency");
      if (!FREQUENCY.contains(frequency)) {
        errors.add(new FieldError("frequency", Msg.of("server.notification.frequency")));
      }
      List<String> watched = Notification.list(r.get("change_fields"));
      if ("on_change".equals(frequency) && watched.isEmpty()) {
        errors.add(new FieldError("change_fields", Msg.of("server.notification.changeFields", "")));
      }
      for (String f : watched) {
        if (table.activeField(f).filter(m -> m.type().hasColumn()).isEmpty()) {
          errors.add(
              new FieldError("change_fields", Msg.of("server.notification.changeFields", f)));
          break;
        }
      }
    }
    if (Notification.EVENT.equals(when)) {
      String event = text(r, "event_name");
      if (event.isEmpty() || !registered(ctx, event)) {
        errors.add(new FieldError("event_name", Msg.of("server.notification.event")));
      }
    } else if (bool(r, "event_parm1", false) || bool(r, "event_parm2", false)) {
      errors.add(new FieldError("event_parm1", Msg.of("server.notification.eventOnly")));
    }
    if (!text(r, "condition").isBlank()) {
      if (table == null || Notification.CALLED.equals(when)) {
        errors.add(new FieldError("condition", Msg.of("server.notification.condition")));
      } else {
        try {
          EncodedQuery.parse(text(r, "condition"));
        } catch (ApiException ex) {
          errors.add(new FieldError("condition", ex.msg()));
        }
      }
    }
    if (r.get("weight") instanceof Integer w && w < 0) {
      errors.add(new FieldError("weight", Msg.of("server.notification.weight")));
    }
    recipients(ctx, r, table, tables, errors);
    Set<String> declared = variables(r, when, errors);
    content(ctx, r, table, when, declared, tables, errors);
  }

  private void recipients(
      RecordContext ctx,
      RecordData r,
      TableMeta table,
      Map<String, TableMeta> tables,
      List<FieldError> errors) {
    for (String path : Notification.list(r.get("recipient_fields"))) {
      FieldMeta last =
          table == null
              ? null
              : FieldPaths.resolve(table, path, tables).map(List::getLast).orElse(null);
      if (last == null
          || !(NotificationRecipients.USER_TABLE.equals(last.reference())
              || NotificationRecipients.GROUP_TABLE.equals(last.reference()))) {
        errors.add(
            new FieldError("recipient_fields", Msg.of("server.notification.recipientField", path)));
        break;
      }
    }
    // 화면 저장만 검사한다. 이관은 대상 환경에 사용자가 아직 없을 수 있다 (예약 작업의 실행 사용자와 같음)
    if (ctx.packageApply() || ctx.captureMode() == CaptureMode.NONE) {
      return;
    }
    missing(
            ctx,
            NotificationRecipients.USER_TABLE,
            "user_name",
            Notification.list(r.get("recipient_users")))
        .ifPresent(n ->
            errors.add(
                new FieldError("recipient_users", Msg.of("server.notification.unknownUser", n))));
    missing(
            ctx,
            NotificationRecipients.GROUP_TABLE,
            "name",
            Notification.list(r.get("recipient_groups")))
        .ifPresent(n ->
            errors.add(
                new FieldError("recipient_groups", Msg.of("server.notification.unknownGroup", n))));
  }

  /** 선언한 변수 이름. 선언이 잘못됐으면 오류를 더하고 빈 집합 */
  private static Set<String> variables(RecordData r, String when, List<FieldError> errors) {
    List<Notification.Variable> list;
    try {
      list = Notification.variables(text(r, "variables"));
    } catch (RuntimeException ex) {
      errors.add(new FieldError("variables", Msg.of("server.notification.variables", "")));
      return Set.of();
    }
    if (!list.isEmpty() && !Notification.CALLED.equals(when)) {
      errors.add(new FieldError("variables", Msg.of("server.notification.variablesCalledOnly")));
      return Set.of();
    }
    Set<String> names = new HashSet<>();
    for (Notification.Variable v : list) {
      if (!VARIABLE_NAME.matcher(v.name()).matches()
          || !names.add(v.name())
          || !VARIABLE_TYPES.contains(v.type())
          || (v.defaultValue() != null
              && !NotificationService.validType(v.type(), v.defaultValue()))) {
        errors.add(new FieldError("variables", Msg.of("server.notification.variables", v.name())));
        return Set.of();
      }
    }
    return names;
  }

  /** 알림의 제목·본문과 연결한 템플릿을 알림 기준으로 검사한다 */
  private void content(
      RecordContext ctx,
      RecordData r,
      TableMeta table,
      String when,
      Set<String> declared,
      Map<String, TableMeta> tables,
      List<FieldError> errors) {
    TemplateRules rules = new TemplateRules(table, when, declared, false, tables);
    String subject = text(r, "subject");
    String body = text(r, "body");
    check(errors, "subject", rules, subject);
    check(errors, "body", rules, body);
    if (r.get("template") instanceof UUID id) {
      RecordData template =
          records
              .getObject()
              .get(
                  RecordContext.system(ctx.tenant()),
                  NotificationSender.TEMPLATE_TABLE,
                  id,
                  DisplayMode.FALSE)
              .orElse(null);
      if (template == null) {
        errors.add(new FieldError("template", Msg.of("server.notification.template")));
        return;
      }
      String own = text(template, "table_name");
      if (!own.isEmpty() && (table == null || !table.hierarchy().contains(own))) {
        errors.add(new FieldError("template", Msg.of("server.notification.templateTable")));
        return;
      }
      if (subject.isBlank()) {
        subject = text(template, "subject");
        rules.check(subject).ifPresent(m -> errors.add(new FieldError("template", m)));
      }
      if (body.isBlank()) {
        body = text(template, "body");
        rules.check(body).ifPresent(m -> errors.add(new FieldError("template", m)));
      }
    }
    if (subject.isBlank()) {
      errors.add(new FieldError("subject", Msg.of("server.notification.subjectRequired")));
    }
    if (body.isBlank()) {
      errors.add(new FieldError("body", Msg.of("server.notification.bodyRequired")));
    }
  }

  private static void template(
      RecordData r, Map<String, TableMeta> tables, List<FieldError> errors) {
    String tableName = text(r, "table_name");
    TableMeta table = tableName.isEmpty() ? null : tables.get(tableName);
    if (!tableName.isEmpty() && table == null) {
      errors.add(new FieldError("table_name", Msg.of("server.notification.table", tableName)));
      return;
    }
    TemplateRules rules = new TemplateRules(table, null, null, false, tables);
    check(errors, "subject", rules, text(r, "subject"));
    check(errors, "body", rules, text(r, "body"));
  }

  /** 언어별 번역도 원문과 같은 규칙. 변수 선언과 발송 시점은 원문 레코드의 것을 쓴다 */
  private void translation(
      RecordContext ctx, RecordData r, Map<String, TableMeta> tables, List<FieldError> errors) {
    String table = text(r, "tablename");
    if (!CONTENT.contains(text(r, "fieldname"))
        || !(r.get("documentkey") instanceof UUID owner)
        || !(Notification.TABLE.equals(table)
            || NotificationSender.TEMPLATE_TABLE.equals(table)
            || NotificationSender.LAYOUT_TABLE.equals(table))) {
      return;
    }
    RecordData source =
        records
            .getObject()
            .get(RecordContext.system(ctx.tenant()), table, owner, DisplayMode.FALSE)
            .orElse(null);
    TemplateRules rules;
    if (NotificationSender.LAYOUT_TABLE.equals(table)) {
      rules = new TemplateRules(null, null, null, true, tables);
    } else if (NotificationSender.TEMPLATE_TABLE.equals(table) || source == null) {
      rules =
          new TemplateRules(
              source == null ? null : tables.get(text(source, "table_name")),
              null,
              null,
              false,
              tables);
    } else {
      Set<String> declared = new HashSet<>();
      try {
        Notification.variables(text(source, "variables")).forEach(v -> declared.add(v.name()));
      } catch (RuntimeException ignored) {
        // 원문 저장이 검사한다
      }
      rules =
          new TemplateRules(
              tables.get(text(source, "table_name")),
              text(source, "send_when"),
              declared,
              false,
              tables);
    }
    check(errors, "value", rules, text(r, "value"));
  }

  private static void check(
      List<FieldError> errors, String field, TemplateRules rules, String source) {
    rules.check(source).ifPresent(m -> errors.add(new FieldError(field, m)));
  }

  private boolean registered(RecordContext ctx, String event) {
    return records
            .getObject()
            .count(RecordContext.system(ctx.tenant()), "sysevent_register", eq("name", event))
        > 0;
  }

  /** 없는 이름 하나 */
  private Optional<String> missing(
      RecordContext ctx, String table, String column, List<String> names) {
    for (String name : names) {
      if (records.getObject().count(RecordContext.system(ctx.tenant()), table, eq(column, name))
          == 0) {
        return Optional.of(name);
      }
    }
    return Optional.empty();
  }

  /** 값은 입력이므로 쿼리 문자열로 조립하지 않는다 */
  private static EncodedQuery eq(String field, String value) {
    return new EncodedQuery(
        List.of(
            new EncodedQuery.Group(
                List.of(
                    new EncodedQuery.Clause(
                        List.of(new EncodedQuery.Condition(field, Operator.EQ, value)))))),
        List.of());
  }

  private static String text(RecordData r, String field) {
    return r.get(field) instanceof String s ? s : "";
  }

  private static boolean bool(RecordData r, String field, boolean fallback) {
    return r.get(field) instanceof Boolean b ? b : fallback;
  }
}
