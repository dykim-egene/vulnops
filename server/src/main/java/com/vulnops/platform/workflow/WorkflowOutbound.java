package com.vulnops.platform.workflow;

import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobFailedException;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.job.JobUserResolver;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.rest.outbound.RestMessageService;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 워크플로우 REST 스텝 (P-13 §7.1, ADR-011 결정 3). 엔진은 실행을 기다리는 상태로 저장하고 호출 작업을 등록한다. 호출은 트랜잭션 밖에서 하고(DB
 * 연결을 잡고 기다리지 않게), 결과 저장과 다음 스텝 등록은 새 트랜잭션에서 한다.
 *
 * <p>호출 중 서버가 꺼지면 상대 시스템에 반영됐는지 알 수 없으므로, 다시 보내도 안전한 호출(GET 등, 또는 "다시 보내도 안전함")만 작업 큐가 다시 실행하고 나머지는
 * 실행을 {@code needs_check}로 남긴다.
 */
@Component
class WorkflowOutbound {

  /** 다시 보내면 안 되는 호출 */
  static final String TYPE = "workflow.rest";

  /** 다시 보내도 안전한 호출 */
  static final String SAFE_TYPE = "workflow.rest.safe";

  /** 호출 하나의 시간 상한 (메시지 함수의 timeout이 더 짧으면 그것) */
  static final Duration CALL_TIMEOUT = Duration.ofSeconds(60);

  private static final Logger log = LoggerFactory.getLogger(WorkflowOutbound.class);

  private final ObjectProvider<RestMessageService> restMessages;
  private final ObjectProvider<WorkflowEngine> engine;
  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final JobUserResolver users;

  WorkflowOutbound(
      ObjectProvider<RestMessageService> restMessages,
      ObjectProvider<WorkflowEngine> engine,
      TenantJdbc tenantJdbc,
      RecordService records,
      JobUserResolver users) {
    this.restMessages = restMessages;
    this.engine = engine;
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.users = users;
  }

  /**
   * 호출 작업. 다시 보내도 안전한지는 등록할 때 정한다 (서버가 꺼졌을 때 작업 큐가 그 종류로 판단한다).
   *
   * @param runAt 재시도처럼 나중에 실행할 시각 (null이면 바로)
   */
  JobRequest request(
      TenantKey tenant,
      String workflow,
      UUID run,
      String step,
      int position,
      JsonNode inputs,
      OffsetDateTime runAt) {
    ObjectNode payload = WorkflowValues.JSON.createObjectNode();
    payload.put("run", run.toString());
    payload.put("step", step);
    payload.put("position", position);
    return new JobRequest(
        retrySafe(tenant, inputs) ? SAFE_TYPE : TYPE,
        "Workflow " + workflow + " REST " + step,
        WorkflowValues.JSON.writeValueAsString(payload),
        runAt,
        JobRequest.DEFAULT_PRIORITY,
        WorkflowEngine.group(run));
  }

  /** "다시 보내도 안전함"을 켰거나 POST·PATCH가 아닌 호출 */
  boolean retrySafe(TenantKey tenant, JsonNode inputs) {
    if (inputs.path("retry_safe").asBoolean()) {
      return true;
    }
    String method =
        restMessages
            .getObject()
            .method(
                tenant,
                WorkflowCompiler.text(inputs.path("api")),
                WorkflowCompiler.text(inputs.path("function")))
            .orElse("POST");
    return !WorkflowCompiler.UNSAFE_METHODS.contains(method.toUpperCase(Locale.ROOT));
  }

