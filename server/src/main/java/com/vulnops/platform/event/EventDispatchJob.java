package com.vulnops.platform.event;

import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 이벤트 하나를 받는 쪽마다 작업으로 나눈다 (P-12 §A.7). 나누기와 처리 표시가 한 트랜잭션이라 다시 실행해도 두 번 나뉘지 않는다. 같은 이벤트의 작업은 {@code
 * order} 순으로 하나씩 실행하고, 앞의 것이 실패해도 다음 것을 실행한다.
 */
@Component
public class EventDispatchJob implements JobHandler {

  static final String TYPE = "event";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RecordService records;
  private final JobQueue queue;
  private final TenantJdbc tenantJdbc;
  private final List<EventReceiver> receivers;

  public EventDispatchJob(
      RecordService records, JobQueue queue, TenantJdbc tenantJdbc, List<EventReceiver> receivers) {
    this.records = records;
    this.queue = queue;
    this.tenantJdbc = tenantJdbc;
    this.receivers = List.copyOf(receivers);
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
    return Duration.ofSeconds(60);
  }

  @Override
  public int maxAttempts() {
    return 3;
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    UUID id = UUID.fromString(JSON.readTree(job.payload()).path("event").asString());
    RecordContext system = RecordContext.system(ctx.tenant());
    RecordData event = records.get(system, EventService.TABLE, id, DisplayMode.FALSE).orElse(null);
    if (event == null || !"ready".equals(event.get("state"))) {
      return;
    }
    for (RecordData action : actions(system, (String) event.get("name"))) {
      queue.enqueueDerived(
          ctx,
          new JobRequest(
              ScriptActionJob.TYPE,
              (String) action.get("name"),
              JSON.writeValueAsString(
                  Map.of("event", id.toString(), "action", action.sysId().toString())),
              null,
              JobRequest.DEFAULT_PRIORITY,
              "event:" + id));
    }
    for (EventReceiver receiver : receivers) {
      receiver.dispatch(ctx, id, (String) event.get("name"));
    }
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc ->
            jdbc.sql(
                    """
                    UPDATE "sysevent" SET "state" = 'processed', "processed_at" = now(),
                           "sys_updated_on" = now(), "sys_mod_count" = "sys_mod_count" + 1
                     WHERE "sys_id" = ?
                    """)
                .param(id)
                .update());
  }

  /** 등록된 이벤트 이름은 저장할 때 형식을 검사했으므로 쿼리 구분자가 없다. */
  private List<RecordData> actions(RecordContext system, String eventName) {
    EncodedQuery query =
        EncodedQuery.parse(
            "event_name=" + eventName + "^active=true^ORDERBYorder^ORDERBYname^ORDERBYsys_id");
    List<RecordData> out = new ArrayList<>();
    while (true) {
      List<RecordData> page =
          records
              .query(
                  system,
                  ScriptActionJob.TABLE,
                  query,
                  RecordService.MAX_LIMIT,
                  out.size(),
                  DisplayMode.FALSE)
              .rows();
      out.addAll(page);
      if (page.size() < RecordService.MAX_LIMIT) {
        return out;
      }
    }
  }
}
