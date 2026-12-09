package com.vulnops.platform.notification;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.DisplayValueResolver;
import com.vulnops.platform.record.FieldPaths;
import com.vulnops.platform.record.HtmlSanitizer;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.tenant.TenantJdbc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * 수신자 한 명이 받을 제목과 본문 (P-12 §B.4.3). 그 사람의 권한·언어·시간대로 값을 읽는다. 읽을 수 없는 필드는 빈칸이고, 값은 HTML로 해석되지 않게 바꿔
 * 넣는다.
 */
@Component
class MailRenderer {

  static final String SETTINGS_PATH = "/app/my-notifications";
  static final Set<String> HTML_TYPES = Set.of("html", "translated_html");

  /** 수신자 언어로 읽은 제목·본문·레이아웃 */
  record Content(MailTemplate subject, MailTemplate body, MailTemplate layout) {}

  record Rendered(String subject, String html, String text) {}

  /**
   * 발송 계기와 대상 레코드. 수신자마다 같다.
   *
   * @param table 대상 레코드의 테이블 (없으면 null)
   * @param current ACL 없이 읽은 대상 레코드 (없으면 null)
   * @param previous 저장 전 값 ({@code record} 알림의 수정만)
   * @param baseUrl 링크에 쓸 주소 (없으면 null, 링크를 넣지 않는다)
   */
  record Source(
      TableMeta table,
      RecordData current,
      RecordData previous,
      UUID actor,
      NotificationSender.Event event,
      Map<String, String> variables,
      String baseUrl) {}

  private final RecordService records;
  private final DictionaryService dictionary;
  private final DisplayValueResolver displayValues;
  private final TranslationService translations;
  private final TenantJdbc tenantJdbc;

  MailRenderer(
      RecordService records,
      DictionaryService dictionary,
      DisplayValueResolver displayValues,
      TranslationService translations,
      TenantJdbc tenantJdbc) {
    this.records = records;
    this.dictionary = dictionary;
    this.displayValues = displayValues;
    this.translations = translations;
    this.tenantJdbc = tenantJdbc;
  }

  /** 수신자가 대상 레코드를 읽을 수 없으면 empty */
  Optional<Rendered> render(Content content, Source source, NotificationRecipients.Recipient to) {
    Values values = new Values(source, to.context(), to.sysId());
    if (source.current() != null && values.record == null) {
      return Optional.empty();
    }
    List<MailTemplate.Var> used = new ArrayList<>(content.subject().variables());
    used.addAll(content.body().variables());
    values.prepare(used);
    String subject = content.subject().render(v -> values.value(v, false), s -> s);
    String body = content.body().render(v -> values.value(v, true), s -> s);
    String html =
        content.layout() == null || content.layout().isEmpty()
            ? body
            : content
                .layout()
                .render(v -> "body".equals(v.path()) ? body : values.value(v, true), s -> s);
    html = html + footer(source, to.context());
    return Optional.of(new Rendered(subject, html, toText(html)));
  }

  /** 모든 알림 메일 아래의 내 알림 설정 링크 (P-12 §B.6). 로그인 없이 끄는 링크는 두지 않는다 */
  private String footer(Source source, RecordContext reader) {
    if (source.baseUrl() == null) {
      return "";
    }
    String url = HtmlUtils.htmlEscape(source.baseUrl() + SETTINGS_PATH);
    return "<hr><p><a href=\""
        + url
        + "\">"
        + HtmlUtils.htmlEscape(
            translations.message(reader, Msg.of("server.notification.settingsLink")))
        + "</a></p>";
  }

  /** 일반 텍스트 본문. 링크 주소는 글자 뒤에 괄호로 적는다 */
  static String toText(String html) {
    Document doc = Jsoup.parseBodyFragment(html);
    doc.outputSettings().prettyPrint(false);
    for (Element a : doc.select("a[href]")) {
      String href = a.attr("href");
      if (!href.isEmpty() && !a.text().equals(href)) {
        a.appendText(" (" + href + ")");
      }
    }
    for (Element br : doc.select("br")) {
      br.after(new TextNode("\n"));
    }
    for (Element e : doc.select("p, div, h1, h2, h3, h4, h5, h6, li, tr, table, blockquote, pre")) {
      e.before(new TextNode("\n"));
      e.after(new TextNode("\n"));
    }
    for (Element cell : doc.select("td, th")) {
      cell.after(new TextNode("\t"));
    }
    String text = doc.body().wholeText().replace("\r", "");
    StringBuilder out = new StringBuilder();
    int blank = 0;
    for (String line : text.split("\n", -1)) {
      String l = line.strip();
      if (l.isEmpty()) {
        if (++blank > 1 || out.isEmpty()) {
          continue;
        }
      } else {
        blank = 0;
      }
      out.append(l).append('\n');
    }
    return out.toString().strip();
  }

