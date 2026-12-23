package com.vulnops.platform.script;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.event.EventService;
import com.vulnops.platform.i18n.DateTimeFormats;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.rest.outbound.RestMessageService;
import com.vulnops.platform.script.ScriptCache.BusinessRule;
import com.vulnops.platform.script.ScriptCache.Include;
import com.vulnops.platform.script.ScriptExecution.Frame;
import com.vulnops.platform.script.api.HostBridge;
import com.vulnops.platform.script.api.RecordHandle;
import com.vulnops.platform.script.api.RestResponseHandle;
import com.vulnops.platform.script.api.ScriptApiException;
import com.vulnops.platform.script.api.TransformHandle;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import com.vulnops.platform.workflow.WorkflowService;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.SourceSection;
import org.graalvm.polyglot.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서버 스크립트 실행 (P-06, ADR-003). 모든 스크립트는 실행 사용자 {@link RecordContext}로 동작하고, 레코드 접근은 레코드 엔진을 거친다.
 *
 * <p>한 스레드의 최상위 호출이 {@link ScriptExecution}(Context 하나, 시간 제한 하나)을 열고, 그 안에서 레코드 엔진을 거쳐 다시 실행되는
 * BR·include·ACL script는 같은 실행을 쓴다. 오류는 syslog(별도 트랜잭션)에 상세를 남기고 {@link ScriptException}으로 던진다 —
 * 레코드 엔진 트랜잭션은 롤백된다.
 */
@Service
public class ScriptRunner implements ScriptHost {

  /** BR이 아닌 프레임까지 포함한 중첩 상한 (include 체인 등) */
  static final int MAX_FRAMES = 50;

  static final String GENERIC_ERROR = "An error occurred while running a script";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ScriptEngineHolder holder;
  private final ScriptCache cache;
  private final SystemPropertyService properties;
  private final SyslogWriter syslog;
  private final ScriptProperties config;
  private final ObjectProvider<RecordService> records;
  private final ObjectProvider<RestMessageService> restMessages;
  private final ObjectProvider<EventService> events;
  private final ObjectProvider<WorkflowService> workflows;
  private final TranslationService translations;
  private final DateTimeFormats dateTimeFormats;

  public ScriptRunner(
      ScriptEngineHolder holder,
      ScriptCache cache,
      SystemPropertyService properties,
      SyslogWriter syslog,
      ScriptProperties config,
      ObjectProvider<RecordService> records,
      ObjectProvider<RestMessageService> restMessages,
      ObjectProvider<EventService> events,
      ObjectProvider<WorkflowService> workflows,
      TranslationService translations,
      DateTimeFormats dateTimeFormats) {
    this.workflows = workflows;
    this.dateTimeFormats = dateTimeFormats;
    this.translations = translations;
    this.holder = holder;
    this.cache = cache;
    this.properties = properties;
    this.syslog = syslog;
    this.config = config;
    this.records = records;
    this.restMessages = restMessages;
    this.events = events;
  }

  @Override
  public RestMessageService.Result restMessage(RestMessageService.Call call) {
    ScriptExecution ex = ScriptExecution.active();
    if (ex.outboundDenied()) {
      return RestMessageService.Result.error(
          "NOT_ALLOWED", "Workflow script steps cannot make outbound calls. Use a REST step");
    }
    RestMessageService service = restMessages.getObject();
    int max = service.maxCalls(ex.tenant());
    if (ex.nextOutboundCall() > max) {
      return RestMessageService.Result.error(
          "CALL_LIMIT", "A single script run can make up to " + max + " outbound calls");
    }
    return service.execute(ex.ctx(), call, ex.remainingMillis());
  }

  // ---------------------------------------------------------------- ScriptHost

  @Override
  public RecordService records() {
    return records.getObject();
  }

  @Override
  public void eventQueue(String name, TableMeta table, UUID document, String parm1, String parm2) {
    events.getObject().fire(ScriptExecution.active().ctx(), name, table, document, parm1, parm2);
  }

  @Override
  public String startWorkflow(String name, TableMeta table, UUID document, String inputs) {
    RecordContext ctx = ScriptExecution.active().ctx();
    Map<String, Object> values;
    try {
      values = JSON.readValue(inputs, new TypeReference<Map<String, Object>>() {});
    } catch (RuntimeException e) {
      throw new ScriptApiException("startWorkflow: inputs must be an object");
    }
    WorkflowService service = workflows.getObject();
    boolean integration =
        AuthenticatedUser.current().map(AuthenticatedUser::integration).orElse(false);
    try {
      return service
          .start(
              ctx,
              service.publishedByName(ctx, name),
              table == null ? null : table.name(),
              document,
              values,
              integration)
          .toString();
    } catch (ApiException e) {
      throw new ScriptApiException("startWorkflow: " + e.getMessage());
    }
  }

