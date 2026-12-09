package com.vulnops.platform.approval;

import com.vulnops.common.ApiException;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.notification.NotificationService;
import com.vulnops.platform.record.RecordContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 결재 알림 한 건을 메일로 만든다 ({@link ApprovalNotifier}가 등록). admin이 알림을 지웠으면 보내지 않는다. */
@Component
class ApprovalNotifyJob implements JobHandler {

  static final String TYPE = "approval_notify";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Logger log = LoggerFactory.getLogger(ApprovalNotifyJob.class);

  private final NotificationService notifications;

  ApprovalNotifyJob(NotificationService notifications) {
    this.notifications = notifications;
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
    String name = payload.path("notification").asString();
    List<UUID> users = new ArrayList<>();
    payload.path("users").forEach(u -> users.add(UUID.fromString(u.asString())));
    Map<String, Object> vars = new LinkedHashMap<>();
    payload
        .path("variables")
        .properties()
        .forEach(e -> vars.put(e.getKey(), e.getValue().asString()));
    try {
      notifications.call(
          RecordContext.system(ctx.tenant(), ctx.actor()),
          name,
          null,
          null,
          users,
          List.of(),
          vars);
    } catch (ApiException e) {
      if (!"NOTIFICATION_NOT_FOUND".equals(e.code())) {
        throw e;
      }
      log.info("Approval notification {} of {} does not exist", name, ctx.tenant());
    }
  }
}