  /** 수신자 한 명의 변수 값 */
  private final class Values {

    private final Source source;
    private final RecordContext ctx;
    private final UUID recipient;
    private final Map<String, TableMeta> tables;
    private final RecordData record;
    private RecordData previousDisplay;
    private final Map<String, RecordData> users = new HashMap<>();

    Values(Source source, RecordContext ctx, UUID recipient) {
      this.source = source;
      this.ctx = ctx;
      this.recipient = recipient;
      this.tables = dictionary.tables(ctx.tenant());
      this.record =
          source.current() == null
              ? null
              : records
                  .get(ctx, source.table().name(), source.current().sysId(), DisplayMode.ALL)
                  .orElse(null);
    }

    /** 참조를 따라가는 값을 한꺼번에 읽는다 */
    void prepare(List<MailTemplate.Var> used) {
      Set<String> walks = new LinkedHashSet<>();
      Map<String, Set<String>> userWalks = new HashMap<>();
      for (MailTemplate.Var v : used) {
        switch (v.root()) {
          case "actor", "recipient" -> {
            if (FieldPaths.isDotWalk(v.rest())) {
              userWalks.computeIfAbsent(v.root(), k -> new LinkedHashSet<>()).add(v.rest());
            }
          }
          case "previous", "changes", "record", "event", "var", "settings", "body" -> {}
          default -> {
            if (FieldPaths.isDotWalk(v.path())) {
              walks.add(v.path());
            }
          }
        }
      }
      if (record != null && !walks.isEmpty()) {
        records.resolvePaths(
            ctx, source.table(), List.of(record), List.copyOf(walks), DisplayMode.ALL);
      }
      userWalks.forEach((root, paths) -> {
        RecordData u = user(root);
        if (u != null) {
          records.resolvePaths(
              ctx,
              tables.get(NotificationRecipients.USER_TABLE),
              List.of(u),
              List.copyOf(paths),
              DisplayMode.ALL);
        }
      });
    }

    String value(MailTemplate.Var v, boolean html) {
      return switch (v.root()) {
        case "record" -> recordValue(v.rest(), html);
        case "previous" -> previous(v, html);
        case "changes" -> html ? changes() : "";
        case "actor", "recipient" -> {
          RecordData u = user(v.root());
          yield u == null
              ? ""
              : field(tables.get(NotificationRecipients.USER_TABLE), u, v.rest(), v.raw(), html);
        }
        case "event" -> text(event(v.rest()), html);
        case "var" -> text(source.variables().get(v.rest()), html);
        case "settings" ->
            source.baseUrl() == null ? "" : text(source.baseUrl() + SETTINGS_PATH, html);
        default -> record == null ? "" : field(source.table(), record, v.path(), v.raw(), html);
      };
    }

    private RecordData user(String root) {
      UUID id = "actor".equals(root) ? source.actor() : recipient;
      if (id == null) {
        return null;
      }
      return users.computeIfAbsent(
          root,
          k ->
              records
                  .get(ctx, NotificationRecipients.USER_TABLE, id, DisplayMode.ALL)
                  .orElse(null));
    }

    private String event(String part) {
      NotificationSender.Event e = source.event();
      if (e == null) {
        return null;
      }
      return switch (part) {
        case "name" -> e.name();
        case "parm1" -> e.parm1();
        case "parm2" -> e.parm2();
        default -> null;
      };
    }

