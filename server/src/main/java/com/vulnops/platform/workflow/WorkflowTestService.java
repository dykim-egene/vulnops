package com.vulnops.platform.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.workflow.WorkflowSimulator.Change;
import com.vulnops.platform.workflow.WorkflowSimulator.Request;
import com.vulnops.platform.workflow.WorkflowSimulator.Result;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * 저장한 시험 (P-13 §10, M8.4e-2a): 모의 실행 조건과 기대 결과(끝 상태·지나간 단계·지나간 스텝·대상 레코드의 마지막 필드 값)를 저장해 두고 초안이나
 * 게시할 정의로 모두 실행한다. 실행은 모의 실행과 같다(시험하는 사람의 권한, 항상 롤백). 하나라도 실패하면 게시를 거부한다.
 */
@Service
class WorkflowTestService {

  static final String PASSED = "passed";
  static final String FAILED = "failed";

  /** 시작하지 않은 실행(트리거 조건에 맞지 않음)의 끝 상태 */
  static final String NOT_STARTED = "not_started";

  /** 기대와 다른 항목 */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Mismatch(String path, Object expected, Object actual) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record TestResult(
      @JsonProperty("sys_id") UUID sysId,
      String name,
      boolean passed,
      /** 모의 실행을 할 수 없었던 이유 (조건이 틀림 등) */
      String error,
      List<Mismatch> mismatches) {}

  private final RecordService records;
  private final WorkflowService workflows;
  private final WorkflowSimulator simulator;

  WorkflowTestService(
      RecordService records, WorkflowService workflows, WorkflowSimulator simulator) {
    this.records = records;
    this.workflows = workflows;
    this.simulator = simulator;
  }

  /**
   * 사용 중인 시험을 모두 실행하고 마지막 결과를 남긴다.
   *
   * @param definition 시험할 정의 (null이면 초안)
   */
  List<TestResult> run(RecordContext ctx, UUID workflow, JsonNode definition) {
    workflows.workflowFor(ctx, workflow);
    JsonNode def = definition != null ? definition : workflows.draft(ctx, workflow).definition();
    List<TestResult> results = new ArrayList<>();
    for (RecordData test : activeTests(ctx, workflow)) {
      TestResult r = runOne(ctx, workflow, def, test);
      results.add(r);
      remember(ctx, test.sysId(), r);
    }
    return results;
  }

  /** 게시 전 검사 (호출자가 정의를 검사한 뒤): 실패한 시험이 있으면 400 {@code WORKFLOW_TEST_FAILED} */
  void requirePassing(RecordContext ctx, UUID workflow, JsonNode definition) {
    List<TestResult> failed =
        run(ctx, workflow, definition).stream().filter(r -> !r.passed()).toList();
    if (failed.isEmpty()) {
      return;
    }
    throw new ApiException(
        HttpStatus.BAD_REQUEST,
        "WORKFLOW_TEST_FAILED",
        Msg.of("server.workflow.test.failed", failed.size()),
        failed.stream().flatMap(r -> errors(r).stream()).toList());
  }

  /** 실패한 시험 하나 → 항목별 오류 ({@code tests.{이름}.{항목}}) */
  private static List<FieldError> errors(TestResult r) {
    if (r.error() != null) {
      return List.of(
          new FieldError("tests." + r.name(), Msg.of("server.workflow.test.error", r.error())));
    }
    return r.mismatches().stream()
        .map(m ->
            new FieldError(
                "tests." + r.name() + "." + m.path(),
                Msg.of(
                    "server.workflow.test.mismatch",
                    String.valueOf(m.expected()),
                    String.valueOf(m.actual()))))
        .toList();
  }

