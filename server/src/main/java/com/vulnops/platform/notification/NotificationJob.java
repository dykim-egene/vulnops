package com.vulnops.platform.notification;

import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordSnapshots;
import com.vulnops.platform.script.ScriptConditions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 저장 한 번 또는 이벤트 하나에 맞는 알림을 메일로 만든다 (P-12 §B.5.2의 1). 메일과 발송 작업을 처리 표시와 한 트랜잭션에 저장하므로 다시 실행해도 메일이 두
 * 번 만들어지지 않는다.
 */
@Component
class NotificationJob implements JobHandler {

  static final String TYPE = "notification";
  static final String GROUP_PREFIX = "notification:";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final NotificationCache cache;
  private final NotificationSender sender;
  private final NotificationTrigger trigger;
  private final RecordService records;
  private final DictionaryService dictionary;
  private final ScriptConditions conditions;

  NotificationJob(
      NotificationCache cache,
      NotificationSender sender,
      NotificationTrigger trigger,
      RecordService records,
      DictionaryService dictionary,
      ScriptConditions conditions) {
    this.cache = cache;
    this.sender = sender;
    this.trigger = trigger;
    this.records = records;
    this.dictionary = dictionary;
    this.conditions = conditions;
  }

  @Override
  public String type() {
    return TYPE;
  }

  @Override
  public Mode mode() {
    return Mode.TRANSACTIONAL;
  }

  @Override
  public Duration timeout() {
    return Duration.ofMinutes(2);
  }

  @Override
  public int maxAttempts() {
    return 3;
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    JsonNode payload = JSON.readTree(job.payload());
    if (Notification.EVENT.equals(payload.path("kind").asString())) {
      runEvent(ctx, UUID.fromString(payload.path("event").asString()));
    } else {
      runRecord(ctx, payload);
    }
  }

  private void runRecord(RecordContext ctx, JsonNode payload) {
    TableMeta table = dictionary.table(ctx.tenant(), payload.path("table").asString()).orElse(null);
    if (table == null) {
      return;
    }
    UUID document = UUID.fromString(payload.path("sys_id").asString());
    boolean update = "update".equals(payload.path("action").asString());
    Set<UUID> ids = new HashSet<>();
    payload.path("notifications").forEach(n -> ids.add(UUID.fromString(n.asString())));
    // 저장할 때 맞았던 알림 중 지금도 켜져 있는 것. first_only는 앞의 작업이 보냈는지 다시 본다
    List<Notification> list = new ArrayList<>();
    for (Notification n : cache.active(ctx.tenant())) {
      if (ids.contains(n.sysId())
          && !(update
              && "first_only".equals(n.frequency())
              && trigger.sentBefore(ctx, n.sysId(), document))) {
        list.add(n);
      }
    }
    if (list.isEmpty()) {
      return;
    }
    UUID actor =
        payload.hasNonNull("actor") ? UUID.fromString(payload.path("actor").asString()) : null;
    sender.send(
        ctx.tenant(),
        ctx.actor(),
        list,
        new NotificationSender.Trigger(
            Notification.RECORD,
            table.name(),
            document,
            RecordSnapshots.restore(table, payload.get("previous")),
            actor,
            null,
            Map.of(),
            Set.of(),
            Set.of()));
  }

  /** 조건은 발생할 때가 아니라 처리할 때의 레코드로 검사한다 (스크립트 액션과 같음) */
  private void runEvent(RecordContext ctx, UUID eventId) {
    RecordContext system = RecordContext.system(ctx.tenant());
    RecordData event = records.get(system, "sysevent", eventId, DisplayMode.FALSE).orElse(null);
    if (event == null) {
      return;
    }
    String name = (String) event.get("name");
    String tableName = (String) event.get("table_name");
    TableMeta table =
        tableName == null ? null : dictionary.table(ctx.tenant(), tableName).orElse(null);
    UUID document = event.get("document") instanceof UUID d ? d : null;
    RecordData current =
        table == null || document == null
            ? null
            : records.get(system, table.name(), document, DisplayMode.FALSE).orElse(null);
    List<Notification> list = new ArrayList<>();
    for (Notification n : cache.active(ctx.tenant())) {
      if (!Notification.EVENT.equals(n.sendWhen()) || !name.equals(n.eventName())) {
        continue;
      }
      if (n.tableName() != null) {
        if (table == null || current == null || !NotificationTrigger.appliesTo(n, table)) {
          continue;
        }
        try {
          if (!conditions.matches(
              system, table, n.condition(), current, "Notification " + n.name())) {
            continue;
          }
        } catch (RuntimeException e) {
          continue; // 조건 오류는 그 알림만 건너뛴다 (저장할 때 검사하므로 이관된 정의만 해당)
        }
      }
      list.add(n);
    }
    if (list.isEmpty()) {
      return;
    }
    sender.send(
        ctx.tenant(),
        ctx.actor(),
        list,
        new NotificationSender.Trigger(
            Notification.EVENT,
            table == null ? null : table.name(),
            current == null ? null : document,
            null,
            event.get("user") instanceof UUID u ? u : null,
            new NotificationSender.Event(
                eventId, name, (String) event.get("parm1"), (String) event.get("parm2")),
            Map.of(),
            Set.of(),
            Set.of()));
  }
}