  @Override
  public Optional<String> property(String name) {
    return properties
        .get(ScriptExecution.active().tenant(), name)
        .map(SystemPropertyService.Property::value);
  }

  @Override
  public String message(String key, List<String> args) {
    ScriptExecution ex = ScriptExecution.active();
    return translations.message(ex.ctx(), ex.scope(), key, args);
  }

  @Override
  public Optional<String> formatDate(Object value) {
    return dateTimeFormats.formatter(ScriptExecution.active().ctx()).format(value);
  }

  /**
   * include(name): 이름만 쓰면 호출한 스크립트의 스코프 → global 순으로 찾는다. package_private은 같은 스코프에서만. 같은 실행 안에서는
   * 캐시하고, 순환이면 오류.
   */
  @Override
  public Value include(String name) {
    ScriptExecution ex = ScriptExecution.active();
    String callerScope = ex.scope();
    TenantKey tenant = ex.tenant();
    Optional<Include> found =
        name.contains(".")
            ? cache.include(tenant, name)
            : cache
                .include(tenant, callerScope + "." + name)
                .or(() -> cache.include(tenant, "global." + name));
    if (found.isEmpty()) {
      throw fail(ex, ScriptException.Kind.INCLUDE, "Script Include not found: " + name);
    }
    Include inc = found.get();
    if (inc.packagePrivate() && !inc.scope().equals(callerScope)) {
      throw fail(
          ex,
          ScriptException.Kind.INCLUDE,
          "Another scope ("
              + callerScope
              + ") cannot include a package_private Script Include: "
              + inc.apiName());
    }
    Value cached = ex.includes().get(inc.apiName());
    if (cached != null) {
      return cached;
    }
    if (ex.includeStack().contains(inc.apiName())) {
      List<String> chain = new ArrayList<>(ex.includeStack());
      Collections.reverse(chain);
      chain.add(inc.apiName());
      throw fail(
          ex, ScriptException.Kind.INCLUDE, "Circular include: " + String.join(" → ", chain));
    }
    ex.includeStack().push(inc.apiName());
    try {
      Value exported =
          run(
              ex.ctx(),
              new FrameSpec(
                  "sys_script_include:" + inc.name(),
                  "sys_script_include",
                  inc.sysId(),
                  inc.scope()),
              false,
              null,
              e ->
                  eval(
                      e,
                      ScriptKind.SCRIPT_INCLUDE,
                      inc.script(),
                      sourceName("sys_script_include", inc.sysId(), inc.modCount())));
      ex.includes().put(inc.apiName(), exported);
      return exported;
    } finally {
      ex.includeStack().pop();
    }
  }

  // ---------------------------------------------------------------- Business Rule

  /** BR 실행 결과: before에서 setAbortAction(true)면 aborted, gs.addErrorMessage 메시지 */
  public record RuleOutcome(boolean aborted, List<String> messages) {}

  /**
   * before/after BR.
   *
   * @param action insert / update / delete
   * @param previous update·delete의 변경 전
   * @param current insert·update의 변경 후 (before면 스크립트가 직접 수정). delete면 null — 스크립트의 current는 지울 레코드
   *     사본
   */
  public RuleOutcome runRule(
      RecordContext ctx,
      BusinessRule br,
      TableMeta table,
      String action,
      RecordData previous,
      RecordData current,
      boolean before) {
    return run(
        ctx,
        frame(br),
        true,
        null,
        ex -> {
          int start = ex.errorMessages().size();
          Value fn = eval(ex, ScriptKind.BUSINESS_RULE, br.script(), sourceName(br));
          RecordHandle cur;
          RecordHandle prev = null;
          if (current != null) {
            cur =
                RecordHandle.bound(this, table, current, previous, before, "insert".equals(action));
          } else {
            cur = RecordHandle.bound(this, table, previous.copy(), null, before, false);
          }
          if (previous != null) {
            prev = RecordHandle.bound(this, table, previous, null, false, false);
          }
          fn.execute(wrap(ex, cur), wrap(ex, prev), action, null);
          List<String> messages = ex.errorMessages();
          return new RuleOutcome(
              before && cur.aborted(), List.copyOf(messages.subList(start, messages.size())));
        });
  }

