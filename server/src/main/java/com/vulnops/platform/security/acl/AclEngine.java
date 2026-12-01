package com.vulnops.platform.security.acl;

import com.vulnops.common.ApiException;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.AccessEvaluator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.QuerySqlTranslator;
import com.vulnops.platform.record.query.RecordMatcher;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * ACL 엔진 (P-05 §3). 가장 구체적인 수준 하나만 평가하고, 수준 안에서는 OR, 규칙 안에서는 Role·condition·script AND, 어느 수준에도 규칙이
 * 없으면 거부한다.
 *
 * <p>script 규칙은 P-06 전까지 실패로 처리한다 (규칙별로 한 번 경고 로그). condition의 dot-walk 참조 레코드는 레코드 엔진(system
 * 컨텍스트)으로 읽는다.
 */
@Component
public class AclEngine implements AccessEvaluator {

  public static final String ADMIN = "admin";
  static final String WILDCARD = "*";

  private static final Logger log = LoggerFactory.getLogger(AclEngine.class);

  private final AclCache cache;
  private final DictionaryService dictionary;
  private final ObjectProvider<RecordService> records;
  private final Set<UUID> warned = ConcurrentHashMap.newKeySet();

  public AclEngine(
      AclCache cache, DictionaryService dictionary, ObjectProvider<RecordService> records) {
    this.cache = cache;
    this.dictionary = dictionary;
    this.records = records;
  }

  // ---------------------------------------------------------------- AccessEvaluator

  @Override
  public boolean checkRecord(
      RecordContext ctx, TableMeta table, Operation operation, RecordData record) {
    if (ctx.system()) {
      return true;
    }
    Level level = recordLevel(ctx, table, op(operation));
    if (level == null) {
      return false;
    }
    Evaluation ev = new Evaluation(ctx);
    return level.rules().stream().anyMatch(r -> ev.passes(r, table, record));
  }

  @Override
  public List<String> checkFields(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData record,
      Collection<String> fields) {
    if (ctx.system()) {
      return List.of();
    }
    Evaluation ev = new Evaluation(ctx);
    List<String> denied = new ArrayList<>();
    for (String element : fields) {
      Optional<FieldMeta> field = table.field(element);
      if (field.isEmpty() || field.get().isSystem()) {
        continue;
      }
      Level level = fieldLevel(ctx, table, element, operation);
      if (level == null || level.rules().stream().noneMatch(r -> ev.passes(r, table, record))) {
        denied.add(element);
      }
    }
    return denied;
  }

  @Override
  public void removeUnreadableFields(RecordContext ctx, TableMeta table, List<RecordData> rows) {
    if (ctx.system() || rows.isEmpty()) {
      return;
    }
    Evaluation ev = new Evaluation(ctx);
    Map<String, Optional<Level>> levels = new HashMap<>();
    for (RecordData row : rows) {
      // 판정은 원래 값으로 하고(조건이 다른 필드를 볼 수 있음) 제거는 마지막에 한다
      List<String> denied = new ArrayList<>();
      for (String element : row.values().keySet()) {
        Optional<FieldMeta> field = table.field(element);
        if (field.isEmpty() || field.get().isSystem()) {
          continue;
        }
        Optional<Level> level =
            levels.computeIfAbsent(
                element, e -> Optional.ofNullable(fieldLevel(ctx, table, e, Operation.READ)));
        boolean allowed =
            level.isPresent()
                && level.get().rules().stream().anyMatch(r -> ev.passes(r, table, row));
        if (!allowed) {
          denied.add(element);
        }
      }
      denied.forEach(row::remove);
    }
  }

  @Override
  public ReadFilter readFilter(RecordContext ctx, TableMeta table) {
    if (ctx.system()) {
      return ReadFilter.ALL;
    }
    Level level = recordLevel(ctx, table, op(Operation.READ));
    if (level == null) {
      return ReadFilter.NONE;
    }
    EncodedQuery combined = null;
    for (AclRule rule : level.rules()) {
      if (adminOverride(ctx, rule)) {
        return ReadFilter.ALL;
      }
      if (!roleOk(ctx, rule)) {
        continue;
      }
      if (rule.hasScript()) {
        warnScript(rule);
        continue;
      }
      if (!rule.hasCondition()) {
        return ReadFilter.ALL;
      }
      Optional<EncodedQuery> q = sqlCondition(ctx, table, rule);
      if (q.isPresent()) {
        combined = combined == null ? q.get() : combined.or(q.get());
      }
    }
    return combined == null ? ReadFilter.NONE : new ReadFilter(ReadFilter.Kind.CONDITION, combined);
  }

