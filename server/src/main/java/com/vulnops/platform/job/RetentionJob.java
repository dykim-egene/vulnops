package com.vulnops.platform.job;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 보존 기간이 지난 운영 기록 삭제 (P-12 §A.6). 매일 테넌트 시간대 03시, 1,000건마다 커밋한다. 보존 기간은 시스템 속성(일)이고 0이면 지우지 않는다.
 * 속성이 없거나 숫자가 아니면 그 대상은 건드리지 않는다.
 */
@Component
public class RetentionJob implements JobHandler {

  static final String TYPE = "retention_cleanup";
  static final int BATCH = 1000;

  /** 실패한 작업은 원인을 볼 수 있게 더 오래 둔다 */
  private static final int FAILED_JOB_DAYS = 90;

  private static final int MAX_DAYS = 36_500;
  private static final Duration TIMEOUT = Duration.ofMinutes(10);
  private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);

  /**
   * @param where 고정 SQL 조건. {@code :days}가 보존 기간
   * @param minDays 속성보다 길게 두는 대상의 최소 보존 기간
   */
  private record Target(String table, String property, String where, int minDays) {}

  private static final String CREATED = "\"sys_created_on\" < now() - make_interval(days => :days)";
  private static final String FINISHED = "\"finished_at\" < now() - make_interval(days => :days)";
  private static final String JOB_DAYS = "vulnops.jobs.retention_days";
  private static final String WORKFLOW_RUN_DAYS = "vulnops.workflow.run.retention_days";
  private static final String IMPORT_DAYS = "vulnops.import.retention_days";

  /** 끝났거나 실행하지 않고 둔 가져오기 */
  private static final String IMPORT_ENDED =
      "(\"state\" IN ('completed', 'completed_with_errors', 'cancelled', 'failed') AND \"finished_at\" < now() - make_interval(days => :days)) OR (\"state\" = 'loaded' AND \"sys_created_on\" < now() - make_interval(days => :days))";

  private static final String RUN_ENDED =
      "\"status\" IN ('completed', 'cancelled', 'error') AND \"ended_on\" < now() - make_interval(days => :days)";

  private static final List<Target> TARGETS =
      List.of(
          new Target("sys_api_log", "vulnops.rest.api_log.retention_days", CREATED, 0),
          new Target("sys_rest_test_result", "vulnops.rest.test_result.retention_days", CREATED, 0),
          new Target("syslog", "vulnops.syslog.retention_days", CREATED, 0),
          new Target("sys_login_log", "vulnops.login_log.retention_days", CREATED, 0),
          new Target("sys_job", JOB_DAYS, "\"state\" IN ('done', 'cancelled') AND " + FINISHED, 0),
          new Target(
              "sys_job",
              JOB_DAYS,
              "\"state\" IN ('failed', 'needs_check') AND " + FINISHED,
              FAILED_JOB_DAYS),
          new Target("sysauto_run", JOB_DAYS, "\"state\" <> 'running' AND " + CREATED, 0),
          new Target("sysevent", JOB_DAYS, "\"state\" = 'processed' AND " + CREATED, 0),
          new Target(
              "sysevent", JOB_DAYS, "\"state\" <> 'processed' AND " + CREATED, FAILED_JOB_DAYS),
          new Target(
              "sys_email",
              "vulnops.mail.retention_days",
              "\"state\" NOT IN ('ready', 'sending') AND " + CREATED,
              0),
          new Target("sys_email_log", "vulnops.mail.log.retention_days", CREATED, 0),
          new Target("sys_audit", "vulnops.audit.retention_days", CREATED, 0),
          // 끝난 워크플로우 실행 (P-13 §11): 스텝 기록을 먼저, 그다음 실행. 확인이 필요한 실행(needs_check)은 남긴다. 작업·결재 기록은 남긴다
          new Target(
              "sys_workflow_step_run",
              WORKFLOW_RUN_DAYS,
              "\"run\" IN (SELECT \"sys_id\" FROM \"sys_workflow_run\" WHERE " + RUN_ENDED + ")",
              0),
          new Target("sys_workflow_run", WORKFLOW_RUN_DAYS, RUN_ENDED, 0),
          // 가져오기 임시 행 (P-14 §8): 행을 먼저, 그다음 가져오기. 실행 중인 가져오기는 남긴다
          new Target(
              "sys_import_row",
              IMPORT_DAYS,
              "\"import_set\" IN (SELECT \"sys_id\" FROM \"sys_import_set\" WHERE "
                  + IMPORT_ENDED
                  + ")",
              0),
          new Target("sys_import_set", IMPORT_DAYS, IMPORT_ENDED, 0));

  private final TenantJdbc tenantJdbc;
  private final SystemPropertyService properties;
  private final SyslogWriter syslog;

  public RetentionJob(
      TenantJdbc tenantJdbc, SystemPropertyService properties, SyslogWriter syslog) {
    this.tenantJdbc = tenantJdbc;
    this.properties = properties;
    this.syslog = syslog;
  }

  @Override
  public String type() {
    return TYPE;
  }

  @Override
  public Mode mode() {
    return Mode.EXTERNAL;
  }

  @Override
  public boolean retrySafe() {
    return true;
  }

  @Override
  public Duration timeout() {
    return TIMEOUT;
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    // 밀린 양이 많으면 시간 안에 지운 만큼만. 나머지는 다음 날 지운다
    long deadline = System.nanoTime() + TIMEOUT.toNanos();
    List<SyslogWriter.Entry> report = new ArrayList<>();
    for (Target t : TARGETS) {
      int days = days(ctx.tenant(), t.property());
      if (days <= 0) {
        continue;
      }
      long deleted = purge(ctx.tenant(), t, Math.max(days, t.minDays()), deadline);
      if (deleted > 0) {
        report.add(
            new SyslogWriter.Entry(
                SyslogWriter.Level.INFO,
                "job:" + TYPE,
                null,
                null,
                "Removed " + deleted + " expired rows from " + t.table()));
      }
    }
    syslog.write(ctx.tenant(), ctx.actor(), report);
  }

  private long purge(TenantKey tenant, Target t, int days, long deadline) {
    String table = "\"" + t.table() + "\"";
    String sql =
        "DELETE FROM %s WHERE \"sys_id\" IN (SELECT \"sys_id\" FROM %s WHERE %s LIMIT %d)"
            .formatted(table, table, t.where(), BATCH);
    long total = 0;
    while (System.nanoTime() < deadline) {
      int n = tenantJdbc.inTenant(tenant, jdbc -> jdbc.sql(sql).param("days", days).update());
      total += n;
      if (n < BATCH) {
        break;
      }
    }
    return total;
  }

  private int days(TenantKey tenant, String property) {
    String value =
        properties.get(tenant, property).map(SystemPropertyService.Property::value).orElse(null);
    try {
      return value == null ? 0 : Math.min(Integer.parseInt(value.trim()), MAX_DAYS);
    } catch (NumberFormatException e) {
      log.warn("Property {} of {} is not a number; nothing is removed", property, tenant);
      return 0;
    }
  }
}