  /**
   * async BR (P-12 §A.4): 커밋 후 작업 큐에서 실행한다.
   *
   * @param previous 저장할 때의 변경 전 값
   * @param current 실행 시점의 최신 레코드. delete면 null — 스크립트의 current는 지운 레코드의 사본
   */
  public void runAsyncRule(
      RecordContext ctx,
      BusinessRule br,
      TableMeta table,
      String action,
      RecordData previous,
      RecordData current) {
    run(
        ctx,
        frame(br),
        true,
        null,
        config.asyncTimeout(),
        ex -> {
          Value fn = eval(ex, ScriptKind.BUSINESS_RULE, br.script(), sourceName(br));
          RecordHandle cur =
              current != null
                  ? RecordHandle.async(this, table, current, previous)
                  : RecordHandle.bound(this, table, previous.copy(), null, false, false);
          RecordHandle prev =
              previous == null
                  ? null
                  : RecordHandle.bound(this, table, previous, null, false, false);
          fn.execute(wrap(ex, cur), wrap(ex, prev), action, null);
          return null;
        });
  }

  /** query BR: current에 추가한 조건 (encoded query, 없으면 빈 문자열) */
  public String runQueryRule(RecordContext ctx, BusinessRule br, TableMeta table) {
    return run(
        ctx,
        frame(br),
        true,
        null,
        ex -> {
          Value fn = eval(ex, ScriptKind.BUSINESS_RULE, br.script(), sourceName(br));
          RecordHandle q = RecordHandle.queryBuilder(this, table);
          fn.execute(wrap(ex, q), null, "query", null);
          return q.getEncodedQuery();
        });
  }

  /** display BR: g_scratchpad에 넣은 값 (폼 전달은 P-08) */
  public Map<String, Object> runDisplayRule(
      RecordContext ctx, BusinessRule br, TableMeta table, RecordData record) {
    return run(
        ctx,
        frame(br),
        true,
        null,
        ex -> {
          Value fn = eval(ex, ScriptKind.BUSINESS_RULE, br.script(), sourceName(br));
          Value scratchpad = ex.api().getMember("newObject").execute();
          RecordHandle cur = RecordHandle.bound(this, table, record.copy(), null, false, false);
          fn.execute(wrap(ex, cur), null, "display", scratchpad);
          return toMap(ex.api().getMember("stringify").execute(scratchpad));
        });
  }

  // ---------------------------------------------------------------- ACL·조건 동적 값

  /** ACL script 규칙: answer 또는 return 값이 truthy인지. 스크립트 오류·시간 초과는 거부(false), 상세는 syslog. */
  public boolean evaluateAcl(
      RecordContext ctx, UUID ruleSysId, String script, TableMeta table, RecordData record) {
    try {
      return run(
          ctx,
          new FrameSpec("sys_security_acl:" + ruleSysId, "sys_security_acl", ruleSysId, "global"),
          false,
          null,
          ex -> {
            Value fn =
                eval(
                    ex,
                    ScriptKind.ACL,
                    script,
                    "sys_security_acl/" + ruleSysId + "/" + Integer.toHexString(script.hashCode()));
            Value cur =
                record == null
                    ? null
                    : wrap(ex, RecordHandle.bound(this, table, record.copy(), null, false, false));
            return truthy(fn.execute(cur));
          });
    } catch (ScriptException | ApiException e) {
      return false;
    }
  }

  /**
   * encoded query 안의 {@code javascript:표현식} 값을 실행 결과로 바꾼다 (ACL·BR condition). 결과 안의 {@code ^}는
   * {@code ^^}로 이스케이프한다.
   */
  public String resolveDynamicValues(RecordContext ctx, String condition) {
    if (condition == null || !condition.contains(JAVASCRIPT)) {
      return condition;
    }
    List<String> out = new ArrayList<>();
    for (String token : splitQuery(condition)) {
      int i = token.indexOf(JAVASCRIPT);
      if (i >= 0) {
        String value = evaluateExpression(ctx, token.substring(i + JAVASCRIPT.length()));
        token = token.substring(0, i) + value;
      }
      out.add(token.replace("^", "^^"));
    }
    return String.join("^", out);
  }

  public static final String JAVASCRIPT = "javascript:";

  /** 표현식 하나의 값 (문자열). null·undefined는 빈 문자열 */
  public String evaluateExpression(RecordContext ctx, String expression) {
    return run(
        ctx,
        new FrameSpec("javascript:", null, null, "global"),
        false,
        null,
        ex -> {
          Value v =
              eval(
                  ex,
                  ScriptKind.EXPRESSION,
                  expression,
                  "expression/" + Integer.toHexString(expression.hashCode()));
          if (v.isNull()) {
            return "";
          }
          return v.isString() ? v.asString() : v.toString();
        });
  }

