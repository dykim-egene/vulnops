package com.vulnops.platform.sla;

import com.vulnops.common.ApiException;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.notification.NotificationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.tenant.TenantSite;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 기준점 알림 메일 (P-16 §7). 받는 사람은 지금의 정의와 레코드로 정하고, 대상 레코드를 읽을 수 있는 사람에게만 보낸다. 그 사이 측정이 끝났거나 기한이 늦춰졌으면
 * 보내지 않는다.
 */
@Component
class SlaNotifyJob implements JobHandler {

  static final String TYPE = "sla.notify";
  static final String WARNING = "sla.warning";
  static final String BREACHED = "sla.breached";

  private static final Logger log = LoggerFactory.getLogger(SlaNotifyJob.class);

  private final RecordService records;
  private final NotificationService notifications;
  private final TenantSite site;

  SlaNotifyJob(RecordService records, NotificationService notifications, TenantSite site) {
    this.records = records;
    this.notifications = notifications;
    this.site = site;
  }

  static JobRequest request(String name, UUID record, int percent) {
    ObjectNode payload = SlaTerms.JSON.createObjectNode();
    payload.put("record", record.toString());
    payload.put("percent", percent);
    return JobRequest.now(
        TYPE,
        "SLA " + name + " " + percent + "% notification",
        SlaTerms.JSON.writeValueAsString(payload));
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
    JsonNode p = SlaTerms.JSON.readTree(job.payload());
    int percent = p.path("percent").asInt();
    RecordContext system = RecordContext.system(ctx.tenant());
    RecordData r =
        records
            .get(
                system,
                SlaEngine.RECORD,
                UUID.fromString(p.path("record").asString()),
                DisplayMode.FALSE)
            .orElse(null);
    if (r == null
        || !Set.of(SlaEngine.RUNNING, SlaEngine.PAUSED).contains((String) r.get("state"))
        || ((Number) r.get("reached")).intValue() < percent) {
      return;
    }
    SlaDefinition d =
        records
            .get(system, SlaDefinition.TABLE, (UUID) r.get("sla"), DisplayMode.FALSE)
            .map(SlaDefinition::of)
            .orElse(null);
    String table = (String) r.get("table_name");
    UUID document = (UUID) r.get("document");
    RecordData target = records.get(system, table, document, DisplayMode.FALSE).orElse(null);
    if (d == null || target == null) {
      return;
    }
    List<UUID> users = new ArrayList<>();
    List<UUID> groups = new ArrayList<>();
    recipients(system, d, target, users, groups);
    Map<UUID, RecordData> readers =
        notifications.readers(ctx.tenant(), users, groups, table, document);
    if (readers.isEmpty()) {
      return;
    }
    // 표시 필드를 읽을 수 없는 사람에게는 레코드 이름 없이 보낸다
    String display =
        records
            .table(system, target.table())
            .displayField()
            .filter(f -> !f.type().isSecret())
            .map(FieldMeta::element)
            .orElse(null);
    Map<String, List<UUID>> byLabel = new TreeMap<>();
    readers.forEach((user, seen) -> {
      Object label = display == null || !seen.has(display) ? null : seen.get(display);
      byLabel
          .computeIfAbsent(label == null ? "" : label.toString(), k -> new ArrayList<>())
          .add(user);
    });
    Map<String, Object> vars = new LinkedHashMap<>();
    vars.put("sla", d.name());
    vars.put("percent", percent);
    vars.put("due", r.get("target_at"));
    vars.put(
        "link",
        site.baseUrlOf(ctx.tenant())
            .map(u -> u + "/app/" + target.table() + "/" + document)
            .orElse(null));
    vars.values().removeIf(v -> v == null);
    String name = percent >= SlaTerms.BREACH ? BREACHED : WARNING;
    try {
      byLabel.forEach((label, to) -> {
        Map<String, Object> v = new HashMap<>(vars);
        if (!label.isEmpty()) {
          v.put("record", label);
        }
        notifications.call(system, name, null, null, to, List.of(), v);
      });
    } catch (ApiException e) {
      if (!"NOTIFICATION_NOT_FOUND".equals(e.code())) {
        throw e;
      }
      log.info("SLA notification {} of {} does not exist", name, ctx.tenant());
    }
  }

  private void recipients(
      RecordContext system,
      SlaDefinition d,
      RecordData target,
      List<UUID> users,
      List<UUID> groups) {
    UUID assignee = reference(target, d.assigneeField());
    UUID group = reference(target, d.groupField());
    if (d.notifyAssignee() && assignee != null) {
      users.add(assignee);
    }
    if (group == null) {
      return;
    }
    if (d.notifyGroup() && assignee == null) {
      groups.add(group);
    }
    if (d.notifyManager()) {
      records
          .get(system, "sys_user_group", group, DisplayMode.FALSE)
          .map(g -> g.get("manager"))
          .filter(UUID.class::isInstance)
          .map(UUID.class::cast)
          .ifPresent(users::add);
    }
  }

  /** 저장한 뒤 딕셔너리가 바뀌었으면 비어 있는 것으로 본다 */
  private static UUID reference(RecordData target, String field) {
    return field != null && target.has(field) && target.get(field) instanceof UUID id ? id : null;
  }
}
