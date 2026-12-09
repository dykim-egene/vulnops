package com.vulnops.platform.job;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.AuditWriter;
import com.vulnops.tenant.TenantJdbc;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** 작업 큐 관리: 다시 실행·취소 (P-12 §A.8). admin인지는 호출자가 확인한다. 실행 사용자와 내용은 바꿀 수 없다. */
@Service
public class JobAdminService {

  private final TenantJdbc tenantJdbc;
  private final JobQueue queue;
  private final AuditWriter audit;

  public JobAdminService(TenantJdbc tenantJdbc, JobQueue queue, AuditWriter audit) {
    this.tenantJdbc = tenantJdbc;
    this.queue = queue;
    this.audit = audit;
  }

  private record State(String state, String groupKey) {
    boolean scheduled() {
      return groupKey != null && groupKey.startsWith(ScheduleService.GROUP_PREFIX);
    }
  }

  /** 실패했거나 확인이 필요한 작업을 다시 실행한다. 예약 회차는 다음 회차가 이미 있으므로 "지금 실행"을 쓴다. */
  public void retry(RecordContext ctx, UUID id) {
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          State s = lock(jdbc, id);
          if (s.scheduled()) {
            throw conflict("JOB_SCHEDULED", "server.job.scheduledRetry");
          }
          if (!"failed".equals(s.state()) && !"needs_check".equals(s.state())) {
            throw conflict("JOB_STATE", "server.job.notRetryable");
          }
          jdbc.sql(
                  """
                  UPDATE "sys_job"
                     SET "state" = 'ready', "attempts" = 0, "run_at" = now(), "finished_at" = NULL,
                         "last_error" = NULL, "sys_updated_on" = now(), "sys_updated_by" = ?,
                         "sys_mod_count" = "sys_mod_count" + 1
                   WHERE "sys_id" = ?
                  """)
              .params(ctx.actor(), id)
              .update();
          log(ctx, id, s.state(), "ready");
          queue.wakeAfterCommit(ctx.tenant());
          return null;
        });
  }

  /** 기다리는 작업을 취소한다. 예약 회차면 이번 회차만 건너뛴다. */
  public void cancel(RecordContext ctx, UUID id) {
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          State s = lock(jdbc, id);
          if (!"ready".equals(s.state())) {
            throw conflict("JOB_STATE", "server.job.notCancellable");
          }
          jdbc.sql(
                  """
                  UPDATE "sys_job"
                     SET "state" = 'cancelled', "finished_at" = now(),
                         "payload" = "payload" || '{"cancelled_by_admin": true}'::jsonb,
                         "sys_updated_on" = now(), "sys_updated_by" = ?,
                         "sys_mod_count" = "sys_mod_count" + 1
                   WHERE "sys_id" = ?
                  """)
              .params(ctx.actor(), id)
              .update();
          log(ctx, id, "ready", "cancelled");
          if (s.scheduled()) {
            queue.planAfterCommit(ctx.tenant());
          } else {
            queue.wakeAfterCommit(ctx.tenant()); // 같은 group_key의 다음 작업
          }
          return null;
        });
  }

  private static State lock(JdbcClient jdbc, UUID id) {
    return jdbc.sql(
            "SELECT \"state\", \"group_key\" FROM \"sys_job\" WHERE \"sys_id\" = ? FOR UPDATE")
        .param(id)
        .query((rs, i) -> new State(rs.getString(1), rs.getString(2)))
        .optional()
        .orElseThrow(RecordErrors::recordNotFound);
  }

  private void log(RecordContext ctx, UUID id, String from, String to) {
    audit.event(
        JobStore.TABLE,
        id,
        "state",
        from,
        to,
        ctx.userName(),
        ctx.impersonatorName() == null ? null : "impersonated by " + ctx.impersonatorName());
  }

  private static ApiException conflict(String code, String message) {
    return new ApiException(HttpStatus.CONFLICT, code, Msg.of(message));
  }
}
