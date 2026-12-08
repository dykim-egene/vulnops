package com.vulnops.platform.script;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.BusinessRuleRunner;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.RecordMatcher;
import com.vulnops.platform.script.ScriptCache.BusinessRule;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Business Rule 실행 (P-06 §3). 테이블 계층(부모 → 자식)의 활성 BR을 order·이름 순으로 실행하고, condition(encoded query)이
 * 맞는 것만 실행한다.
 *
 * <ul>
 *   <li>before에서 {@code current.setAbortAction(true)} → 409 RECORD_ABORTED, 저장 안 함
 *   <li>스크립트 오류 → {@link ScriptException} (트랜잭션 롤백, 응답은 일반 메시지, 상세는 syslog). after도 롤백 (결정 로그)
 *   <li>async는 after 다음에 작업 큐에 등록하고 커밋 후 실행한다 (P-12 §A.4). Update Set Commit 중에는 등록하지 않는다
 *   <li>Package Loader 적용 중에는 스크립트 BR을 실행하지 않는다
 *   <li>query BR은 system 컨텍스트에서 실행하지 않는다 (로그인·캐시 적재 등 내부 조회 보호)
 * </ul>
 *
 * <p>내장 규칙: {@code sys_script_include.api_name = {scope}.{name}} (스크립트 BR보다 먼저).
 */
@Component
public class ScriptBusinessRuleRunner implements BusinessRuleRunner {

  static final String INCLUDE_TABLE = "sys_script_include";

  private final ScriptCache cache;
  private final ScriptRunner runner;
  private final DictionaryService dictionary;
  private final ObjectProvider<RecordService> records;
  private final ObjectProvider<AsyncRuleJob> asyncRules;

  public ScriptBusinessRuleRunner(
      ScriptCache cache,
      ScriptRunner runner,
      DictionaryService dictionary,
      ObjectProvider<RecordService> records,
      ObjectProvider<AsyncRuleJob> asyncRules) {
    this.cache = cache;
    this.runner = runner;
    this.dictionary = dictionary;
    this.records = records;
    this.asyncRules = asyncRules;
  }

  @Override
  public void run(
      RecordContext ctx,
      TableMeta table,
      When when,
      Operation operation,
      RecordData previous,
      RecordData current) {
    if (when == When.BEFORE && current != null && INCLUDE_TABLE.equals(table.name())) {
      assignApiName(ctx, current);
    }
    if (ctx.packageApply()) {
      return;
    }
    String action = action(operation);
    String phase = when == When.BEFORE ? "before" : "after";
    RecordData subject = current != null ? current : previous;
    for (BusinessRule br : rules(ctx, table)) {
      if (!phase.equals(br.when())
          || !on(br, operation)
          || !conditionMatches(ctx, table, br, subject)) {
        continue;
      }
      ScriptRunner.RuleOutcome outcome =
          runner.runRule(ctx, br, table, action, previous, current, when == When.BEFORE);
      if (outcome.aborted()) {
        Msg message =
            outcome.messages().isEmpty()
                ? Msg.of("server.script.aborted")
                : Msg.text(String.join("\n", outcome.messages()));
        throw new ApiException(HttpStatus.CONFLICT, "RECORD_ABORTED", message);
      }
    }
    // 캡처하지 않는 쓰기 = Update Set Commit·Back out (이관은 업무 자동화를 일으키지 않는다)
    if (when == When.AFTER && ctx.captureMode() != CaptureMode.NONE) {
      for (BusinessRule br : rules(ctx, table)) {
        if (AsyncRuleJob.WHEN.equals(br.when())
            && on(br, operation)
            && conditionMatches(ctx, table, br, subject)) {
          asyncRules.getObject().enqueue(ctx, table, br, action, subject.sysId(), previous);
        }
      }
    }
  }

  @Override
  public EncodedQuery queryFilter(RecordContext ctx, TableMeta table) {
    if (ctx.system()) {
      return null;
    }
    List<String> parts = new ArrayList<>();
    for (BusinessRule br : rules(ctx, table)) {
      // when=query, 또는 when=before + action_query (ServiceNow 방식)
      boolean query = "query".equals(br.when()) || ("before".equals(br.when()) && br.onQuery());
      if (!query) {
        continue;
      }
      String q = runner.runQueryRule(ctx, br, table);
      if (q != null && !q.isBlank()) {
        parts.add(q);
      }
    }
    if (parts.isEmpty()) {
      return null;
    }
    // BR마다 OR(^OR·^NQ)을 포함할 수 있으므로 따로 파싱해 AND로 합친다
    return and(parts);
  }

  @Override
  public Map<String, Object> display(RecordContext ctx, TableMeta table, RecordData record) {
    Map<String, Object> scratchpad = new LinkedHashMap<>();
    for (BusinessRule br : rules(ctx, table)) {
      if ("display".equals(br.when()) && conditionMatches(ctx, table, br, record)) {
        scratchpad.putAll(runner.runDisplayRule(ctx, br, table, record));
      }
    }
    return scratchpad;
  }

  // ---------------------------------------------------------------- 내부

  /** 계층 BR: 부모 테이블 BR도 실행. 정렬은 전체에서 order → name */
  private List<BusinessRule> rules(RecordContext ctx, TableMeta table) {
    List<BusinessRule> all = new ArrayList<>();
    for (String t : table.hierarchy()) {
      all.addAll(cache.rules(ctx.tenant(), t));
    }
    if (table.hierarchy().size() > 1) {
      all.sort(
          Comparator.comparingInt(BusinessRule::order)
              .thenComparing(BusinessRule::name)
              .thenComparing(BusinessRule::sysId));
    }
    return all;
  }

  private static boolean on(BusinessRule br, Operation op) {
    return switch (op) {
      case CREATE -> br.onInsert();
      case WRITE -> br.onUpdate();
      case DELETE -> br.onDelete();
      default -> false;
    };
  }

  private static String action(Operation op) {
    return switch (op) {
      case CREATE -> "insert";
      case WRITE -> "update";
      case DELETE -> "delete";
      default -> "query";
    };
  }

  private boolean conditionMatches(
      RecordContext ctx, TableMeta table, BusinessRule br, RecordData record) {
    if (br.condition() == null || br.condition().isBlank() || record == null) {
      return true;
    }
    String resolved = runner.resolveDynamicValues(ctx, br.condition());
    RecordContext system = RecordContext.system(ctx.tenant());
    Map<String, TableMeta> tables = dictionary.tables(ctx.tenant());
    RecordMatcher matcher =
        new RecordMatcher(
            tables::get, (t, id) -> records.getObject().get(system, t, id, DisplayMode.FALSE));
    try {
      return matcher.matches(table, record, EncodedQuery.parse(resolved));
    } catch (ApiException e) {
      throw new ScriptException(
          ScriptException.Kind.RUNTIME,
          ScriptRunner.GENERIC_ERROR,
          "Business Rule " + br.name() + " condition error: " + e.getMessage(),
          null,
          null);
    }
  }

  private void assignApiName(RecordContext ctx, RecordData current) {
    Object name = current.get("name");
    Object scope = current.get("sys_scope");
    if (name instanceof String n && !n.isBlank()) {
      String scopeName = scope instanceof UUID id ? cache.scopeName(ctx.tenant(), id) : "global";
      current.put("api_name", scopeName + "." + n);
    }
  }

  private static EncodedQuery and(List<String> parts) {
    EncodedQuery result = null;
    for (String p : parts) {
      EncodedQuery q = EncodedQuery.parse(p);
      result = result == null ? q : result.and(q);
    }
    return result;
  }
}
