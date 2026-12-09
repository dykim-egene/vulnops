package com.vulnops.platform.notification;

import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.mail.EmailRequest;
import com.vulnops.platform.mail.EmailService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantSite;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 알림을 메일로 만든다 (P-12 §B.5.2의 1). 수신자를 정하고 {@code weight}를 적용한 뒤 수신자마다 내용을 만들어 메일과 발송 작업을 호출자의 트랜잭션에
 * 저장한다. 알림 하나에 오류가 있어도 나머지는 보낸다.
 */
@Component
class NotificationSender {

  static final String SOURCE = "notification";
  static final String TEMPLATE_TABLE = "sysevent_email_template";
  static final String LAYOUT_TABLE = "sys_email_layout";
  static final String MAX_RECIPIENTS = "vulnops.mail.max_recipients";
  static final int DEFAULT_MAX_RECIPIENTS = 200;

  /** 알림을 일으킨 이벤트 */
  record Event(UUID sysId, String name, String parm1, String parm2) {}

  /**
   * 발송 계기.
   *
   * @param kind {@code record}, {@code event}, {@code called}
   * @param previous 저장 전 값 ({@code record}의 수정만)
   * @param actor 일을 일으킨 사용자 (없으면 null)
   * @param users 호출한 쪽이 정한 사용자
   * @param groups 호출한 쪽이 정한 그룹
   */
  record Trigger(
      String kind,
      String tableName,
      UUID document,
      RecordData previous,
      UUID actor,
      Event event,
      Map<String, String> variables,
      Set<UUID> users,
      Set<UUID> groups) {}

  private final RecordService records;
  private final DictionaryService dictionary;
  private final NotificationRecipients recipients;
  private final MailRenderer renderer;
  private final EmailService emails;
  private final SystemPropertyService properties;
  private final TenantSite site;
  private final SyslogWriter syslog;

  NotificationSender(
      RecordService records,
      DictionaryService dictionary,
      NotificationRecipients recipients,
      MailRenderer renderer,
      EmailService emails,
      SystemPropertyService properties,
      TenantSite site,
      SyslogWriter syslog) {
    this.records = records;
    this.dictionary = dictionary;
    this.recipients = recipients;
    this.renderer = renderer;
    this.emails = emails;
    this.properties = properties;
    this.site = site;
    this.syslog = syslog;
  }

  /**
   * @param actorName 메일을 만든 사람으로 남길 이름
   * @return 만든 메일 (건너뛴 메일 포함)
   */
  List<UUID> send(TenantKey tenant, String actorName, List<Notification> list, Trigger trigger) {
    RecordContext system = RecordContext.system(tenant, actorName);
    TableMeta table =
        trigger.tableName() == null
            ? null
            : dictionary.table(tenant, trigger.tableName()).orElse(null);
    if (trigger.tableName() != null && table == null) {
      return List.of(); // 그 사이 테이블이 삭제됐다
    }
    RecordData current = null;
    if (table != null && trigger.document() != null) {
      current =
          records.get(system, table.name(), trigger.document(), DisplayMode.FALSE).orElse(null);
      if (current == null) {
        return List.of(); // 그 사이 레코드가 삭제됐다
      }
    }
    int max = maxRecipients(tenant);
    Map<Notification, List<NotificationRecipients.Recipient>> targets = new LinkedHashMap<>();
    List<Notification> sorted =
        list.stream().sorted(Comparator.comparing(Notification::name)).toList();
    for (Notification n : sorted) {
      try {
        Set<UUID> ids =
            new java.util.LinkedHashSet<>(recipients.resolve(system, n, table, current, trigger));
        if (!n.mandatory()) {
          ids.removeAll(recipients.optedOut(tenant, n.sysId()));
        }
        List<NotificationRecipients.Recipient> to = recipients.load(tenant, ids);
        if (to.size() > max) {
          error(
              tenant, actorName, n, "Notification was not sent: more than " + max + " recipients");
          continue;
        }
        targets.put(n, new ArrayList<>(to));
      } catch (RuntimeException e) {
        error(
            tenant, actorName, n, "Recipients could not be found: " + e.getClass().getSimpleName());
      }
    }
    if (!Notification.CALLED.equals(trigger.kind())) {
      applyWeight(targets);
    }
    MailRenderer.Source source =
        new MailRenderer.Source(
            table,
            current,
            trigger.previous(),
            trigger.actor(),
            trigger.event(),
            trigger.variables(),
            site.baseUrlOf(tenant).orElse(null));
    List<UUID> out = new ArrayList<>();
    Map<String, MailRenderer.Content> contents = new HashMap<>();
    for (Map.Entry<Notification, List<NotificationRecipients.Recipient>> e : targets.entrySet()) {
      Notification n = e.getKey();
      try {
        for (NotificationRecipients.Recipient to : e.getValue()) {
          MailRenderer.Content content =
              contents.computeIfAbsent(
                  n.sysId() + "/" + to.context().language(), k -> content(tenant, n, to.context()));
          Optional<MailRenderer.Rendered> mail = renderer.render(content, source, to);
          EmailRequest request =
              new EmailRequest(
                  SOURCE,
                  n.sysId(),
                  table == null ? null : table.name(),
                  current == null ? null : current.sysId(),
                  to.sysId(),
                  to.email(),
                  mail.map(MailRenderer.Rendered::subject).orElse(n.name()),
                  mail.map(MailRenderer.Rendered::html).orElse(null),
                  mail.map(MailRenderer.Rendered::text).orElse(null));
          out.add(
              mail.isPresent()
                  ? emails.queue(system, request)
                  : emails.skip(system, request, "no_access"));
        }
      } catch (MailTemplateException ex) {
        error(tenant, actorName, n, "Notification template is invalid: " + ex.getMessage());
      }
    }
    return out;
  }