  @Override
  public boolean canQueryField(RecordContext ctx, TableMeta table, String path) {
    if (ctx.system()) {
      return true;
    }
    Map<String, TableMeta> tables = dictionary.tables(ctx.tenant());
    TableMeta current = table;
    for (String element : path.split("\\.")) {
      Optional<FieldMeta> field = current.activeField(element);
      if (field.isEmpty()) {
        return true; // 알 수 없는 필드 오류는 쿼리 변환기가 낸다
      }
      if (!field.get().isSystem() && !unconditionalRead(ctx, current, element)) {
        return false;
      }
      if (!field.get().isReference() || (current = tables.get(field.get().reference())) == null) {
        return true;
      }
    }
    return true;
  }

  // ---------------------------------------------------------------- 디버그

  /** 판정 설명 (P-05 §7 디버그 API). sysId가 없으면 condition은 평가하지 않는다 (null). */
  public Explanation explain(
      RecordContext ctx, String tableName, Operation operation, UUID sysId, String field) {
    TableMeta table =
        dictionary
            .table(ctx.tenant(), tableName)
            .orElseThrow(() ->
                new ApiException(
                    org.springframework.http.HttpStatus.NOT_FOUND,
                    "TABLE_NOT_FOUND",
                    "Table not found"));
    RecordData record = null;
    if (sysId != null) {
      record =
          records
              .getObject()
              .get(RecordContext.system(ctx.tenant()), tableName, sysId, DisplayMode.FALSE)
              .orElseThrow(() ->
                  new ApiException(
                      org.springframework.http.HttpStatus.NOT_FOUND,
                      "RECORD_NOT_FOUND",
                      "Record not found"));
    }
    Level level =
        field == null
            ? recordLevel(ctx, table, op(operation))
            : fieldLevel(ctx, table, field, operation);
    List<RuleResult> results = new ArrayList<>();
    boolean allowed = false;
    Evaluation ev = new Evaluation(ctx);
    if (level != null) {
      for (AclRule r : level.rules()) {
        boolean roleOk = roleOk(ctx, r);
        Boolean conditionOk =
            !r.hasCondition()
                ? Boolean.TRUE
                : record == null ? null : ev.condition(r, table, record);
        boolean scriptOk = !r.hasScript();
        boolean admin = adminOverride(ctx, r);
        boolean passed = admin || (roleOk && scriptOk && Boolean.TRUE.equals(conditionOk));
        allowed |= passed;
        results.add(
            new RuleResult(
                r.sysId(), r.name(), r.roles(), roleOk, conditionOk, scriptOk, admin, passed));
      }
    }
    return new Explanation(
        table.name(), op(operation), field, level == null ? null : level.name(), allowed, results);
  }

  public record Explanation(
      String table,
      String operation,
      String field,
      String matchedLevel,
      boolean allowed,
      List<RuleResult> rules) {}

  public record RuleResult(
      UUID sysId,
      String name,
      Set<String> roles,
      boolean roleOk,
      Boolean conditionOk,
      boolean scriptOk,
      boolean adminOverride,
      boolean passed) {}

  // ---------------------------------------------------------------- 수준 매칭 (§3.1)

  private record Level(String name, List<AclRule> rules) {}

  /** record: T → 부모 → … → 루트 → * */
  private Level recordLevel(RecordContext ctx, TableMeta table, String operation) {
    for (String name : table.hierarchy().reversed()) {
      List<AclRule> rules = cache.rules(ctx.tenant(), AclRule.RECORD, operation, name);
      if (!rules.isEmpty()) {
        return new Level(name, rules);
      }
    }
    List<AclRule> rules = cache.rules(ctx.tenant(), AclRule.RECORD, operation, WILDCARD);
    return rules.isEmpty() ? null : new Level(WILDCARD, rules);
  }

  /** field: T.F → T.* → 부모.F → 부모.* → … → *.F → *.*. create 규칙이 어느 수준에도 없으면 write로 대체 (§3.3). */
  private Level fieldLevel(RecordContext ctx, TableMeta table, String element, Operation op) {
    Level level = fieldLevel(ctx, table, element, op(op));
    if (level == null && op == Operation.CREATE) {
      return fieldLevel(ctx, table, element, op(Operation.WRITE));
    }
    return level;
  }

