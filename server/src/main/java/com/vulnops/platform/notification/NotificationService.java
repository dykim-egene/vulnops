package com.vulnops.platform.notification;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.Operator;
import com.vulnops.tenant.TenantKey;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * {@code called} 알림 호출 (P-12 §B.5.1). 워크플로우의 알림 전송 액션(M8.4d)과 결재(M8.3a)가 쓴다. 호출한 쪽의 트랜잭션에서 메일을 만들어
 * 저장하고 발송 결과는 기다리지 않는다.
 */
@Service
public class NotificationService {

  /**
   * @param sent 알림이 꺼져 있으면 false (보내지 않고 흐름은 계속한다)
   * @param emails 만든 메일 (건너뛴 메일 포함)
   */
  public record CallResult(boolean sent, List<UUID> emails) {}

  private final RecordService records;
  private final DictionaryService dictionary;
  private final NotificationSender sender;
  private final NotificationRecipients recipients;

  NotificationService(
      RecordService records,
      DictionaryService dictionary,
      NotificationSender sender,
      NotificationRecipients recipients) {
    this.recipients = recipients;
    this.records = records;
    this.dictionary = dictionary;
    this.sender = sender;
  }

  /**
   * @param name 알림 이름
   * @param tableName 대상 레코드의 테이블 (없으면 null)
   * @param users 알림의 수신자에 더할 사용자
   * @param groups 알림의 수신자에 더할 그룹 (구성원 각자에게 보낸다)
   * @param variables 알림이 선언한 변수의 값
   */
  public CallResult call(
      RecordContext ctx,
      String name,
      String tableName,
      UUID document,
      Collection<UUID> users,
      Collection<UUID> groups,
      Map<String, Object> variables) {
    RecordContext system = RecordContext.system(ctx.tenant());
    RecordData row = find(system, name);
    Notification n = Notification.of(row);
    if (!Notification.CALLED.equals(n.sendWhen())) {
      throw RecordErrors.badRequest(
          "NOTIFICATION_NOT_CALLED", Msg.of("server.notification.notCalled", name));
    }
    TableMeta table = null;
    if (n.tableName() != null) {
      table = tableName == null ? null : dictionary.table(ctx.tenant(), tableName).orElse(null);
      if (table == null || document == null || !table.hierarchy().contains(n.tableName())) {
        throw RecordErrors.badRequest(
            "NOTIFICATION_RECORD",
            Msg.of("server.notification.recordRequired", name, n.tableName()));
      }
    }
    Map<String, String> values = values(n, variables == null ? Map.of() : variables);
    if (!n.active() || ctx.packageApply() || ctx.captureMode() == CaptureMode.NONE) {
      return new CallResult(false, List.of());
    }
    List<UUID> emails =
        sender.send(
            ctx.tenant(),
            ctx.actor(),
            List.of(n),
            new NotificationSender.Trigger(
                Notification.CALLED,
                table == null ? null : table.name(),
                table == null ? null : document,
                null,
                ctx.userSysId(),
                null,
                values,
                new LinkedHashSet<>(users == null ? List.of() : users),
                new LinkedHashSet<>(groups == null ? List.of() : groups)));
    return new CallResult(true, emails);
  }

  /**
   * 메일을 받을 수 있는 사람 가운데 대상 레코드를 읽을 수 있는 사람과, 그 사람이 읽은 값
   *
   * @param groups 구성원 각자를 더한다
   */
  public Map<UUID, RecordData> readers(
      TenantKey tenant,
      Collection<UUID> users,
      Collection<UUID> groups,
      String tableName,
      UUID document) {
    LinkedHashSet<UUID> ids = new LinkedHashSet<>(users);
    if (!groups.isEmpty()) {
      ids.addAll(recipients.members(tenant, new LinkedHashSet<>(groups)));
    }
    Map<UUID, RecordData> out = new LinkedHashMap<>();
    for (NotificationRecipients.Recipient r : recipients.load(tenant, ids)) {
      records
          .get(r.context(), tableName, document, DisplayMode.FALSE)
          .ifPresent(seen -> out.put(r.sysId(), seen));
    }
    return out;
  }

  private RecordData find(RecordContext system, String name) {
    // 이름은 호출한 쪽이 준 값이므로 쿼리 문자열로 조립하지 않는다
    EncodedQuery query =
        new EncodedQuery(
            List.of(
                new EncodedQuery.Group(
                    List.of(
                        new EncodedQuery.Clause(
                            List.of(new EncodedQuery.Condition("name", Operator.EQ, name)))))),
            List.of());
    return records.query(system, Notification.TABLE, query, 1, 0, DisplayMode.FALSE).rows().stream()
        .findFirst()
        .orElseThrow(() ->
            RecordErrors.badRequest(
                "NOTIFICATION_NOT_FOUND", Msg.of("server.notification.notFound", name)));
  }

  /** 선언한 변수만 받는다. 빠진 값은 기본값, 필수인데 없으면 거부한다 */
  static Map<String, String> values(Notification n, Map<String, Object> given) {
    Map<String, String> out = new LinkedHashMap<>();
    for (String key : given.keySet()) {
      if (n.variables().stream().noneMatch(v -> v.name().equals(key))) {
        throw RecordErrors.badRequest(
            "NOTIFICATION_VARIABLE", Msg.of("server.notification.variableUnknown", key));
      }
    }
    for (Notification.Variable v : n.variables()) {
      Object value = given.get(v.name());
      String text = value == null ? v.defaultValue() : value.toString();
      if (text == null || text.isEmpty()) {
        if (v.mandatory()) {
          throw RecordErrors.badRequest(
              "NOTIFICATION_VARIABLE", Msg.of("server.notification.variableMissing", v.name()));
        }
        continue;
      }
      if (!validType(v.type(), text)) {
        throw RecordErrors.badRequest(
            "NOTIFICATION_VARIABLE",
            Msg.of("server.notification.variableType", v.name(), v.type()));
      }
      out.put(v.name(), text);
    }
    return out;
  }

  static boolean validType(String type, String text) {
    try {
      switch (type) {
        case "integer" -> Long.parseLong(text.trim());
        case "boolean" -> {
          if (!text.equals("true") && !text.equals("false")) {
            return false;
          }
        }
        case "date_time" -> OffsetDateTime.parse(text.trim());
        default -> {}
      }
      return true;
    } catch (NumberFormatException | DateTimeParseException e) {
      return false;
    }
  }
}