  /** 미리보기 결과. 보내지 않는다 */
  record Preview(String subject, String html, String text, String skipped) {}

  /**
   * 한 사람이 받을 내용을 만든다 (P-12 §B.8). 메일을 저장하지 않는다. 수정 전 값과 바뀐 필드는 비어 있고, 호출 변수는 선언의 예시 값을 쓴다.
   *
   * @param n 알림 (템플릿 미리보기면 null)
   * @param template 템플릿 미리보기의 템플릿 (알림이면 null)
   */
  Preview preview(
      TenantKey tenant,
      Notification n,
      UUID template,
      String tableName,
      UUID document,
      NotificationRecipients.Recipient to) {
    RecordContext system = RecordContext.system(tenant);
    TableMeta table = tableName == null ? null : dictionary.table(tenant, tableName).orElse(null);
    RecordData current = null;
    if (table != null && document != null) {
      current = records.get(system, table.name(), document, DisplayMode.FALSE).orElse(null);
    }
    Map<String, String> variables = new LinkedHashMap<>();
    Event event = null;
    if (n != null) {
      for (Notification.Variable v : n.variables()) {
        String value = v.example() != null ? v.example() : v.defaultValue();
        if (value != null) {
          variables.put(v.name(), value);
        }
      }
      if (n.eventName() != null) {
        event = new Event(null, n.eventName(), null, null);
      }
    }
    MailRenderer.Content content =
        n != null
            ? content(tenant, n, to.context())
            : templateContent(tenant, template, to.context());
    MailRenderer.Source source =
        new MailRenderer.Source(
            table, current, null, null, event, variables, site.baseUrlOf(tenant).orElse(null));
    return renderer
        .render(content, source, to)
        .map(r -> new Preview(r.subject(), r.html(), r.text(), null))
        .orElse(new Preview(null, null, null, "no_access"));
  }

  /** 한 사람에게 {@code weight}가 1 이상인 알림이 여럿이면 가장 큰 것 하나만 남긴다. 값이 같으면 이름 순으로 앞선 것이다. 0인 알림은 그대로 둔다. */
  static void applyWeight(Map<Notification, List<NotificationRecipients.Recipient>> targets) {
    Map<UUID, Notification> best = new HashMap<>();
    targets.forEach((n, to) -> {
      if (n.weight() < 1) {
        return;
      }
      for (NotificationRecipients.Recipient r : to) {
        Notification current = best.get(r.sysId());
        // targets는 이름 순이므로 같은 값이면 먼저 본 것이 남는다
        if (current == null || n.weight() > current.weight()) {
          best.put(r.sysId(), n);
        }
      }
    });
    targets.forEach((n, to) -> {
      if (n.weight() >= 1) {
        to.removeIf(r -> best.get(r.sysId()) != n);
      }
    });
  }