  /**
   * REST 메시지 함수를 호출한다. 허용 호스트·자격증명·사설 IP 차단은 Outbound REST(P-10 §6)가 한다. 연결 오류나 HTTP 400 이상은 실패다.
   *
   * @param idempotencyKey 같은 스텝의 재시도가 같은 값을 보낸다
   */
  ObjectNode call(RecordContext ctx, JsonNode inputs, String idempotencyKey) {
    Map<String, String> headers = strings(inputs.path("headers"));
    headers.putIfAbsent("Idempotency-Key", idempotencyKey);
    JsonNode body = inputs.path("body");
    RestMessageService.Result r =
        restMessages
            .getObject()
            .execute(
                ctx,
                new RestMessageService.Call(
                    WorkflowCompiler.text(inputs.path("api")),
                    WorkflowCompiler.text(inputs.path("function")),
                    strings(inputs.path("params")),
                    strings(inputs.path("query")),
                    headers,
                    body.isMissingNode() || body.isNull()
                        ? null
                        : body.isString() ? body.asString() : body.toString()),
                CALL_TIMEOUT.toMillis());
    if (r.errorCode() != null) {
      throw new JobFailedException("REST call failed: " + r.errorCode() + ": " + r.errorMessage());
    }
    if (r.status() >= 400) {
      throw new JobFailedException("REST call returned HTTP " + r.status());
    }
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    out.put("status", r.status());
    out.put("body", r.body());
    ObjectNode values = out.putObject("values");
    JsonNode extract = inputs.path("extract");
    if (extract.isObject() && !extract.isEmpty()) {
      JsonNode json = parse(r.body());
      for (Map.Entry<String, JsonNode> e : extract.properties()) {
        JsonNode v = json == null ? null : json.at(e.getValue().asString(""));
        values.put(
            e.getKey(),
            v == null || v.isMissingNode() || v.isNull()
                ? null
                : v.isValueNode() ? v.asString() : v.toString());
      }
    }
    return out;
  }

  /** 작업 큐가 호출한다 (트랜잭션 밖) */
  void run(RecordContext ctx, Job job) {
    JsonNode payload = WorkflowService.parse(job.payload());
    UUID runId = UUID.fromString(payload.path("run").asString());
    String step = payload.path("step").asString();
    TenantKey tenant = ctx.tenant();
    RecordContext system = RecordContext.system(tenant, job.actor());
    // 1. 지금 이 스텝에서 호출을 기다리는지 (짧은 트랜잭션)
    RecordData run =
        tenantJdbc.inTenant(
            tenant,
            j -> records.get(system, WorkflowService.RUN, runId, DisplayMode.FALSE).orElse(null));
    if (!WorkflowEngine.waitingAt(run, step)) {
      return; // 취소했거나 이미 처리했다
    }
    JsonNode waiting = WorkflowEngine.waiting(run);
    // 2. 호출 (트랜잭션 밖, 실행 사용자)
    ObjectNode outputs = null;
    RuntimeException error = null;
    try {
      RecordContext user = users.byId(tenant, (UUID) run.get("run_as"));
      outputs = call(user, waiting.path("inputs"), waiting.path("key").asString());
    } catch (RuntimeException e) {
      error = e;
    }
    // 3. 결과 저장과 다음 스텝 등록 (새 트랜잭션)
    ObjectNode result = outputs;
    RuntimeException failure = error;
    tenantJdbc.inTenant(
        tenant,
        j -> {
          engine.getObject().afterRest(system, runId, step, result, failure);
          return null;
        });
  }