  // ---------------------------------------------------------------- 백그라운드·ajax

  public record LogLine(String level, String source, String message) {}

  /**
   * @param result 완료 값의 문자열 표현 (오류면 null)
   * @param error 오류 상세 (관리자에게 보여 준다)
   */
  public record BackgroundResult(
      String result, String error, Integer line, List<LogLine> logs, long durationMs) {}

  /** 백그라운드 스크립트 (admin). 실행 사용자 권한으로 동작하며 결과·로그를 돌려준다. */
  public BackgroundResult background(RecordContext ctx, String script) {
    if (ScriptExecution.current() != null) {
      throw new IllegalStateException("background script must be top-level");
    }
    List<SyslogWriter.Entry> sink = new ArrayList<>();
    long start = System.nanoTime();
    String result = null;
    String error = null;
    Integer line = null;
    try {
      result =
          run(
              ctx,
              new FrameSpec("background", null, null, "global"),
              false,
              sink,
              ex -> {
                Value v = eval(ex, ScriptKind.BACKGROUND, script, "background.js");
                return v.isNull() ? null : v.isString() ? v.asString() : v.toString();
              });
    } catch (ScriptException e) {
      error = e.detail();
      line = e.line();
    } catch (ApiException e) {
      error = e.code() + ": " + e.getMessage();
    }
    long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    return new BackgroundResult(result, error, line, lines(sink), ms);
  }

  private static List<LogLine> lines(List<SyslogWriter.Entry> entries) {
    return entries.stream()
        .map(e ->
            new LogLine(
                e.level().name().toLowerCase(java.util.Locale.ROOT), e.source(), e.message()))
        .toList();
  }

  /**
   * 예약 작업 (P-12 §A.5). 트랜잭션 밖에서 실행하며 레코드 저장은 호출마다 커밋된다.
   *
   * @param logs 실행 로그를 더한다 (실패해도)
   */
  public void runScheduled(
      RecordContext ctx,
      UUID sysId,
      int modCount,
      String name,
      String scope,
      String script,
      Duration timeout,
      List<LogLine> logs) {
    List<SyslogWriter.Entry> sink = new ArrayList<>();
    String table = "sysauto_script";
    try {
      run(
          ctx,
          new FrameSpec(table + ":" + name, table, sysId, scope),
          false,
          sink,
          timeout,
          ex -> {
            eval(ex, ScriptKind.SCHEDULED_JOB, script, sourceName(table, sysId, modCount))
                .execute();
            return null;
          });
    } finally {
      logs.addAll(lines(sink));
    }
  }

  /**
   * 이벤트 스크립트 액션 (P-12 §A.7).
   *
   * @param eventJson 스크립트의 {@code event} (읽기 전용)
   * @param current 대상 레코드의 최신 값. 없으면 null
   */
  public void runScriptAction(
      RecordContext ctx,
      UUID sysId,
      int modCount,
      String name,
      UUID scope,
      String script,
      String eventJson,
      TableMeta table,
      RecordData current) {
    String source = "sysevent_script_action";
    run(
        ctx,
        new FrameSpec(source + ":" + name, source, sysId, cache.scopeName(ctx.tenant(), scope)),
        false,
        null,
        config.asyncTimeout(),
        ex -> {
          Value fn =
              eval(ex, ScriptKind.SCRIPT_ACTION, script, sourceName(source, sysId, modCount));
          // 변경 비교의 기준이 없으므로 changes()는 false
          RecordHandle cur =
              current == null ? null : RecordHandle.async(this, table, current, current.copy());
          fn.execute(ex.api().getMember("frozen").execute(eventJson), wrap(ex, cur));
          return null;
        });
  }

