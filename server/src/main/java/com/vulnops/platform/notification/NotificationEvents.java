package com.vulnops.platform.notification;

import com.vulnops.platform.event.EventReceiver;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** {@code event} 알림: 이벤트 하나에 맞는 알림을 작업 하나로 모은다 ({@code weight}를 함께 적용하려고). */
@Component
class NotificationEvents implements EventReceiver {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final NotificationCache cache;
  private final JobQueue queue;

  NotificationEvents(NotificationCache cache, JobQueue queue) {
    this.cache = cache;
    this.queue = queue;
  }

  @Override
  public void dispatch(RecordContext ctx, UUID event, String eventName) {
    boolean any =
        cache.active(ctx.tenant()).stream()
            .anyMatch(
                n -> Notification.EVENT.equals(n.sendWhen()) && eventName.equals(n.eventName()));
    if (!any) {
      return;
    }
    queue.enqueueDerived(
        RecordContext.system(ctx.tenant(), ctx.actor()),
        new JobRequest(
            NotificationJob.TYPE,
            "Notifications for " + eventName,
            JSON.writeValueAsString(Map.of("kind", Notification.EVENT, "event", event.toString())),
            null,
            JobRequest.DEFAULT_PRIORITY,
            "event:" + event));
  }
}
