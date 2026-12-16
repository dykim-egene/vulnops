package com.vulnops.platform.sla;

import com.vulnops.common.ApiException;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 휴일을 바꾼 뒤 진행 중인 측정을 다시 계산한다 (P-16 §3.1). 한 건의 실패가 나머지를 막지 않는다 */
@Component
class SlaRecalculateJob implements JobHandler {

  static final String TYPE = "sla.recalculate";

  /** 작업 하나가 다루는 측정 수 */
  static final int CHUNK = 50;

  private final SlaEngine engine;
  private final TenantJdbc tenantJdbc;
  private final SyslogWriter syslog;

  SlaRecalculateJob(SlaEngine engine, TenantJdbc tenantJdbc, SyslogWriter syslog) {
    this.engine = engine;
    this.tenantJdbc = tenantJdbc;
    this.syslog = syslog;
  }

  static JobRequest request(List<UUID> records) {
    ObjectNode payload = SlaTerms.JSON.createObjectNode();
    ArrayNode ids = payload.putArray("records");
    records.forEach(id -> ids.add(id.toString()));
    return JobRequest.now(TYPE, "SLA recalculation", SlaTerms.JSON.writeValueAsString(payload));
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
    // 감사에는 요청한 사람을 남긴다
    RecordContext actor =
        new RecordContext(
            ctx.tenant(),
            null,
            job.actor() == null ? RecordContext.SYSTEM_USER : job.actor(),
            Set.of(),
            true,
            CaptureMode.CURRENT,
            false,
            job.impersonator(),
            null,
            null);
    for (JsonNode n : SlaTerms.JSON.readTree(job.payload()).path("records")) {
      UUID id = UUID.fromString(n.asString());
      try {
        tenantJdbc.inSavepoint(ctx.tenant(), j -> engine.recalculate(actor, id, Instant.now()));
      } catch (ApiException e) {
        if (!"SLA_NOT_OPEN".equals(e.code())) { // 그 사이 끝난 측정은 다시 계산할 것이 없다
          failed(ctx, id, e);
        }
      } catch (RuntimeException e) {
        failed(ctx, id, e);
      }
    }
  }

  private void failed(RecordContext ctx, UUID id, RuntimeException e) {
    String reason = e instanceof ApiException a ? a.code() : e.getClass().getSimpleName();
    syslog.write(
        ctx.tenant(),
        RecordContext.SYSTEM_USER,
        List.of(
            new SyslogWriter.Entry(
                SyslogWriter.Level.ERROR,
                "sla:recalculate",
                SlaEngine.RECORD,
                id,
                "SLA could not be recalculated: " + reason)));
  }
}