  /**
   * 워크플로우 스크립트 스텝 (P-13 §7.1, ADR-011 결정 4). 실행 사용자(system 아님)의 ACL을 따르고 외부 호출은 막는다. 호출자의 트랜잭션에서
   * 실행한다.
   *
   * @param inputsJson 스크립트의 {@code inputs} (읽기 전용)
   * @return 스크립트가 채운 {@code outputs}의 JSON
   */
  public String runWorkflowScript(
      RecordContext ctx,
      UUID version,
      String source,
      String script,
      String inputsJson,
      Duration timeout) {
    String table = "sys_workflow_version";
    return run(
        ctx,
        new FrameSpec("workflow:" + source, table, version, null),
        false,
        null,
        timeout,
        ex -> {
          ex.denyOutbound();
          Value fn = eval(ex, ScriptKind.WORKFLOW_SCRIPT, script, "workflow/" + source + ".js");
          Value outputs = ex.api().getMember("newObject").execute();
          fn.execute(ex.api().getMember("frozen").execute(inputsJson), outputs);
          Value json = ex.api().getMember("stringify").execute(outputs);
          return json.isNull() ? "{}" : json.asString();
        });
  }

  /**
   * 데이터 가져오기 매핑 스크립트 (P-14 §6): {@code row}(읽기 전용)를 받아 값을 돌려준다. 실행 사용자 권한, 외부 호출 금지.
   *
   * @param scope 가져오기 정의의 스코프 이름 ({@code include()}를 찾는 곳)
   * @return 문자열로 바꾼 값. {@code null}·{@code undefined}면 null
   */
  public String runImportValue(
      RecordContext ctx, UUID entry, String scope, String script, String rowJson) {
    return run(
        ctx,
        new FrameSpec("sys_transform_entry:" + entry, "sys_transform_entry", entry, scope),
        false,
        null,
        ex -> {
          ex.denyOutbound();
          Value fn = eval(ex, ScriptKind.IMPORT_VALUE, script, "import/" + entry + ".js");
          Value v = fn.execute(ex.api().getMember("frozen").execute(rowJson));
          if (v == null || v.isNull()) {
            return null;
          }
          if (v.isString()) {
            return v.asString();
          }
          if (v.isHostObject() || v.hasMembers() || v.hasArrayElements()) {
            Value json = ex.api().getMember("stringify").execute(v);
            return json.isNull() ? null : json.asString();
          }
          return v.toString();
        });
  }

  /**
   * 변환 맵의 저장 전 스크립트 (P-14 §6). {@code target}은 저장할 레코드이고 바꾼 값은 엔진이 저장한다.
   *
   * @param previous 갱신이면 저장된 레코드, 생성이면 null
   */
  public void runImportBefore(
      RecordContext ctx,
      UUID map,
      String scope,
      String script,
      String rowJson,
      TableMeta table,
      RecordData target,
      RecordData previous,
      TransformHandle transform) {
    boolean insert = previous == null;
    run(
        ctx,
        new FrameSpec("sys_transform_map:" + map, "sys_transform_map", map, scope),
        false,
        null,
        ex -> {
          ex.denyOutbound();
          Value fn = eval(ex, ScriptKind.IMPORT_BEFORE, script, "import/" + map + ".js");
          RecordHandle t = RecordHandle.bound(this, table, target, previous, true, insert);
          fn.execute(
              ex.api().getMember("frozen").execute(rowJson),
              wrap(ex, t),
              insert ? "insert" : "update",
              transform);
          return null;
        });
  }

  /**
   * 요청 양식 제출 스크립트 (P-15 §C.6). 실행 사용자는 제출자이고 외부 호출은 막는다. {@code current}는 저장 전 새 레코드이고 바꾼 값을 부른 쪽이
   * 저장한다. {@code current.setAbortAction(true)}로 제출을 거부할 수 있다.
   *
   * @param scope 양식의 스코프 이름 ({@code include()}를 찾는 곳)
   * @param answersJson 답 (읽기 전용)
   * @param formJson {@code form_id}·{@code title}
   */
  public RuleOutcome runRequestForm(
      RecordContext ctx,
      UUID form,
      String scope,
      String script,
      TableMeta table,
      RecordData current,
      String answersJson,
      String formJson) {
    return run(
        ctx,
        new FrameSpec("sys_request_form:" + form, "sys_request_form", form, scope),
        false,
        null,
        ex -> {
          ex.denyOutbound();
          int start = ex.errorMessages().size();
          Value fn = eval(ex, ScriptKind.REQUEST_FORM, script, "request_form/" + form + ".js");
          RecordHandle cur = RecordHandle.bound(this, table, current, null, true, true);
          fn.execute(
              wrap(ex, cur),
              ex.api().getMember("frozen").execute(answersJson),
              ex.api().getMember("frozen").execute(formJson));
          List<String> messages = ex.errorMessages();
          return new RuleOutcome(
              cur.aborted(), List.copyOf(messages.subList(start, messages.size())));
        });
  }

