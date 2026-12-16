package com.vulnops.platform.sla;

import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 다음 기준점 시각에 도달과 초과를 기록한다 (P-16 §6). 앞으로 실행할 작업이 같은 레코드의 다음 저장을 막지 않게 group key를 두지 않고, 대신 측정 기록을
 * 잠근다. 그 사이 측정이 바뀌었으면(revision) 아무 일도 하지 않는다.
 */
@Component
class SlaTimerJob implements JobHandler {

  static final String TYPE = "sla.timer";

  private final SlaEngine engine;

  SlaTimerJob(SlaEngine engine) {
    this.engine = engine;
  }

  static JobRequest request(String name, UUID record, int revision, Instant at) {
    ObjectNode payload = SlaTerms.JSON.createObjectNode();
    payload.put("record", record.toString());
    payload.put("revision", revision);
    return new JobRequest(
        TYPE,
        "SLA " + name + " threshold",
        SlaTerms.JSON.writeValueAsString(payload),
        OffsetDateTime.ofInstant(at, ZoneOffset.UTC),
        JobRequest.DEFAULT_PRIORITY,
        null);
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
    return Duration.ofSeconds(30);
  }

  @Override
  public int maxAttempts() {
    return 3;
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    JsonNode p = SlaTerms.JSON.readTree(job.payload());
    engine.timer(
        ctx.tenant(),
        UUID.fromString(p.path("record").asString()),
        p.path("revision").asInt(),
        Instant.now());
  }
}