    private String recordValue(String part, boolean html) {
      if (record == null || source.baseUrl() == null) {
        return "url".equals(part) || !html ? "" : HtmlUtils.htmlEscape(label());
      }
      String url = source.baseUrl() + "/app/" + source.table().name() + "/" + record.sysId();
      if ("url".equals(part)) {
        return text(url, html);
      }
      if (!html) {
        return label() + " (" + url + ")";
      }
      return "<a href=\""
          + HtmlUtils.htmlEscape(url)
          + "\">"
          + HtmlUtils.htmlEscape(label())
          + "</a>";
    }

    private String label() {
      if (record == null) {
        return "";
      }
      return source
          .table()
          .displayField()
          .filter(f -> record.has(f.element()))
          .map(f -> display(record, f.element(), false))
          .filter(s -> s != null && !s.isEmpty())
          .orElse(record.sysId().toString());
    }

    /** 값이 있는 필드를 읽을 수 있을 때만 이전 값을 보여 준다 */
    private String previous(MailTemplate.Var v, boolean html) {
      String element = v.rest();
      if (source.previous() == null || record == null || !record.has(element)) {
        return "";
      }
      return field(source.table(), previousDisplay(), element, v.raw(), html);
    }

    private RecordData previousDisplay() {
      if (previousDisplay == null) {
        RecordData copy = new RecordData(source.table().name(), source.previous().values());
        copy.put("sys_id", record.sysId());
        tenantJdbc.inTenant(
            ctx.tenant(),
            jdbc -> {
              displayValues.resolve(ctx, jdbc, source.table(), List.of(copy), tables::get);
              return null;
            });
        previousDisplay = copy;
      }
      return previousDisplay;
    }

    /** 바뀐 필드 표: 읽을 수 있는 필드만 */
    private String changes() {
      if (source.previous() == null || record == null) {
        return "";
      }
      RecordData before = previousDisplay();
      StringBuilder rows = new StringBuilder();
      for (FieldMeta f : source.table().allFields()) {
        if (!f.active()
            || !f.type().hasColumn()
            || f.type().isSecret()
            || f.isSystem()
            || !record.has(f.element())
            || NotificationTrigger.same(
                source.previous().get(f.element()), source.current().get(f.element()))) {
          continue;
        }
        rows.append("<tr><td>")
            .append(HtmlUtils.htmlEscape(translations.fieldLabel(ctx, source.table(), f)))
            .append("</td><td>")
            .append(cell(f, before))
            .append("</td><td>")
            .append(cell(f, record))
            .append("</td></tr>");
      }
      if (rows.isEmpty()) {
        return "";
      }
      return "<table><tr><th>"
          + HtmlUtils.htmlEscape(
              translations.message(ctx, Msg.of("server.notification.changes.field")))
          + "</th><th>"
          + HtmlUtils.htmlEscape(
              translations.message(ctx, Msg.of("server.notification.changes.before")))
          + "</th><th>"
          + HtmlUtils.htmlEscape(
              translations.message(ctx, Msg.of("server.notification.changes.after")))
          + "</th></tr>"
          + rows
          + "</table>";
    }

    private String cell(FieldMeta f, RecordData r) {
      if (HTML_TYPES.contains(f.internalType())) {
        return HtmlUtils.htmlEscape(toText(sanitized(display(r, f.element(), false))));
      }
      return HtmlUtils.htmlEscape(nullToEmpty(display(r, f.element(), false)));
    }

    private String field(TableMeta table, RecordData r, String path, boolean raw, boolean html) {
      if (table == null || r == null || !r.has(path)) {
        return "";
      }
      FieldMeta last = FieldPaths.resolve(table, path, tables).map(List::getLast).orElse(null);
      if (last == null || last.type().isSecret()) {
        return "";
      }
      String value = display(r, path, raw);
      if (HTML_TYPES.contains(last.internalType()) && !raw) {
        String clean = sanitized(value);
        return html ? clean : toText(clean);
      }
      return text(value, html);
    }

    private static String display(RecordData r, String path, boolean raw) {
      Object v = r.get(path);
      if (v == null) {
        return null;
      }
      return raw ? v.toString() : r.displayValue(path).orElse(v.toString());
    }
  }

  private static String sanitized(String html) {
    return html == null || html.isEmpty() ? "" : HtmlSanitizer.sanitize(html);
  }

  private static String text(String value, boolean html) {
    if (value == null) {
      return "";
    }
    return html ? HtmlUtils.htmlEscape(value) : value;
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
  }
}