  private List<RecordData> activeTests(RecordContext ctx, UUID workflow) {
    return records
        .query(
            ctx,
            WorkflowService.TEST,
            EncodedQuery.parse("workflow=" + workflow + "^active=true^ORDERBYname"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  private TestResult runOne(
      RecordContext ctx, UUID workflow, JsonNode definition, RecordData test) {
    String name = (String) test.get("name");
    JsonNode req = WorkflowService.parse((String) test.get("request"));
    JsonNode expected = WorkflowService.parse((String) test.get("expected"));
    Request request;
    try {
      request = request(definition, req);
    } catch (IllegalArgumentException e) {
      return new TestResult(
          test.sysId(), name, false, "Invalid test conditions (" + e.getMessage() + ")", List.of());
    }
    Result result;
    try {
      result = simulator.simulate(ctx, workflow, request);
    } catch (ApiException e) {
      return new TestResult(test.sysId(), name, false, e.getMessage(), List.of());
    }
    List<Mismatch> mismatches = compare(ctx, definition, request, expected, result);
    if (result.error() != null && !mismatches.isEmpty()) {
      mismatches = new ArrayList<>(mismatches);
      mismatches.add(new Mismatch("error", null, result.error()));
    }
    return new TestResult(test.sysId(), name, mismatches.isEmpty(), null, mismatches);
  }

  /** 저장한 조건 → 모의 실행 요청 */
  private static Request request(JsonNode definition, JsonNode req) {
    JsonNode r = req == null ? WorkflowValues.JSON.createObjectNode() : req;
    String sysId = WorkflowCompiler.text(r.path("sys_id"));
    return new Request(
        definition,
        sysId == null ? null : UUID.fromString(sysId),
        objectMap(r.path("values")),
        objectMap(r.path("inputs")),
        stringMap(r.path("outcomes")),
        stringMap(r.path("approvals")),
        stringMap(r.path("waits")),
        r.path("event").isObject() ? stringMap(r.path("event")) : null);
  }

  private static Map<String, Object> objectMap(JsonNode n) {
    Map<String, Object> out = new LinkedHashMap<>();
    if (n.isObject()) {
      n.properties().forEach(e -> out.put(e.getKey(), WorkflowActions.plain(e.getValue())));
    }
    return out;
  }

  private static Map<String, String> stringMap(JsonNode n) {
    Map<String, String> out = new LinkedHashMap<>();
    if (n.isObject()) {
      n.properties().forEach(e -> out.put(e.getKey(), WorkflowCompiler.text(e.getValue())));
    }
    return out;
  }

  // ---------------------------------------------------------------- 비교

  /** 적은 기대 항목만 비교한다 */
  private List<Mismatch> compare(
      RecordContext ctx, JsonNode definition, Request req, JsonNode expected, Result r) {
    List<Mismatch> out = new ArrayList<>();
    if (expected == null || !expected.isObject()) {
      return out;
    }
    String status = r.started() ? r.status() : NOT_STARTED;
    String wantStatus = WorkflowCompiler.text(expected.path("status"));
    if (wantStatus != null && !wantStatus.equals(status)) {
      out.add(new Mismatch("status", wantStatus, status));
    }
    List<String> stages = new ArrayList<>();
    List<String> passed = new ArrayList<>();
    for (JsonNode s : r.steps() == null ? List.<JsonNode>of() : r.steps()) {
      String id = s.path("step_id").asString(null);
      if ("stage".equals(s.path("step_type").asString(null))) {
        stages.add(id);
      } else if ("completed".equals(s.path("status").asString(null))) {
        passed.add(id);
      }
    }
    if (expected.path("stages").isArray()) {
      List<String> want = strings(expected.path("stages"));
      if (!want.equals(stages)) {
        out.add(new Mismatch("stages", want, stages));
      }
    }
    if (expected.path("steps").isArray()) {
      List<String> missing =
          strings(expected.path("steps")).stream().filter(s -> !passed.contains(s)).toList();
      if (!missing.isEmpty()) {
        out.add(new Mismatch("steps", missing, passed));
      }
    }
    if (expected.path("values").isObject() && !expected.path("values").isEmpty()) {
      Map<String, Object> actual = finalValues(ctx, definition, req, r);
      expected
          .path("values")
          .properties()
          .forEach(e -> {
            String want = WorkflowCompiler.text(e.getValue());
            Object got = actual.get(e.getKey());
            String gotText = got == null ? null : String.valueOf(got);
            if (gotText != null && gotText.isBlank()) {
              gotText = null;
            }
            if (!Objects.equals(want, gotText)) {
              out.add(new Mismatch("values." + e.getKey(), want, gotText));
            }
          });
    }
    return out;
  }

  /** 대상 레코드의 마지막 값: 바뀐 필드는 모의 실행의 값, 그 밖은 기존 레코드(지금 값) 또는 넣은 값 */
  private Map<String, Object> finalValues(
      RecordContext ctx, JsonNode definition, Request req, Result r) {
    String table = WorkflowCompiler.text(definition.path("trigger").path("table"));
    Map<String, Object> values = new HashMap<>();
    if (table == null) {
      return values;
    }
    if (req.sysId() != null) {
      records
          .get(ctx, table, req.sysId(), DisplayMode.FALSE)
          .ifPresent(rec -> rec.values().forEach(values::put));
    } else if (req.values() != null) {
      values.putAll(req.values());
    }
    Change target = null;
    for (Change c : r.changes() == null ? List.<Change>of() : r.changes()) {
      if (!table.equals(c.table())) {
        continue;
      }
      if (req.sysId() != null ? req.sysId().equals(c.sysId()) : "insert".equals(c.operation())) {
        target = c;
        break;
      }
    }
    if (target != null && target.fields() != null) {
      values.putAll(target.fields());
    }
    return values;
  }

  private static List<String> strings(JsonNode array) {
    List<String> out = new ArrayList<>();
    array.forEach(n -> out.add(n.asString()));
    return out;
  }

  // ---------------------------------------------------------------- 마지막 결과

  /** 마지막 결과는 운영 기록이다: Update Set에 남기지 않는다 */
  private void remember(RecordContext ctx, UUID test, TestResult r) {
    Map<String, Object> v = new HashMap<>();
    v.put("last_result", r.passed() ? PASSED : FAILED);
    v.put("last_message", r.passed() ? null : truncate(summary(r)));
    v.put("last_run_on", OffsetDateTime.now(ZoneOffset.UTC));
    records.update(
        WorkflowService.system(ctx).withCaptureMode(CaptureMode.NONE),
        WorkflowService.TEST,
        test,
        v,
        null,
        false);
  }

  static String summary(TestResult r) {
    if (r.error() != null) {
      return r.error();
    }
    return String.join(
        "; ",
        r.mismatches().stream()
            .map(m -> m.path() + ": expected " + m.expected() + ", got " + m.actual())
            .toList());
  }

  private static String truncate(String s) {
    return s == null || s.length() <= 4000 ? s : s.substring(0, 3999) + "…";
  }
}
