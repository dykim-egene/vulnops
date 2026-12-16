package com.vulnops.platform.sla;

import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/** 저장할 때 판단한 결과를 측정에 반영한다. 레코드별로 저장한 순서대로 하나씩 (P-16 §6) */
@Component
class SlaJob implements JobHandler {

  static final String TYPE = "sla.evaluate";

  private final SlaEngine engine;

  SlaJob(SlaEngine engine) {
    this.engine = engine;
  }

  static String group(UUID document) {
    return "sla:" + document;
  }

  static JobRequest request(UUID document, ObjectNode payload) {
    return new JobRequest(
        TYPE,
        "SLA of " + payload.path("table").asString() + " " + document,
        SlaTerms.JSON.writeValueAsString(payload),
        null,
        JobRequest.DEFAULT_PRIORITY,
        group(document));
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
    engine.evaluate(ctx.tenant(), SlaTerms.JSON.readTree(job.payload()));
  }
}
