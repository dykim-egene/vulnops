package com.vulnops.platform.approval;

import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 기한이 지난 결재 차수를 찾아 아직 결정하지 않은 결재자에게 한 번 다시 알린다 (P-23 §12). 자동으로 승인·반려하지 않는다. 알린 시각은 {@code
 * overdue_on}에 남아 결재함·결재 문서에 "기한 지남"으로 보인다. 10분마다 시스템 예약 작업으로 돈다.
 */
@Component
public class ApprovalDueJob implements JobHandler {

  public static final String TYPE = "approval_due";
  public static final Duration EVERY = Duration.ofMinutes(10);

  /** 한 번에 처리하는 차수 수. 남으면 다음 회차에 이어 간다 */
  static final int BATCH = 500;

  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final ApprovalService service;
  private final ApprovalNotifier notifier;

  ApprovalDueJob(
      TenantJdbc tenantJdbc,
      RecordService records,
      ApprovalService service,
      ApprovalNotifier notifier) {
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.service = service;
    this.notifier = notifier;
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
    return Duration.ofMinutes(5);
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    RecordContext system = RecordContext.system(ctx.tenant(), ctx.actor());
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          // 진행 중인 문서의 진행 중인 차수만. 결정과 겹치지 않게 문서 행을 잠근 뒤 다시 확인한다
          List<UUID> lines =
              jdbc.sql(
                      "SELECT \"sys_id\" FROM \"sys_approval_line\" WHERE \"state\" = ? AND"
                          + " \"overdue_on\" IS NULL AND \"due_on\" < ? ORDER BY \"due_on\" LIMIT ?")
                  .param(ApprovalService.PENDING)
                  .param(now)
                  .param(BATCH)
                  .query(UUID.class)
                  .list();
          for (UUID id : lines) {
            overdue(system, jdbc, id, now);
          }
          return null;
        });
  }

  private void overdue(
      RecordContext system,
      org.springframework.jdbc.core.simple.JdbcClient jdbc,
      UUID lineId,
      OffsetDateTime now) {
    RecordData line =
        records.get(system, ApprovalService.LINE, lineId, DisplayMode.FALSE).orElse(null);
    if (line == null) {
      return;
    }
    RecordData request = service.lockRequest(jdbc, system, (UUID) line.get("request"));
    line = records.get(system, ApprovalService.LINE, lineId, DisplayMode.FALSE).orElseThrow();
    if (!ApprovalService.PENDING.equals(request.get("state"))
        || !ApprovalService.PENDING.equals(line.get("state"))
        || line.get("overdue_on") != null) {
      return;
    }
    records.update(system, ApprovalService.LINE, lineId, Map.of("overdue_on", now), null, false);
    List<UUID> open =
        service
            .approvalsOf(system, "line=" + lineId + "^state=" + ApprovalService.REQUESTED)
            .stream()
            .map(a -> (UUID) a.get("approver"))
            .toList();
    notifier.send(
        system,
        ApprovalNotifier.OVERDUE,
        records
            .get(system, ApprovalService.REQUEST, request.sysId(), DisplayMode.ALL)
            .orElseThrow(),
        open,
        (Integer) line.get("order"),
        null);
  }
}