  /**
   * client_callable Script Include 메서드 호출 (P-06 §5 /ajax). client_callable·execute ACL 검사는
   * 호출자({@code ScriptController})가 먼저 한다.
   *
   * @return 결과 JSON 문자열
   */
  public String callAjax(RecordContext ctx, Include inc, String method, String paramsJson) {
    return run(
        ctx,
        new FrameSpec("ajax:" + inc.apiName(), "sys_script_include", inc.sysId(), inc.scope()),
        false,
        null,
        ex -> {
          Value exported = include(inc.apiName());
          if (exported == null || exported.isNull() || !exported.canInvokeMember(method)) {
            throw new ApiException(
                HttpStatus.NOT_FOUND, "METHOD_NOT_FOUND", Msg.of("server.script.methodNotFound"));
          }
          Value params =
              paramsJson == null ? null : ex.api().getMember("parse").execute(paramsJson);
          Value r = exported.invokeMember(method, params);
          Value json = ex.api().getMember("stringify").execute(r);
          return json.isNull() ? "null" : json.asString();
        });
  }

  // ---------------------------------------------------------------- Scripted REST (P-10 §3.3)

  /**
   * Scripted REST operation 실행. 실행 사용자 = 호출자(ACL 적용), 스코프 = API 스코프.
   *
   * @param requestJson 스크립트의 {@code request} (JSON 객체 문자열)
   */
  public void runRest(
      RecordContext ctx,
      String scope,
      String apiId,
      UUID operationSysId,
      int operationModCount,
      String script,
      String requestJson,
      RestResponseHandle response) {
    run(
        ctx,
        new FrameSpec("rest:" + scope + "/" + apiId, "sys_ws_operation", operationSysId, scope),
        false,
        null,
        ex -> {
          Value fn =
              eval(
                  ex,
                  ScriptKind.REST_OPERATION,
                  script,
                  sourceName("sys_ws_operation", operationSysId, operationModCount));
          Value args = ex.api().getMember("restArgs").execute(requestJson, response);
          fn.execute(args.getMember("request"), args.getMember("response"));
          return null;
        });
  }

  // ---------------------------------------------------------------- 구문 검사

  /** 구문 오류 (line·column은 1부터, 원본 스크립트 기준) */
  public record SyntaxProblem(int line, int column, String message) {}

  public List<SyntaxProblem> validate(ScriptKind kind, String script) {
    if (script == null || script.isBlank()) {
      return List.of();
    }
    try (Context c = holder.newContext()) {
      c.parse(
          Source.newBuilder(ScriptEngineHolder.LANGUAGE, kind.wrap(script), "script.js")
              .buildLiteral());
      return List.of();
    } catch (PolyglotException e) {
      if (!e.isSyntaxError()) {
        throw e;
      }
      int[] pos = position(e.getSourceLocation(), kind, script);
      return List.of(new SyntaxProblem(pos[0], pos[1], syntaxMessage(e.getMessage())));
    }
  }

  /** condition(encoded query) 안 {@code javascript:} 표현식들의 구문 오류. 줄 번호는 표현식 기준 */
  public List<SyntaxProblem> validateCondition(String condition) {
    if (condition == null || !condition.contains(JAVASCRIPT)) {
      return List.of();
    }
    List<SyntaxProblem> out = new ArrayList<>();
    for (String token : splitQuery(condition)) {
      int i = token.indexOf(JAVASCRIPT);
      if (i >= 0) {
        String expression = token.substring(i + JAVASCRIPT.length());
        if (expression.isBlank()) {
          out.add(new SyntaxProblem(1, 1, "No expression after javascript:"));
        } else {
          out.addAll(validate(ScriptKind.EXPRESSION, expression));
        }
      }
    }
    return out;
  }

  /** condition의 {@code javascript:} 값을 문법 검사용 자리값으로 바꾼 것 */
  public static String withPlaceholders(String condition) {
    if (condition == null || !condition.contains(JAVASCRIPT)) {
      return condition;
    }
    List<String> out = new ArrayList<>();
    for (String token : splitQuery(condition)) {
      int i = token.indexOf(JAVASCRIPT);
      if (i >= 0) {
        token = token.substring(0, i) + "0";
      }
      out.add(token.replace("^", "^^"));
    }
    return String.join("^", out);
  }

  // ---------------------------------------------------------------- 실행 골격

  private record FrameSpec(String source, String table, UUID sysId, String scope) {}

  private <T> T run(
      RecordContext ctx,
      FrameSpec spec,
      boolean businessRule,
      List<SyslogWriter.Entry> sink,
      Function<ScriptExecution, T> body) {
    return run(ctx, spec, businessRule, sink, config.syncTimeout(), body);
  }

