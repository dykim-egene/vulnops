package com.vulnops.platform.notification;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 알림 편집 화면의 변수 선택기와 미리보기 (P-12 §B.8). admin만. */
@Service
class NotificationAdminService {

  /**
   * 넣을 수 있는 변수 하나.
   *
   * @param variable 넣을 글자 ({@code ${…}})
   * @param group {@code record}, {@code previous}, {@code changes}, {@code link}, {@code actor},
   *     {@code recipient}, {@code event}, {@code var}, {@code settings}, {@code layout}
   */
  record Variable(String variable, String label, String group) {}

  /**
   * @param displayField 미리보기에서 레코드를 고를 때 검색할 필드 (테이블이 없으면 null)
   */
  record Variables(String table, String displayField, List<Variable> variables) {}

  record PreviewRequest(UUID notification, UUID template, UUID document, UUID recipient) {}

  private static final int MAX_REFERENCE_FIELDS = 60;

  private final RecordService records;
  private final DictionaryService dictionary;
  private final TranslationService translations;
  private final NotificationSender sender;
  private final NotificationRecipients recipients;

  NotificationAdminService(
      RecordService records,
      DictionaryService dictionary,
      TranslationService translations,
      NotificationSender sender,
      NotificationRecipients recipients) {
    this.records = records;
    this.dictionary = dictionary;
    this.translations = translations;
    this.sender = sender;
    this.recipients = recipients;
  }

  /**
   * 저장하기 전의 편집 값으로 계산한다.
   *
   * @param sendWhen 발송 시점 (템플릿이면 null: 시점별 변수를 모두 보여 준다)
   * @param declared 선언한 변수 이름 ({@code called} 알림)
   * @param layout 레이아웃 편집이면 true
   */
  Variables variables(
      RecordContext ctx, String tableName, String sendWhen, List<String> declared, boolean layout) {
    Map<String, TableMeta> tables = dictionary.tables(ctx.tenant());
    TableMeta table = tableName == null || tableName.isBlank() ? null : tables.get(tableName);
    List<Variable> out = new ArrayList<>();
    if (layout) {
      out.add(new Variable("${body}", msg(ctx, "server.notification.var.body"), "layout"));
      out.add(
          new Variable(
              "${settings.url}", msg(ctx, "server.notification.var.settings"), "settings"));
      return new Variables(null, null, out);
    }
    TemplateRules rules = new TemplateRules(table, sendWhen, Set.copyOf(declared), false, tables);
    if (table != null) {
      for (FieldMeta f : fields(table)) {
        String label = translations.fieldLabel(ctx, table, f);
        out.add(new Variable("${" + f.element() + "}", label, "record"));
        TableMeta target = f.isReference() ? tables.get(f.reference()) : null;
        if (target != null) {
          fields(target).stream()
              .limit(MAX_REFERENCE_FIELDS)
              .forEach(r ->
                  out.add(
                      new Variable(
                          "${" + f.element() + "." + r.element() + "}",
                          label + " › " + translations.fieldLabel(ctx, target, r),
                          "record")));
        }
      }
      for (FieldMeta f : fields(table)) {
        add(
            out,
            rules,
            "${previous." + f.element() + "}",
            translations.fieldLabel(ctx, table, f),
            "previous");
      }

      add(out, rules, "${changes}", msg(ctx, "server.notification.var.changes"), "changes");
      add(out, rules, "${record.link}", msg(ctx, "server.notification.var.link"), "link");
      add(out, rules, "${record.url}", msg(ctx, "server.notification.var.url"), "link");
    }
    TableMeta users = tables.get(NotificationRecipients.USER_TABLE);
    for (String root : List.of("actor", "recipient")) {
      for (String element : List.of("name", "user_name", "email")) {
        users
            .activeField(element)
            .ifPresent(f ->
                add(
                    out,
                    rules,
                    "${" + root + "." + element + "}",
                    msg(
                            ctx,
                            "actor".equals(root)
                                ? "server.notification.var.actor"
                                : "server.notification.var.recipient")
                        + " › "
                        + translations.fieldLabel(ctx, users, f),
                    root));
      }
    }
    for (String part : List.of("name", "parm1", "parm2")) {
      add(out, rules, "${event." + part + "}", "event." + part, "event");
    }
    for (String name : declared) {
      add(out, rules, "${var." + name + "}", name, "var");
    }
    add(out, rules, "${settings.url}", msg(ctx, "server.notification.var.settings"), "settings");
    List<Variable> unique = out.stream().distinct().toList();
    return new Variables(
        table == null ? null : table.name(),
        table == null ? null : table.displayField().map(FieldMeta::element).orElse(null),
        unique);
  }

  NotificationSender.Preview preview(RecordContext ctx, PreviewRequest request) {
    if (request.recipient() == null
        || (request.notification() == null) == (request.template() == null)) {
      throw RecordErrors.badRequest(
          "INVALID_PARAMETER", Msg.of("server.notification.previewInput"));
    }
    RecordContext system = RecordContext.system(ctx.tenant());
    NotificationRecipients.Recipient to =
        recipients
            .preview(ctx.tenant(), request.recipient())
            .orElseThrow(() ->
                RecordErrors.badRequest(
                    "INVALID_PARAMETER", Msg.of("server.notification.previewRecipient")));
    Notification n = null;
    String tableName;
    if (request.notification() != null) {
      RecordData row =
          records
              .get(system, Notification.TABLE, request.notification(), DisplayMode.FALSE)
              .orElseThrow(RecordErrors::recordNotFound);
      n = Notification.of(row);
      tableName = n.tableName();
    } else {
      RecordData row =
          records
              .get(system, NotificationSender.TEMPLATE_TABLE, request.template(), DisplayMode.FALSE)
              .orElseThrow(RecordErrors::recordNotFound);
      tableName = row.get("table_name") instanceof String s && !s.isBlank() ? s : null;
    }
    try {
      return sender.preview(
          ctx.tenant(),
          n,
          request.template(),
          tableName,
          tableName == null ? null : request.document(),
          to);
    } catch (NotificationSender.MailTemplateException e) {
      throw RecordErrors.badRequest(
          "NOTIFICATION_TEMPLATE", Msg.of("server.notification.syntax", e.getMessage()));
    }
  }

  private static void add(
      List<Variable> out, TemplateRules rules, String variable, String label, String group) {
    if (allowed(rules, variable)) {
      out.add(new Variable(variable, label, group));
    }
  }

  private static boolean allowed(TemplateRules rules, String variable) {
    return rules.check(variable).isEmpty();
  }

  /** 변수로 쓸 수 있는 필드: 값이 있고 비밀이 아닌 필드, 이름 순 */
  private static List<FieldMeta> fields(TableMeta table) {
    return table.allFields().stream()
        .filter(f -> f.active() && f.type().hasColumn() && !f.type().isSecret())
        .sorted(Comparator.comparing(FieldMeta::element))
        .toList();
  }

  private String msg(RecordContext ctx, String key) {
    return translations.message(ctx, Msg.of(key));
  }
}
