package com.vulnops.platform.notification;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.FieldPaths;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 템플릿의 변수가 쓰는 곳에서 쓸 수 있는지 (P-12 §B.4.2). 없는 필드, 비밀 필드, 선언하지 않은 변수, 발송 시점에 맞지 않는 변수를 거부한다.
 *
 * @param table 대상 테이블 (없으면 레코드 변수를 쓸 수 없다)
 * @param sendWhen 발송 시점. null이면 정하지 않은 템플릿이라 시점별 변수를 모두 허용한다
 * @param variables 선언한 변수. null이면 정하지 않은 템플릿이라 모두 허용한다
 * @param layout 레이아웃이면 {@code body}와 {@code settings.url}만 쓴다
 */
record TemplateRules(
    TableMeta table,
    String sendWhen,
    Set<String> variables,
    boolean layout,
    Map<String, TableMeta> tables) {

  private static final Set<String> EVENT_PARTS = Set.of("name", "parm1", "parm2");

  /** 첫 번째 문제 */
  Optional<Msg> check(String source) {
    MailTemplate template;
    try {
      template = MailTemplate.parse(source);
    } catch (MailTemplate.SyntaxException e) {
      return Optional.of(Msg.of("server.notification.syntax", e.getMessage()));
    }
    boolean hasBody = false;
    for (MailTemplate.Var v : template.variables()) {
      if (layout && "body".equals(v.path())) {
        hasBody = true;
        continue;
      }
      if (!allowed(v)) {
        return Optional.of(Msg.of("server.notification.variable", "${" + v.path() + "}"));
      }
    }
    if (layout && !hasBody) {
      return Optional.of(Msg.of("server.notification.layoutBody"));
    }
    return Optional.empty();
  }

  private boolean allowed(MailTemplate.Var v) {
    String rest = v.rest();
    if (layout) {
      return "settings.url".equals(v.path());
    }
    return switch (v.root()) {
      case "body" -> false;
      case "settings" -> "url".equals(rest);
      case "record" -> table != null && ("url".equals(rest) || "link".equals(rest));
      case "previous" ->
          at(Notification.RECORD)
              && table != null
              && !rest.isEmpty()
              && !FieldPaths.isDotWalk(rest)
              && field(table, rest);
      case "changes" -> rest.isEmpty() && at(Notification.RECORD) && table != null;
      case "actor", "recipient" ->
          !rest.isEmpty() && field(tables.get(NotificationRecipients.USER_TABLE), rest);
      case "event" -> at(Notification.EVENT) && EVENT_PARTS.contains(rest);
      case "var" ->
          at(Notification.CALLED)
              && !rest.isEmpty()
              && !FieldPaths.isDotWalk(rest)
              && (variables == null || variables.contains(rest));
      default -> table != null && field(table, v.path());
    };
  }

  private boolean at(String when) {
    return sendWhen == null || sendWhen.equals(when);
  }

  private boolean field(TableMeta t, String path) {
    if (t == null) {
      return false;
    }
    List<FieldMeta> chain = FieldPaths.resolve(t, path, tables).orElse(null);
    return chain != null
        && !chain.getLast().type().isSecret()
        && chain.getLast().type().hasColumn();
  }
}