  /**
   * @param timeout 최상위 실행일 때의 시간 제한. 중첩 실행은 바깥 실행의 제한을 쓴다
   */
  private <T> T run(
      RecordContext ctx,
      FrameSpec spec,
      boolean businessRule,
      List<SyslogWriter.Entry> sink,
      Duration timeout,
      Function<ScriptExecution, T> body) {
    ScriptExecution ex = ScriptExecution.current();
    boolean owner = ex == null;
    if (!owner && !ex.tenant().equals(ctx.tenant())) {
      throw new IllegalStateException("tenant mismatch in nested script execution");
    }
    if (owner) {
      ex = open(ctx, timeout);
    }
    try {
      ex.push(new Frame(spec.source(), spec.table(), spec.sysId(), spec.scope(), ctx));
      try {
        if (businessRule && ex.businessRuleDepth() > config.maxDepth()) {
          throw fail(
              ex,
              ScriptException.Kind.DEPTH,
              "Business Rule nesting depth exceeds " + config.maxDepth());
        }
        if (ex.depth() > MAX_FRAMES) {
          throw fail(ex, ScriptException.Kind.DEPTH, "Script nesting depth exceeds " + MAX_FRAMES);
        }
        return body.apply(ex);
      } catch (PolyglotException e) {
        throw translate(ex, e);
      } catch (ScriptException | ApiException e) {
        throw e;
      } catch (RuntimeException e) {
        if (ex.timedOut()) {
          throw timeout(ex);
        }
        throw e;
      } finally {
        ex.pop();
      }
    } finally {
      if (owner) {
        close(ex, ctx, sink);
      }
    }
  }

  private ScriptExecution open(RecordContext ctx, Duration timeout) {
    Context context = holder.newContext();
    ScriptExecution ex = new ScriptExecution(context, ctx.tenant());
    ex.bind();
    try {
      ex.api(context.eval(holder.prelude()).execute(new HostBridge(this)));
    } catch (RuntimeException e) {
      ex.unbind();
      context.close(true);
      throw e;
    }
    ex.deadline(System.nanoTime() + timeout.toNanos(), timeout);
    ex.watchdog(
        holder
            .watchdog()
            .schedule(
                () -> {
                  ex.markTimedOut();
                  try {
                    context.close(true);
                  } catch (RuntimeException ignored) {
                    // 이미 닫힘
                  }
                },
                timeout.toMillis(),
                TimeUnit.MILLISECONDS));
    return ex;
  }

  private void close(ScriptExecution ex, RecordContext ctx, List<SyslogWriter.Entry> sink) {
    ex.watchdog().cancel(false);
    ex.unbind();
    try {
      ex.context().close(true);
    } catch (RuntimeException ignored) {
      // 시간 초과로 이미 닫힘
    }
    List<SyslogWriter.Entry> logs = ex.logs();
    if (sink != null) {
      sink.addAll(logs);
    }
    syslog.write(ex.tenant(), ctx.actor(), logs);
  }

  private Value eval(ScriptExecution ex, ScriptKind kind, String script, String name) {
    Source source =
        Source.newBuilder(ScriptEngineHolder.LANGUAGE, kind.wrap(script), name).buildLiteral();
    return ex.context().eval(source);
  }

  private static Value wrap(ScriptExecution ex, RecordHandle handle) {
    return handle == null ? null : ex.api().getMember("wrap").execute(handle);
  }

  /** PolyglotException → 던질 예외. 스크립트 오류는 syslog에 한 번만 남긴다. */
  private RuntimeException translate(ScriptExecution ex, PolyglotException e) {
    if (ex.timedOut() || e.isCancelled()) {
      return timeout(ex);
    }
    if (e.isHostException()) {
      Throwable host = e.asHostException();
      if (host instanceof ScriptException se) {
        return se;
      }
      if (host instanceof ScriptApiException api) {
        return fail(ex, ScriptException.Kind.RUNTIME, api.getMessage() + location(e), line(e));
      }
      if (host instanceof ApiException api) {
        if (ex.markLogged(api)) {
          ex.log(
              SyslogWriter.Level.WARN,
              "Record engine error " + api.code() + ": " + api.getMessage() + location(e));
        }
        return api;
      }
      if (host instanceof RuntimeException re) {
        if (ex.markLogged(re)) {
          ex.log(
              SyslogWriter.Level.ERROR,
              "Host error: " + re.getClass().getSimpleName() + location(e));
        }
        return re;
      }
      return fail(ex, ScriptException.Kind.RUNTIME, "Host error" + location(e), line(e));
    }
    if (e.isResourceExhausted()) {
      return fail(
          ex, ScriptException.Kind.TIMEOUT, "The script statement limit was exceeded", null);
    }
    if (e.isSyntaxError()) {
      return fail(
          ex,
          ScriptException.Kind.SYNTAX,
          "Syntax error: " + syntaxMessage(e.getMessage()) + location(e),
          line(e));
    }
    return fail(ex, ScriptException.Kind.RUNTIME, e.getMessage() + location(e), line(e));
  }

