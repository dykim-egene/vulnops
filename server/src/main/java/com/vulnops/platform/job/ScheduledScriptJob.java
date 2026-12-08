package com.vulnops.platform.job;

import com.vulnops.common.SysIds;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.ScriptCache;
import com.vulnops.platform.script.ScriptRunner;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.sql.Types;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 예약 작업 한 회차 (P-12 §A.5). 실행 사용자는 실행할 때 정의의 {@code run_as}로 찾는다. 없으면 실행하지 않고 오류로 남긴다 (system으로 대신
 * 실행하지 않는다).
 */
@Component
public class ScheduledScriptJob implements JobHandler {

  static final String TYPE = "scheduled_script";
  static final String RUN_TABLE = "sysauto_run";

  private static final int MAX_LOG = 4000;
  private static final int MAX_ERROR = 1000;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RecordService records;
  private final JobUserResolver users;
  private final ScriptRunner runner;
  private final ScriptCache scripts;
  private final TenantJdbc tenantJdbc;

  public ScheduledScriptJob(
      RecordService records,
      JobUserResolver users,
      ScriptRunner runner,
      ScriptCache scripts,
      TenantJdbc tenantJdbc) {
    this.records = records;
    this.users = users;
    this.runner = runner;
    this.scripts = scripts;
    this.tenantJdbc = tenantJdbc;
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
  public Duration timeout() {
    return Duration.ofSeconds(ScheduleWriteHook.MAX_TIMEOUT_SECONDS);
  }

  @Override
  public void run(RecordContext system, Job job) {
    TenantKey tenant = system.tenant();
    JsonNode payload = JSON.readTree(job.payload());
    UUID id = UUID.fromString(payload.path("definition").asString());
    RecordData def = records.get(system, ScheduleService.TABLE, id, DisplayMode.FALSE).orElse(null);
    if (def == null
        || (!Boolean.TRUE.equals(def.get("active")) && !payload.path("manual").asBoolean(false))) {
      return;
    }
    UUID run = start(tenant, job, def, payload);
    List<ScriptRunner.LogLine> logs = new ArrayList<>();
    try {
      RecordContext ctx = users.byName(tenant, (String) def.get("run_as"));
      int seconds = ((Number) def.get("timeout_seconds")).intValue();
      runner.runScheduled(
          ctx,
          id,
          def.modCount(),
          (String) def.get("name"),
          scripts.scopeName(tenant, (UUID) def.get("sys_scope")),
          (String) def.get("script"),
          Duration.ofSeconds(Math.clamp(seconds, 1, ScheduleWriteHook.MAX_TIMEOUT_SECONDS)),
          logs);
    } catch (RuntimeException | Error e) {
      finish(tenant, run, "error", JobWorker.describe(e), logs);
      throw e;
    }
    finish(tenant, run, "success", null, logs);
  }

  private UUID start(TenantKey tenant, Job job, RecordData def, JsonNode payload) {
    UUID id = SysIds.newId();
    String requestedBy = payload.path("requested_by").asString(null);
    tenantJdbc.inTenant(
        tenant,
        jdbc ->
            jdbc.sql(
                    """
                    INSERT INTO "sysauto_run" ("sys_id", "sys_created_by", "sys_updated_by",
                           "scheduled_job", "name", "job", "planned_at", "started_at", "run_as",
                           "requested_by")
                    VALUES (:id, :actor, :actor, :definition, :name, :job, :planned, now(), :runAs,
                            :requestedBy)
                    """)
                .param("id", id)
                .param("actor", JobStore.WORKER)
                .param("definition", def.sysId())
                .param("name", def.get("name"))
                .param("job", job.sysId())
                .param("planned", ScheduleService.plannedAt(payload).atOffset(ZoneOffset.UTC))
                .param("runAs", def.get("run_as"))
                .param("requestedBy", requestedBy, Types.VARCHAR)
                .update());
    return id;
  }

  private void finish(
      TenantKey tenant, UUID run, String state, String error, List<ScriptRunner.LogLine> logs) {
    String text =
        logs.stream().map(l -> l.level() + ": " + l.message()).collect(Collectors.joining("\n"));
    tenantJdbc.inTenant(
        tenant,
        jdbc ->
            jdbc.sql(
                    """
                    UPDATE "sysauto_run"
                       SET "state" = :state, "error" = :error, "log" = :log, "finished_at" = now(),
                           "sys_updated_on" = now(), "sys_mod_count" = "sys_mod_count" + 1
                     WHERE "sys_id" = :id
                    """)
                .param("state", state)
                .param("error", JobStore.truncate(error, MAX_ERROR), Types.VARCHAR)
                .param(
                    "log", text.isEmpty() ? null : JobStore.truncate(text, MAX_LOG), Types.VARCHAR)
                .param("id", run)
                .update());
  }
}