  /** 수신자 언어로 읽은 제목·본문. 알림에 쓴 것이 템플릿보다 우선한다 */
  private MailRenderer.Content content(TenantKey tenant, Notification n, RecordContext reader) {
    RecordContext language = reading(tenant, reader);
    RecordData def =
        records
            .get(language, Notification.TABLE, n.sysId(), DisplayMode.ALL)
            .orElseThrow(() -> new MailTemplateException("notification was deleted"));
    String subject = translated(def, "subject");
    String body = translated(def, "body");
    String layout = null;
    if (n.template() != null) {
      RecordData template =
          records.get(language, TEMPLATE_TABLE, n.template(), DisplayMode.ALL).orElse(null);
      if (template != null) {
        subject = subject == null ? translated(template, "subject") : subject;
        body = body == null ? translated(template, "body") : body;
        if (template.get("layout") instanceof UUID id) {
          layout =
              records
                  .get(language, LAYOUT_TABLE, id, DisplayMode.ALL)
                  .map(l -> translated(l, "body"))
                  .orElse(null);
        }
      }
    }
    return new MailRenderer.Content(parse(subject), parse(body), parse(layout));
  }

  private MailRenderer.Content templateContent(TenantKey tenant, UUID id, RecordContext reader) {
    RecordContext language = reading(tenant, reader);
    RecordData template =
        records
            .get(language, TEMPLATE_TABLE, id, DisplayMode.ALL)
            .orElseThrow(() -> new MailTemplateException("template was deleted"));
    String layout = null;
    if (template.get("layout") instanceof UUID l) {
      layout =
          records
              .get(language, LAYOUT_TABLE, l, DisplayMode.ALL)
              .map(r -> translated(r, "body"))
              .orElse(null);
    }
    return new MailRenderer.Content(
        parse(translated(template, "subject")), parse(translated(template, "body")), parse(layout));
  }

  /** 수신자 언어로 정의를 읽는 플랫폼 컨텍스트 */
  private static RecordContext reading(TenantKey tenant, RecordContext reader) {
    return new RecordContext(
        tenant,
        null,
        RecordContext.SYSTEM_USER,
        Set.of(),
        true,
        CaptureMode.CURRENT,
        false,
        null,
        reader.language(),
        reader.timeZone());
  }

  private static String translated(RecordData r, String element) {
    if (!(r.get(element) instanceof String s) || s.isBlank()) {
      return null;
    }
    return r.displayValue(element).orElse(s);
  }

  private static MailTemplate parse(String source) {
    try {
      return MailTemplate.parse(source);
    } catch (MailTemplate.SyntaxException e) {
      throw new MailTemplateException(e.getMessage());
    }
  }

  private int maxRecipients(TenantKey tenant) {
    return properties
        .get(tenant, MAX_RECIPIENTS)
        .map(SystemPropertyService.Property::value)
        .flatMap(NotificationSender::positive)
        .orElse(DEFAULT_MAX_RECIPIENTS);
  }

  private static Optional<Integer> positive(String value) {
    try {
      int v = Integer.parseInt(value.trim());
      return v > 0 ? Optional.of(v) : Optional.empty();
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
  }

  private void error(TenantKey tenant, String actor, Notification n, String message) {
    syslog.write(
        tenant,
        actor,
        List.of(
            new SyslogWriter.Entry(
                SyslogWriter.Level.ERROR,
                Notification.TABLE + ":" + n.name(),
                Notification.TABLE,
                n.sysId(),
                message)));
  }

  /** 이관으로 들어온 잘못된 템플릿 (화면 저장은 검사한다) */
  static final class MailTemplateException extends RuntimeException {
    MailTemplateException(String message) {
      super(message);
    }
  }
}