  private ScriptException timeout(ScriptExecution ex) {
    ScriptException se =
        new ScriptException(
            ScriptException.Kind.TIMEOUT,
            GENERIC_ERROR,
            "The script was stopped because it exceeded the time limit ("
                + ex.timeout().toMillis()
                + "ms)",
            null,
            null);
    if (ex.markTimeoutLogged()) {
      ex.log(SyslogWriter.Level.ERROR, se.detail());
    }
    return se;
  }

  private static ScriptException fail(
      ScriptExecution ex, ScriptException.Kind kind, String detail) {
    return fail(ex, kind, detail, null);
  }

  private static ScriptException fail(
      ScriptExecution ex, ScriptException.Kind kind, String detail, Integer line) {
    ScriptException se = new ScriptException(kind, GENERIC_ERROR, detail, line, null);
    ex.markLogged(se);
    ex.log(SyslogWriter.Level.ERROR, detail);
    return se;
  }

  private static String location(PolyglotException e) {
    Integer line = line(e);
    return line == null ? "" : " (line " + line + ")";
  }

  private static Integer line(PolyglotException e) {
    SourceSection s = e.getSourceLocation();
    if (s == null || !s.isAvailable() || "prelude.js".equals(s.getSource().getName())) {
      return null;
    }
    return s.getStartLine();
  }

  private static int[] position(SourceSection s, ScriptKind kind, String script) {
    if (s == null || !s.isAvailable()) {
      return new int[] {1, 1};
    }
    int lines = (int) script.lines().count();
    int line = Math.min(s.getStartLine(), Math.max(lines, 1));
    int column =
        s.getStartLine() == 1 ? s.getStartColumn() - kind.prefixLength() : s.getStartColumn();
    if (s.getStartLine() > line) {
      column = 1;
    }
    return new int[] {line, Math.max(column, 1)};
  }

  /** GraalJS 구문 오류 메시지의 "이름:줄:열 " 접두어 제거 */
  private static String syntaxMessage(String message) {
    if (message == null) {
      return "Syntax error";
    }
    int i = message.indexOf(' ');
    String head = i > 0 ? message.substring(0, i) : "";
    return head.contains(".js") && i > 0 ? message.substring(i + 1) : message;
  }

  private static boolean truthy(Value v) {
    if (v == null || v.isNull()) {
      return false;
    }
    if (v.isBoolean()) {
      return v.asBoolean();
    }
    if (v.isNumber()) {
      double d = v.asDouble();
      return d != 0 && !Double.isNaN(d);
    }
    if (v.isString()) {
      return !v.asString().isEmpty();
    }
    return true;
  }

  private static Map<String, Object> toMap(Value json) {
    if (json == null || json.isNull()) {
      return Map.of();
    }
    return JSON.readValue(json.asString(), new TypeReference<LinkedHashMap<String, Object>>() {});
  }

  private static FrameSpec frame(BusinessRule br) {
    return new FrameSpec("sys_script:" + br.name(), "sys_script", br.sysId(), br.scope());
  }

  private static String sourceName(BusinessRule br) {
    return sourceName("sys_script", br.sysId(), br.modCount());
  }

  private static String sourceName(String table, UUID sysId, int modCount) {
    return table + "/" + sysId + "/" + modCount + ".js";
  }

  /** encoded query를 {@code ^}로 나눈다 ({@code ^^}는 값 안의 {@code ^}) */
  private static List<String> splitQuery(String query) {
    List<String> tokens = new ArrayList<>();
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < query.length(); i++) {
      char ch = query.charAt(i);
      if (ch == '^') {
        if (i + 1 < query.length() && query.charAt(i + 1) == '^') {
          sb.append('^');
          i++;
        } else {
          tokens.add(sb.toString());
          sb.setLength(0);
        }
      } else {
        sb.append(ch);
      }
    }
    tokens.add(sb.toString());
    return tokens;
  }
}