  /**
   * 호출 작업이 끝나지 않은 채 사라진 실행을 정리한다: 호출 중 서버가 꺼졌으면 {@code needs_check}, 관리자가 작업을 취소했거나 실패로 끝났으면 {@code
   * error}. 실행 기록은 엔진만 쓰는 운영 테이블이고, 이 정리는 작업 큐 정리와 같은 트랜잭션에서 하므로 직접 바꾼다(작업 큐 상태 예외와 같은 이유).
   */
  void reconcile(JdbcClient jdbc) {
    record Stuck(UUID id, String job) {}
    List<Stuck> stuck =
        jdbc.sql(
                """
                SELECT r."sys_id",
                       (SELECT j."state" FROM "sys_job" j
                         WHERE j."group_key" = 'workflow:' || r."sys_id"::text
                           AND j."type" IN (:types)
                         ORDER BY j."sequence" DESC LIMIT 1) AS "job"
                  FROM "sys_workflow_run" r
                 WHERE r."status" = 'waiting'
                   AND r."context" -> 'waiting' ->> 'external' = 'rest'
                   AND NOT EXISTS (SELECT 1 FROM "sys_job" o
                                    WHERE o."group_key" = 'workflow:' || r."sys_id"::text
                                      AND o."type" IN (:types)
                                      AND o."state" IN ('ready', 'running'))
                 LIMIT 100
                   FOR UPDATE OF r SKIP LOCKED
                """)
            .param("types", List.of(TYPE, SAFE_TYPE))
            .query((rs, i) -> new Stuck(rs.getObject("sys_id", UUID.class), rs.getString("job")))
            .list();
    for (Stuck s : stuck) {
      boolean unknown = "needs_check".equals(s.job());
      jdbc.sql(
              """
              UPDATE "sys_workflow_run"
                 SET "status" = ?, "error" = ?, "ended_on" = CASE WHEN ? THEN NULL ELSE now() END,
                     "sys_updated_on" = now(), "sys_mod_count" = "sys_mod_count" + 1
               WHERE "sys_id" = ?
              """)
          .param(unknown ? WorkflowRuns.NEEDS_CHECK : WorkflowRuns.ERROR)
          .param(
              unknown
                  ? "The server stopped during a REST call. Check the other system before retrying"
                  : "The REST call job ended without a result")
          .param(unknown)
          .param(s.id())
          .update();
      log.warn("Workflow run {} stopped during a REST call ({})", s.id(), s.job());
    }
  }

  private static Map<String, String> strings(JsonNode node) {
    Map<String, String> out = new LinkedHashMap<>();
    if (node.isObject()) {
      for (Map.Entry<String, JsonNode> e : node.properties()) {
        JsonNode v = e.getValue();
        if (v != null && !v.isNull() && !v.isMissingNode()) {
          out.put(e.getKey(), v.isValueNode() ? v.asString() : v.toString());
        }
      }
    }
    return out;
  }

  private static JsonNode parse(String body) {
    if (body == null || body.isBlank()) {
      return null;
    }
    try {
      return WorkflowValues.JSON.readTree(body);
    } catch (RuntimeException e) {
      return null;
    }
  }

  // ---------------------------------------------------------------- 작업 종류

  /** 다시 보내면 안 되는 호출: 서버가 꺼지면 {@code needs_check} */
  @Component
  static class UnsafeJob implements JobHandler {
    private final WorkflowOutbound outbound;

    UnsafeJob(WorkflowOutbound outbound) {
      this.outbound = outbound;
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
      return CALL_TIMEOUT.plusSeconds(30);
    }

    @Override
    public void run(RecordContext ctx, Job job) {
      outbound.run(ctx, job);
    }

    @Override
    public void reconcile(JdbcClient jdbc) {
      outbound.reconcile(jdbc);
    }
  }

  /** 다시 보내도 안전한 호출: 서버가 꺼지면 작업 큐가 다시 실행한다 */
  @Component
  static class SafeJob implements JobHandler {
    private final WorkflowOutbound outbound;

    SafeJob(WorkflowOutbound outbound) {
      this.outbound = outbound;
    }

    @Override
    public String type() {
      return SAFE_TYPE;
    }

    @Override
    public Mode mode() {
      return Mode.EXTERNAL;
    }

    @Override
    public Duration timeout() {
      return CALL_TIMEOUT.plusSeconds(30);
    }

    @Override
    public boolean retrySafe() {
      return true;
    }

    @Override
    public void run(RecordContext ctx, Job job) {
      outbound.run(ctx, job);
    }
  }
}