  private Level fieldLevel(RecordContext ctx, TableMeta table, String element, String operation) {
    List<String> names = new ArrayList<>();
    for (String t : table.hierarchy().reversed()) {
      names.add(t + "." + element);
      names.add(t + ".*");
    }
    names.add("*." + element);
    names.add("*.*");
    for (String name : names) {
      List<AclRule> rules = cache.rules(ctx.tenant(), AclRule.FIELD, operation, name);
      if (!rules.isEmpty()) {
        return new Level(name, rules);
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- 규칙 평가 (§3.2)

  /** 행과 무관하게 통과하는 read 규칙이 있는지 (쿼리·정렬 허용 기준) */
  private boolean unconditionalRead(RecordContext ctx, TableMeta table, String element) {
    Level level = fieldLevel(ctx, table, element, Operation.READ);
    return level != null
        && level.rules().stream()
            .anyMatch(r ->
                adminOverride(ctx, r) || (roleOk(ctx, r) && !r.hasCondition() && !r.hasScript()));
  }

  private static boolean adminOverride(RecordContext ctx, AclRule rule) {
    return rule.adminOverrides() && ctx.hasRole(ADMIN);
  }

  private static boolean roleOk(RecordContext ctx, AclRule rule) {
    return rule.roles().isEmpty() || rule.roles().stream().anyMatch(ctx::hasRole);
  }

  /** 목록 SQL로 내릴 condition. 동적 값·필드 오류가 있으면 그 규칙은 실패(empty). */
  private Optional<EncodedQuery> sqlCondition(RecordContext ctx, TableMeta table, AclRule rule) {
    Optional<String> resolved = resolve(ctx, rule);
    if (resolved.isEmpty()) {
      return Optional.empty();
    }
    try {
      EncodedQuery q = EncodedQuery.parse(resolved.get());
      // 변환 가능 여부만 확인 (실제 SQL은 RecordService가 같은 변환기로 만든다)
      new QuerySqlTranslator(table, dictionary.tables(ctx.tenant())::get).where(q);
      return Optional.of(q);
    } catch (ApiException e) {
      warnCondition(rule, e);
      return Optional.empty();
    }
  }

  private Optional<String> resolve(RecordContext ctx, AclRule rule) {
    Optional<String> resolved = AclConditions.resolve(rule.condition(), ctx.userSysId());
    if (resolved.isEmpty() && warned.add(rule.sysId())) {
      log.warn("ACL {} condition의 javascript: 동적 값은 P-06 전까지 지원하지 않아 실패로 처리합니다", rule.sysId());
    }
    return resolved;
  }

  private void warnScript(AclRule rule) {
    if (warned.add(rule.sysId())) {
      log.warn("ACL {} script 규칙은 P-06 전까지 실패로 처리합니다", rule.sysId());
    }
  }

  private void warnCondition(AclRule rule, ApiException e) {
    if (warned.add(rule.sysId())) {
      log.warn("ACL {} condition을 평가할 수 없어 실패로 처리합니다: {}", rule.sysId(), e.getMessage());
    }
  }

  private static String op(Operation operation) {
    return operation.name().toLowerCase(Locale.ROOT);
  }

  /** 한 엔진 호출 안의 판정 재사용 (P-05 §5): (규칙, 레코드) → condition 결과, 참조 레코드 조회 결과 */
  private final class Evaluation {

    private final RecordContext ctx;
    private final Map<String, Boolean> conditions = new HashMap<>();
    private RecordMatcher matcher;

    Evaluation(RecordContext ctx) {
      this.ctx = ctx;
    }

    boolean passes(AclRule rule, TableMeta table, RecordData record) {
      if (adminOverride(ctx, rule)) {
        return true;
      }
      if (!roleOk(ctx, rule)) {
        return false;
      }
      if (rule.hasScript()) {
        warnScript(rule);
        return false;
      }
      return !rule.hasCondition() || condition(rule, table, record);
    }

    boolean condition(AclRule rule, TableMeta table, RecordData record) {
      if (record == null) {
        return false;
      }
      String key = rule.sysId() + ":" + (record.sysId() == null ? "new" : record.sysId());
      Boolean cached = conditions.get(key);
      if (cached != null) {
        return cached;
      }
      boolean result = evaluate(rule, table, record);
      conditions.put(key, result);
      return result;
    }

    private boolean evaluate(AclRule rule, TableMeta table, RecordData record) {
      Optional<String> resolved = resolve(ctx, rule);
      if (resolved.isEmpty()) {
        return false;
      }
      try {
        return matcher().matches(table, record, EncodedQuery.parse(resolved.get()));
      } catch (ApiException e) {
        warnCondition(rule, e);
        return false;
      }
    }

    private RecordMatcher matcher() {
      if (matcher == null) {
        Map<String, TableMeta> tables = dictionary.tables(ctx.tenant());
        RecordContext system = RecordContext.system(ctx.tenant());
        matcher =
            new RecordMatcher(
                tables::get, (t, id) -> records.getObject().get(system, t, id, DisplayMode.FALSE));
      }
      return matcher;
    }
  }
}
