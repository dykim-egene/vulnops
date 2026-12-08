package com.vulnops.platform.rest.explorer;

import com.vulnops.common.ApiException;
import com.vulnops.common.MessageResolver;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 테스트 컬렉션 실행 (P-10 §4.4). order 순으로 동기 실행하고, 실패해도 다음 테스트를 이어 간다. {@code ${var}}는 컬렉션 실행 변수로 치환하고,
 * {@code extract}로 응답에서 변수를 뽑아 다음 테스트에 넘긴다. 결과는 run_id로 묶어 {@code sys_rest_test_result}에 저장한다 — 응답
 * 본문은 저장하지 않는다.
 */
@Service
public class RestTestRunner {

  static final String COLLECTION = "sys_rest_test_collection";
  static final String TEST = "sys_rest_test";
  static final String RESULT = "sys_rest_test_result";
  static final int MAX_TESTS = 100;
  static final Duration MAX_RUN = Duration.ofMinutes(5);
  static final Pattern VAR = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]{0,63})}");
  static final List<String> OPS =
      List.of("equals", "not_equals", "exists", "not_exists", "contains");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  public record TestResult(
      UUID test, String name, int status, boolean passed, long durationMs, String message) {}

  public record Run(UUID runId, String runAs, int passed, int failed, List<TestResult> results) {}

  private final RecordService records;
  private final RestExplorerService explorer;
  private final MessageResolver messages;

  public RestTestRunner(
      RecordService records, RestExplorerService explorer, MessageResolver messages) {
    this.records = records;
    this.explorer = explorer;
    this.messages = messages;
  }

  public Run run(RecordContext ctx, UUID collectionId, String runAs, String callerAuthorization) {
    RestExplorerService.requireExplorer(ctx);
    records
        .get(ctx, COLLECTION, collectionId, DisplayMode.FALSE)
        .orElseThrow(RecordErrors::recordNotFound);
    List<RecordData> tests =
        records
            .query(
                ctx,
                TEST,
                EncodedQuery.parse(
                    "collection=" + collectionId + "^active=true^ORDERBYorder^ORDERBYname"),
                MAX_TESTS + 1,
                0,
                DisplayMode.FALSE)
            .rows();
    if (tests.size() > MAX_TESTS) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "TOO_MANY_TESTS", Msg.of("server.rest.test.tooMany", MAX_TESTS));
    }

    UUID runId = UUID.randomUUID();
    long deadline = System.nanoTime() + MAX_RUN.toNanos();
    Map<String, String> vars = new LinkedHashMap<>();
    List<TestResult> results = new ArrayList<>();
    String runAsLabel = null;
    for (RecordData t : tests) {
      UUID testId = (UUID) t.get("sys_id");
      String name = (String) t.get("name");
      TestResult r;
      if (System.nanoTime() > deadline) {
        r =
            new TestResult(
                testId, name, 0, false, 0, messages.resolve(Msg.of("server.rest.test.skipped")));
      } else {
        try {
          RestExplorerService.Result res =
              explorer.execute(ctx, request(t, vars, runAs), callerAuthorization);
          runAsLabel = res.runAs();
          List<Msg> failures = check(t, res, vars);
          r =
              new TestResult(
                  testId,
                  name,
                  res.status(),
                  failures.isEmpty(),
                  res.durationMs(),
                  failures.isEmpty()
                      ? null
                      : failures.stream().map(messages::resolve).collect(Collectors.joining("; ")));
        } catch (ApiException e) {
          if (e.status() == HttpStatus.FORBIDDEN || e.status() == HttpStatus.UNAUTHORIZED) {
            throw e; // 실행 권한 문제는 컬렉션 전체 실패
          }
          r = new TestResult(testId, name, 0, false, 0, messages.resolve(e.msg()));
        }
      }
      results.add(r);
    }
    save(ctx, collectionId, runId, runAsLabel, results);
    int passed = (int) results.stream().filter(TestResult::passed).count();
    return new Run(runId, runAsLabel, passed, results.size() - passed, results);
  }

  // ---------------------------------------------------------------- 요청 조립

  static RestExplorerService.Request request(RecordData t, Map<String, String> vars, String runAs) {
    return new RestExplorerService.Request(
        (String) t.get("http_method"),
        substitute((String) t.get("path"), vars),
        stringMap((String) t.get("query"), vars, "query"),
        stringMap((String) t.get("headers"), vars, "headers"),
        substitute((String) t.get("body"), vars),
        runAs);
  }

  static String substitute(String text, Map<String, String> vars) {
    if (text == null) {
      return null;
    }
    Matcher m = VAR.matcher(text);
    StringBuilder sb = new StringBuilder();
    while (m.find()) {
      String v = vars.get(m.group(1));
      if (v == null) {
        throw RestExplorerService.bad(
            "UNKNOWN_VARIABLE", Msg.of("server.rest.test.unknownVariable", m.group(1)));
      }
      m.appendReplacement(sb, Matcher.quoteReplacement(v));
    }
    m.appendTail(sb);
    return sb.toString();
  }

  private static Map<String, String> stringMap(
      String json, Map<String, String> vars, String field) {
    Map<String, String> out = new LinkedHashMap<>();
    if (json == null || json.isBlank()) {
      return out;
    }
    JsonNode node =
        parse(json)
            .filter(JsonNode::isObject)
            .orElseThrow(() ->
                RestExplorerService.bad(
                    "INVALID_TEST", Msg.of("server.rest.jsonObjectNamed", field)));
    for (Map.Entry<String, JsonNode> e : node.properties()) {
      out.put(
          e.getKey(),
          substitute(
              e.getValue().isString() ? e.getValue().asString() : e.getValue().toString(), vars));
    }
    return out;
  }

  // ---------------------------------------------------------------- 판정

  static List<Msg> check(RecordData t, RestExplorerService.Result res, Map<String, String> vars) {
    List<Msg> failures = new ArrayList<>();
    Object expected = t.get("expected_status");
    if (expected instanceof Number n && n.intValue() != res.status()) {
      failures.add(Msg.of("server.rest.test.status", res.status(), n.intValue()));
    }
    String assertions = (String) t.get("assertions");
    String extract = (String) t.get("extract");
    boolean needsBody =
        (assertions != null && !assertions.isBlank()) || (extract != null && !extract.isBlank());
    if (!needsBody) {
      return failures;
    }
    Optional<JsonNode> body = res.truncated() ? Optional.empty() : parse(res.body());
    if (body.isEmpty()) {
      failures.add(Msg.of("server.rest.test.body"));
      return failures;
    }
    if (assertions != null && !assertions.isBlank()) {
      JsonNode list = parse(assertions).filter(JsonNode::isArray).orElse(null);
      if (list == null) {
        failures.add(Msg.of("server.rest.test.assertions"));
      } else {
        for (JsonNode a : list) {
          assertOne(body.get(), a).ifPresent(failures::add);
        }
      }
    }
    if (extract != null && !extract.isBlank()) {
      JsonNode map = parse(extract).filter(JsonNode::isObject).orElse(null);
      if (map == null) {
        failures.add(Msg.of("server.rest.test.extract"));
      } else {
        for (Map.Entry<String, JsonNode> e : map.properties()) {
          String path = e.getValue().asString();
          Optional<JsonNode> v = safeRead(body.get(), path);
          if (v.isEmpty() || v.get().isNull() || v.get().isContainer()) {
            failures.add(Msg.of("server.rest.test.noVariableValue", e.getKey(), path));
          } else {
            vars.put(e.getKey(), v.get().asString());
          }
        }
      }
    }
    return failures;
  }

  private static Optional<Msg> assertOne(JsonNode body, JsonNode a) {
    String path = a.path("path").asString("");
    String op = a.path("op").asString("equals");
    if (!OPS.contains(op)) {
      return Optional.of(Msg.of("server.rest.test.unsupportedOp", op));
    }
    Optional<Msg> invalid = JsonPathLite.validate(path);
    if (invalid.isPresent()) {
      return invalid;
    }
    Optional<JsonNode> actual = JsonPathLite.read(body, path);
    JsonNode expected = a.get("value");
    boolean ok =
        switch (op) {
          case "exists" -> actual.isPresent();
          case "not_exists" -> actual.isEmpty();
          case "equals" -> actual.isPresent() && same(actual.get(), expected);
          case "not_equals" -> actual.isEmpty() || !same(actual.get(), expected);
          default -> actual.isPresent() && contains(actual.get(), expected);
        };
    return ok
        ? Optional.empty()
        : Optional.of(
            Msg.of(
                "server.rest.test.assertFailed",
                path,
                op,
                expected == null ? "" : " " + expected,
                actual
                    .<Object>map(v -> clip(v.toString()))
                    .orElseGet(() -> Msg.of("server.rest.test.none"))));
  }

  /** 값 노드는 문자열로 비교 (Table API가 숫자를 문자열로 줄 수 있으므로) */
  static boolean same(JsonNode actual, JsonNode expected) {
    if (expected == null) {
      return actual.isNull();
    }
    if (actual.isValueNode() && expected.isValueNode()) {
      return actual.asString("").equals(expected.asString(""));
    }
    return actual.equals(expected);
  }

  private static boolean contains(JsonNode actual, JsonNode expected) {
    if (expected == null) {
      return false;
    }
    if (actual.isArray()) {
      for (JsonNode n : actual) {
        if (same(n, expected)) {
          return true;
        }
      }
      return false;
    }
    return actual.isValueNode() && actual.asString("").contains(expected.asString(""));
  }

  private static Optional<JsonNode> safeRead(JsonNode body, String path) {
    return JsonPathLite.validate(path).isPresent()
        ? Optional.empty()
        : JsonPathLite.read(body, path);
  }

  private static Optional<JsonNode> parse(String json) {
    if (json == null || json.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.ofNullable(JSON.readTree(json));
    } catch (JacksonException e) {
      return Optional.empty();
    }
  }

  private static String clip(String s) {
    return s.length() > 200 ? s.substring(0, 200) + "…" : s;
  }

  // ---------------------------------------------------------------- 저장

  private void save(
      RecordContext ctx, UUID collectionId, UUID runId, String runAs, List<TestResult> results) {
    // 결과는 운영 기록 — 실행자는 결과 테이블 create ACL이 없어도 된다. sys_created_by는 실행자
    RecordContext system = RecordContext.system(ctx.tenant(), ctx.actor());
    for (TestResult r : results) {
      Map<String, Object> v = new LinkedHashMap<>();
      v.put("collection", collectionId);
      v.put("test", r.test());
      v.put("run_id", runId);
      v.put("run_as", runAs == null ? null : clip(runAs));
      v.put("status", r.status());
      v.put("passed", r.passed());
      v.put("duration_ms", (int) Math.min(Integer.MAX_VALUE, r.durationMs()));
      v.put(
          "message",
          r.message() == null
              ? null
              : r.message().length() > 4000 ? r.message().substring(0, 3999) + "…" : r.message());
      records.insert(system, RESULT, v);
    }
  }
}
