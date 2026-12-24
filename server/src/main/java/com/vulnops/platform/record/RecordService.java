package com.vulnops.platform.record;

import static com.vulnops.platform.record.query.QuerySqlTranslator.ROOT_ALIAS;
import static com.vulnops.platform.record.query.QuerySqlTranslator.quote;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.common.SysIds;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.JobStore;
import com.vulnops.platform.mail.EmailStore;
import com.vulnops.platform.record.pipeline.AccessEvaluator;
import com.vulnops.platform.record.pipeline.AccessEvaluator.ReadFilter;
import com.vulnops.platform.record.pipeline.AuditWriter;
import com.vulnops.platform.record.pipeline.BusinessRuleRunner;
import com.vulnops.platform.record.pipeline.BusinessRuleRunner.When;
import com.vulnops.platform.record.pipeline.CommitNotifier;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.RecordWriteListener;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.pipeline.UpdateSetCapture;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.QuerySqlTranslator;
import com.vulnops.platform.record.query.RecordMatcher;
import com.vulnops.platform.security.crypto.FieldCipher;
import com.vulnops.tenant.TenantJdbc;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 단일 데이터 경로 (P-03). 모든 테이블 읽기·쓰기는 이 서비스를 거친다.
 *
 * <p>ACL (P-05): 쓰기는 레코드 + 필드 ACL을 1단계에서 검사, 단건 read 거부는 404, 목록은 ACL condition을 SQL WHERE에 붙이고 읽을
 * 수 없는 필드는 응답에서 뺀다.
 *
 * <p>쓰기 경로 순서 (server/CLAUDE.md, 변경 금지): ACL → BR before → 딕셔너리 검증 → 저장(sys_mod_count 증가) → 감사 →
 * Update Set 캡처 → BR after → (커밋 후) 딕셔너리 캐시 무효화. 모두 한 테넌트 트랜잭션 안에서 실행된다.
 *
 * <p>SQL 식별자는 {@link DictionaryService}가 돌려준 테이블·필드 이름만 인용해서 쓰고, 값은 모두 바인딩한다.
 */
@Service
public class RecordService {

  public static final int DEFAULT_LIMIT = 20;
  public static final int MAX_LIMIT = 1000;

  /**
   * dot-walk 대상 일괄 조회 단위: "sys_idIN" + UUID(36)+쉼표 × n이 Encoded Query 최대 8000자 안에 들어가게 (216개 미만)
   */
  private static final int PATH_BATCH = 200;

  /** 서버가 관리하는 운영 테이블. system 컨텍스트만 쓸 수 있다. */
  static final Set<String> SYSTEM_MANAGED_TABLES =
      Set.of(
          "sys_user_session",
          "sys_package_history",
          "sys_number_counter",
          "syslog",
          // 로그인 기록 (P-17 §A.4): LoginLogWriter만
          "sys_login_log",
          "sysauto_run",
          "sysevent",
          // 내 알림 설정 (P-12 §B.6): 본인 설정 API로만
          "sys_user_notification",
          // 결재 (P-23 §3): 결재 엔진만
          "sys_approval_request",
          "sys_approval_line",
          "sys_approval",
          // SLA 측정 (P-16 §5): SLA 엔진만
          "sys_sla_record",
          // 데이터 가져오기 (P-14 §3.4): 가져오기 서비스만
          "sys_import_set",
          // 워크플로우 (P-13 §14.1): 게시한 버전·초안·실행은 워크플로우 엔진만
          "sys_workflow_version",
          "sys_workflow_draft",
          "sys_workflow_run",
          "sys_workflow_step_run",
          "sys_workflow_task",
          "sys_workflow_action_version",
          "sys_workflow_action_draft",
          // Update Set 이관 상태 (P-07 §4): 상태 전이는 Update Set API로만
          "sys_remote_update_set",
          "sys_remote_update_entry",
          "sys_update_preview_problem",
          "sys_update_backout");

  /** 전용 저장 코드만 쓰는 테이블. system 컨텍스트도 레코드 엔진으로는 쓸 수 없다. */
  private static final Set<String> STORE_ONLY_TABLES =
      Set.of(
          AuditWriter.TABLE,
          JobStore.TABLE,
          EmailStore.TABLE,
          EmailStore.LOG_TABLE,
          // 원본 행은 ImportRowStore만 쓴다 (P-14 §3.5)
          "sys_import_row");

  private static final String SQLSTATE_UNIQUE = "23505";

  /** sys_prevent_protected_delete 트리거 (P-01) */
  private static final String SQLSTATE_PROTECTED = "23001";

  private final TenantJdbc tenantJdbc;
  private final DictionaryService dictionary;
  private final AccessEvaluator access;
  private final BusinessRuleRunner businessRules;
  private final RecordValidator validator;
  private final AuditWriter audit;
  private final UpdateSetCapture capture;
  private final RecordNumbering numbering;
  private final DisplayValueResolver displayValues;
  private final PasswordEncoder passwordEncoder;
  private final FieldCipher fieldCipher;
  private final List<SchemaWriteHook> schemaHooks;
  private final CommitNotifier commitNotifier;
  private final List<RecordWriteListener> writeListeners;

  public RecordService(
      TenantJdbc tenantJdbc,
      DictionaryService dictionary,
      AccessEvaluator access,
      BusinessRuleRunner businessRules,
      RecordValidator validator,
      AuditWriter audit,
      UpdateSetCapture capture,
      RecordNumbering numbering,
      DisplayValueResolver displayValues,
      PasswordEncoder passwordEncoder,
      FieldCipher fieldCipher,
      List<SchemaWriteHook> schemaHooks,
      CommitNotifier commitNotifier,
      List<RecordWriteListener> writeListeners) {
    this.tenantJdbc = tenantJdbc;
    this.dictionary = dictionary;
    this.access = access;
    this.businessRules = businessRules;
    this.validator = validator;
    this.audit = audit;
    this.capture = capture;
    this.numbering = numbering;
    this.displayValues = displayValues;
    this.passwordEncoder = passwordEncoder;
    this.fieldCipher = fieldCipher;
    this.schemaHooks = List.copyOf(schemaHooks);
    this.commitNotifier = commitNotifier;
    this.writeListeners = List.copyOf(writeListeners);
  }

  /** 테이블 메타 (없으면 404). Table API의 fields 검증 등에 쓴다. */
  public TableMeta table(RecordContext ctx, String table) {
    return dictionary.table(ctx.tenant(), table).orElseThrow(RecordErrors::tableNotFound);
  }

  // ---------------------------------------------------------------- 읽기

  public Optional<RecordData> get(
      RecordContext ctx, String tableName, UUID sysId, DisplayMode display) {
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          TableMeta table = table(ctx, tableName);
          // 단건 read 거부는 존재 여부를 숨기려고 404와 같은 결과 (P-05 §3.4)
          Optional<RecordData> row =
              select(jdbc, table, sysId, false)
                  .filter(r -> access.checkRecord(ctx, table, Operation.READ, r))
                  .filter(r -> matchesQueryRules(ctx, jdbc, table, r));
          row.ifPresent(r -> access.removeUnreadableFields(ctx, table, List.of(r)));
          if (row.isPresent() && display != DisplayMode.FALSE) {
            displayValues.resolve(ctx, jdbc, table, List.of(row.get()), tables(ctx));
          }
          return row;
        });
  }

  public QueryResult query(
      RecordContext ctx,
      String tableName,
      EncodedQuery query,
      int limit,
      int offset,
      DisplayMode display) {
    if (limit < 1 || offset < 0) {
      throw RecordErrors.badRequest("INVALID_PARAMETER", Msg.of("server.record.paging"));
    }
    int effectiveLimit = Math.min(limit, MAX_LIMIT);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          TableMeta table = table(ctx, tableName);
          ReadFilter filter = access.readFilter(ctx, table);
          if (filter.kind() == ReadFilter.Kind.NONE) {
            return new QueryResult(List.of(), 0);
          }
          // 읽을 수 없는 필드로 거르거나 정렬하면 값을 추론할 수 있으므로 400 (P-05 §3.4)
          for (String path : query.fieldPaths()) {
            if (!access.canQueryField(ctx, table, path)) {
              throw RecordErrors.invalidQuery(Msg.of("server.query.fieldDenied", path));
            }
          }
          QuerySqlTranslator sql = new QuerySqlTranslator(table, tables(ctx));
          String where = sql.where(query);
          if (filter.kind() == ReadFilter.Kind.CONDITION) {
            // 파라미터 순서 = SQL 순서 (사용자 조건 → ACL 조건 → query BR)
            where = where + " AND " + sql.where(filter.condition());
          }
          // query BR (P-06): 사용자 쿼리와 무관하게 AND. 필드 read ACL 검사 대상이 아니다 (관리자가 정의한 조건)
          EncodedQuery ruleFilter = businessRules.queryFilter(ctx, table);
          if (ruleFilter != null) {
            where = where + " AND " + sql.where(ruleFilter);
          }
          String order = sql.orderBy(query);
          String from = " FROM " + sql.from();
          List<Object> params = new ArrayList<>(sql.params());

          long total =
              jdbc.sql("SELECT count(*)" + from + " WHERE " + where)
                  .params(params)
                  .query(Long.class)
                  .single();
          List<Object> pageParams = new ArrayList<>(params);
          pageParams.add(effectiveLimit);
          pageParams.add(offset);
          List<RecordData> fetched =
              jdbc.sql(
                      "SELECT "
                          + selectList(table)
                          + from
                          + " WHERE "
                          + where
                          + " ORDER BY "
                          + order
                          + " LIMIT ? OFFSET ?")
                  .params(pageParams)
                  .query((rs, i) -> mapRow(rs, table))
                  .list();
          List<RecordData> rows = fetched;
          if (filter.kind() == ReadFilter.Kind.ROW_CHECK) {
            rows =
                fetched.stream()
                    .filter(r -> access.checkRecord(ctx, table, Operation.READ, r))
                    .toList();
          }
          access.removeUnreadableFields(ctx, table, rows);
          if (display != DisplayMode.FALSE) {
            displayValues.resolve(ctx, jdbc, table, rows, tables(ctx));
          }
          return new QueryResult(rows, total, fetched.size() - rows.size());
        });
  }

  /**
   * dot-walk 경로 값을 행에 {@code "a.b"} 키로 채운다 (Table API {@code fields}, 리스트 컬럼 — P-09 §7.1). 각 단계 대상
   * 레코드는 {@link #get}과 같은 ACL로 읽고, 읽을 수 없으면 값을 채우지 않는다.
   *
   * @param paths {@link FieldPaths#resolve}로 검증된 경로
   */
  public void resolvePaths(
      RecordContext ctx,
      TableMeta table,
      List<RecordData> rows,
      List<String> paths,
      DisplayMode display) {
    Map<String, TableMeta> all = dictionary.tables(ctx.tenant());
    Map<String, Optional<RecordData>> cache = new HashMap<>();
    for (String path : paths) {
      List<FieldMeta> chain = FieldPaths.resolve(table, path, all).orElse(null);
      if (chain == null || chain.size() < 2) {
        continue;
      }
      // 단계마다 대상 레코드를 sys_idIN으로 모아 읽는다 (행마다 get()이면 요청 하나에 조회 수천 번)
      List<RecordData> current = new ArrayList<>(rows);
      for (int i = 0; i < chain.size() - 1; i++) {
        FieldMeta hop = chain.get(i);
        String target = hop.reference();
        Set<UUID> missing = new LinkedHashSet<>();
        for (RecordData r : current) {
          if (r != null
              && r.get(hop.element()) instanceof UUID id
              && !cache.containsKey(target + "/" + id)) {
            missing.add(id);
          }
        }
        fetchByIds(ctx, target, missing, display, cache);
        List<RecordData> next = new ArrayList<>(current.size());
        for (RecordData r : current) {
          next.add(
              r != null && r.get(hop.element()) instanceof UUID id
                  ? cache.getOrDefault(target + "/" + id, Optional.empty()).orElse(null)
                  : null);
        }
        current = next;
      }
      String last = chain.getLast().element();
      for (int k = 0; k < rows.size(); k++) {
        RecordData end = current.get(k);
        RecordData row = rows.get(k);
        if (end != null && end.has(last)) {
          row.put(path, end.get(last));
          end.displayValue(last).ifPresent(d -> row.putDisplayValue(path, d));
        }
      }
    }
  }

  /** {@link #query}와 같은 ACL로 sys_id 목록을 나눠 읽어 cache에 넣는다. 읽지 못한 id는 빈 값. */
  private void fetchByIds(
      RecordContext ctx,
      String table,
      Set<UUID> ids,
      DisplayMode display,
      Map<String, Optional<RecordData>> cache) {
    List<UUID> list = List.copyOf(ids);
    for (int from = 0; from < list.size(); from += PATH_BATCH) {
      List<UUID> chunk = list.subList(from, Math.min(list.size(), from + PATH_BATCH));
      String in = chunk.stream().map(UUID::toString).collect(Collectors.joining(","));
      for (RecordData r :
          query(ctx, table, EncodedQuery.parse("sys_idIN" + in), chunk.size(), 0, display).rows()) {
        cache.put(table + "/" + r.sysId(), Optional.of(r));
      }
      chunk.forEach(id -> cache.putIfAbsent(table + "/" + id, Optional.empty()));
    }
  }

  /** 저장된 암호문 한 건 ({@link #encryptedValues}) */
  public record EncryptedValue(UUID sysId, String stored) {}

  /**
   * {@code password2} 필드의 저장된 암호문 (P-10 §6.2 rekey 전용). 조회 경로는 비밀 컬럼을 돌려주지 않으므로 이 내부 API만 원문을 읽는다.
   * system 컨텍스트만, 딕셔너리에 있는 활성 password2 필드만 허용한다 (식별자는 메타로 확인 후 인용).
   */
  public List<EncryptedValue> encryptedValues(RecordContext ctx, String tableName, String column) {
    if (!ctx.system()) {
      throw new IllegalStateException("encryptedValues requires a system context");
    }
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          TableMeta table = table(ctx, tableName);
          FieldMeta f =
              table
                  .activeField(column)
                  .filter(m -> m.type() == FieldType.ENCRYPTED)
                  .orElseThrow(() ->
                      RecordErrors.badRequest(
                          "INVALID_PARAMETER", Msg.of("server.record.notSecretField", column)));
          return jdbc.sql(
                  "SELECT \"sys_id\", "
                      + quote(f.element())
                      + " AS v FROM "
                      + quote(f.table())
                      + " WHERE "
                      + quote(f.element())
                      + " IS NOT NULL ORDER BY \"sys_id\"")
              .query((rs, i) ->
                  new EncryptedValue(rs.getObject("sys_id", UUID.class), rs.getString("v")))
              .list();
        });
  }

  public long count(RecordContext ctx, String tableName, EncodedQuery query) {
    return query(ctx, tableName, query, 1, 0, DisplayMode.FALSE).totalCount();
  }

  /** 단건 조회도 query BR 조건을 만족해야 보인다 (목록과 같은 결과) */
  private boolean matchesQueryRules(
      RecordContext ctx, JdbcClient jdbc, TableMeta table, RecordData row) {
    EncodedQuery ruleFilter = businessRules.queryFilter(ctx, table);
    if (ruleFilter == null) {
      return true;
    }
    Function<String, TableMeta> tables = tables(ctx);
    return new RecordMatcher(
            tables,
            (t, id) -> {
              TableMeta ref = tables.apply(t);
              return ref == null ? Optional.empty() : select(jdbc, ref, id, false);
            })
        .matches(table, row, ruleFilter);
  }

  // ---------------------------------------------------------------- 쓰기

  public RecordData insert(RecordContext ctx, String tableName, Map<String, Object> input) {
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          TableMeta table = writableTable(ctx, tableName);
          Map<String, Object> changes = validator.convertInput(ctx, table, input, true);
          RecordData record = new RecordData(table.name(), defaults(jdbc, table, ctx));
          changes.forEach(record::put);
          if (record.sysId() == null) {
            record.put("sys_id", SysIds.newId());
          }
          // 1. ACL (레코드 + 입력 필드)
          requireAccess(ctx, table, Operation.CREATE, record);
          requireFields(ctx, table, Operation.CREATE, record, changes.keySet());
          // 2. BR before
          businessRules.run(ctx, table, When.BEFORE, Operation.CREATE, null, record);
          // 3. 검증 (자동번호는 검증 전에 채운다 — number가 mandatory일 수 있음)
          assignNumber(jdbc, table, record);
          hooks(table)
              .forEach(
                  h -> h.beforeValidate(event(ctx, jdbc, table, Operation.CREATE, null, record)));
          Map<String, Object> changed = new LinkedHashMap<>(record.values());
          validator.sanitizeHtml(table, record, changed, tables(ctx));
          validator.validateRecord(jdbc, table, record, changed, tables(ctx));
          hooks(table)
              .forEach(h -> h.beforeSave(event(ctx, jdbc, table, Operation.CREATE, null, record)));
          // 4. 저장 (+ 4a DDL)
          insertRow(jdbc, ctx, table, record);
          markDictionaryDirty(ctx, table);
          hooks(table)
              .forEach(h -> h.afterSave(event(ctx, jdbc, table, Operation.CREATE, null, record)));
          RecordData saved = select(jdbc, table, record.sysId(), false).orElseThrow();
          afterWrite(
              ctx, jdbc, table, Operation.CREATE, null, saved, secretFields(table, changed, true));
          return readable(ctx, table, saved);
        });
  }

  /**
   * 부분 수정 (PATCH). {@code replace=true}면 입력에 없는 일반 필드를 null로 둔다 (PUT).
   *
   * @param expectedModCount null이면 검사하지 않음 (If-Match 없음)
   */
  public RecordData update(
      RecordContext ctx,
      String tableName,
      UUID sysId,
      Map<String, Object> input,
      Integer expectedModCount,
      boolean replace) {
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          TableMeta table = writableTable(ctx, tableName);
          RecordData previous =
              select(jdbc, table, sysId, true).orElseThrow(RecordErrors::recordNotFound);
          // 1. ACL
          requireAccess(ctx, table, Operation.WRITE, previous);
          if (expectedModCount != null && expectedModCount != previous.modCount()) {
            throw RecordErrors.modCountConflict();
          }
          Map<String, Object> effectiveInput = new LinkedHashMap<>(input);
          if (replace) {
            for (FieldMeta f : table.allFields()) {
              if (f.active()
                  && f.type().hasColumn()
                  && !f.isSystem()
                  && !f.type().isSecret()
                  && (!f.readOnly() || ctx.system())) {
                effectiveInput.putIfAbsent(f.element(), null);
              }
            }
          }
          Map<String, Object> changes = validator.convertInput(ctx, table, effectiveInput, false);
          // 1. ACL 필드: 요청에 포함된 필드 (PUT이 비운 필드는 실제로 바뀌는 것만)
          List<String> requested =
              changes.keySet().stream()
                  .filter(k ->
                      input.containsKey(k)
                          || RecordValidator.differs(previous.get(k), changes.get(k)))
                  .toList();
          requireFields(ctx, table, Operation.WRITE, previous, requested);
          RecordData current = previous.copy();
          changes.forEach(current::put);
          // 2. BR before
          businessRules.run(ctx, table, When.BEFORE, Operation.WRITE, previous, current);
          Map<String, Object> changed = new LinkedHashMap<>();
          for (Map.Entry<String, Object> e : current.values().entrySet()) {
            FieldMeta f = table.field(e.getKey()).orElse(null);
            if (f == null || !storable(ctx, f)) {
              continue;
            }
            boolean secretInput = f.type().isSecret() && changes.containsKey(e.getKey());
            if (secretInput || RecordValidator.differs(previous.get(e.getKey()), e.getValue())) {
              changed.put(e.getKey(), e.getValue());
            }
          }
          if (changed.isEmpty()) {
            return readable(ctx, table, previous);
          }
          // 3. 검증
          validator.sanitizeHtml(table, current, changed, tables(ctx));
          validator.validateRecord(jdbc, table, current, changed, tables(ctx));
          hooks(table)
              .forEach(
                  h -> h.beforeSave(event(ctx, jdbc, table, Operation.WRITE, previous, current)));
          // 4. 저장 (+ 4a DDL)
          updateRow(jdbc, ctx, table, sysId, previous.modCount(), changed);
          markDictionaryDirty(ctx, table);
          hooks(table)
              .forEach(
                  h -> h.afterSave(event(ctx, jdbc, table, Operation.WRITE, previous, current)));
          RecordData saved = select(jdbc, table, sysId, false).orElseThrow();
          afterWrite(
              ctx,
              jdbc,
              table,
              Operation.WRITE,
              previous,
              saved,
              secretFields(table, changed, false));
          return readable(ctx, table, saved);
        });
  }

  public void delete(RecordContext ctx, String tableName, UUID sysId, Integer expectedModCount) {
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          TableMeta requested = writableTable(ctx, tableName);
          RecordData found =
              select(jdbc, requested, sysId, true).orElseThrow(RecordErrors::recordNotFound);
          // 부모 테이블로 지워도 실제 클래스의 계층 전체를 지운다 (ADR-006)
          TableMeta table = actualClass(ctx, requested, found);
          RecordData previous =
              table == requested ? found : select(jdbc, table, sysId, true).orElseThrow();
          requireAccess(ctx, table, Operation.DELETE, previous);
          if (expectedModCount != null && expectedModCount != previous.modCount()) {
            throw RecordErrors.modCountConflict();
          }
          for (SchemaWriteHook h : hooks(table)) {
            Map<String, Object> soft =
                h.deleteAsUpdate(event(ctx, jdbc, table, Operation.DELETE, previous, null));
            if (soft != null) {
              update(ctx, table.name(), sysId, soft, null, false);
              return null;
            }
          }
          businessRules.run(ctx, table, When.BEFORE, Operation.DELETE, previous, null);
          hooks(table)
              .forEach(
                  h -> h.beforeSave(event(ctx, jdbc, table, Operation.DELETE, previous, null)));
          try {
            for (String t : table.hierarchy().reversed()) {
              jdbc.sql("DELETE FROM " + quote(t) + " WHERE \"sys_id\" = ?").param(sysId).update();
            }
          } catch (DataAccessException e) {
            throw translate(e);
          }
          markDictionaryDirty(ctx, table);
          hooks(table)
              .forEach(h -> h.afterSave(event(ctx, jdbc, table, Operation.DELETE, previous, null)));
          afterWrite(ctx, jdbc, table, Operation.DELETE, previous, null, Set.of());
          return null;
        });
  }

  // ---------------------------------------------------------------- 내부

  /**
   * 5~8단계: 감사 → Update Set 캡처 → BR after → 커밋 후 캐시 무효화
   *
   * @param secretFields 이번 쓰기로 값이 바뀐 비밀 타입 필드 (조회 결과에 없으므로 감사에 따로 넘긴다)
   */
  private void afterWrite(
      RecordContext ctx,
      JdbcClient jdbc,
      TableMeta table,
      Operation op,
      RecordData previous,
      RecordData current,
      Set<String> secretFields) {
    // 부모 테이블로 쓴 경우에도 실제 클래스 기준으로 감사·캡처한다 (P-03 §8: payload = 레코드 전체)
    RecordData any = current != null ? current : previous;
    TableMeta actual = actualClass(ctx, table, any);
    RecordData actualCurrent = current;
    // previous는 이미 변경됐으므로 다시 읽지 않는다 (캡처는 sys_mod_count만 사용). delete는 이미 실제 클래스다.
    if (actual != table && current != null) {
      actualCurrent = select(jdbc, actual, current.sysId(), false).orElseThrow();
    }
    audit.record(ctx, actual, op, previous, actualCurrent, secretFields);
    capture.capture(ctx, actual, op, previous, actualCurrent);
    businessRules.run(ctx, table, When.AFTER, op, previous, current);
    for (RecordWriteListener l : writeListeners) {
      l.afterWrite(ctx, actual, op, previous, actualCurrent);
    }
    for (String t : table.hierarchy()) {
      commitNotifier.changed(ctx.tenant(), t);
    }
  }

  /** 저장한 값 중 비밀 타입 필드 이름 (insert는 null 값 제외) */
  private static Set<String> secretFields(
      TableMeta table, Map<String, Object> changed, boolean skipNull) {
    Set<String> out = new LinkedHashSet<>();
    changed.forEach((element, value) -> {
      if ((value != null || !skipNull)
          && table.field(element).map(f -> f.type().isSecret()).orElse(false)) {
        out.add(element);
      }
    });
    return out;
  }

  /** 딕셔너리 테이블을 바꿨으면 이 트랜잭션의 이후 조회는 미커밋 상태를 읽고, 커밋 후 캐시를 비운다. */
  private void markDictionaryDirty(RecordContext ctx, TableMeta table) {
    if (DictionaryService.DICTIONARY_TABLES.contains(table.name())) {
      dictionary.evictAfterCommit(ctx.tenant());
    }
  }

  /** 입력으로 저장할 수 있는 필드: 표준 컬럼 제외. 단 Package Loader는 sys_policy를 쓴다 (P-01 baseline protected). */
  private static boolean storable(RecordContext ctx, FieldMeta f) {
    return !f.isSystem() || (ctx.packageApply() && "sys_policy".equals(f.element()));
  }

  private List<SchemaWriteHook> hooks(TableMeta table) {
    return schemaHooks.stream().filter(h -> h.supports(table.name())).toList();
  }

  private static SchemaWriteHook.Event event(
      RecordContext ctx,
      JdbcClient jdbc,
      TableMeta table,
      Operation op,
      RecordData previous,
      RecordData current) {
    return new SchemaWriteHook.Event(ctx, jdbc, table, op, previous, current);
  }

  /** 레코드의 sys_class_name이 요청 테이블의 하위 테이블이면 그 테이블 메타 */
  private TableMeta actualClass(RecordContext ctx, TableMeta requested, RecordData record) {
    if (!(record.get("sys_class_name") instanceof String cls) || cls.equals(requested.name())) {
      return requested;
    }
    return dictionary
        .table(ctx.tenant(), cls)
        .filter(t -> t.hierarchy().contains(requested.name()))
        .orElse(requested);
  }

  private TableMeta writableTable(RecordContext ctx, String tableName) {
    TableMeta table = table(ctx, tableName);
    // 감사 이력은 AuditWriter만 쓴다. system 컨텍스트도 엔진 경로로는 바꿀 수 없다 (P-11 §A.3)
    // 작업 큐도 JobStore만 쓴다. 실행 사용자를 바꿔 권한을 얻을 수 없게 한다 (P-12 §A.1)
    // 메일과 발송 로그도 EmailStore만 쓴다. 수신자를 바꾸거나 로그를 지울 수 없게 한다 (P-12 §B.7)
    if (STORE_ONLY_TABLES.contains(table.name())) {
      throw RecordErrors.forbidden();
    }
    if (!ctx.system() && SYSTEM_MANAGED_TABLES.contains(table.name())) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "SYSTEM_MANAGED", Msg.of("server.record.systemManaged"));
    }
    return table;
  }

  private void requireAccess(RecordContext ctx, TableMeta table, Operation op, RecordData record) {
    if (!access.checkRecord(ctx, table, op, record)) {
      throw RecordErrors.forbidden();
    }
  }

  /** 필드 하나라도 거부되면 403 + errors[].field (조용히 무시하지 않음, P-05 §3.4) */
  private void requireFields(
      RecordContext ctx,
      TableMeta table,
      Operation op,
      RecordData record,
      java.util.Collection<String> fields) {
    List<String> denied = access.checkFields(ctx, table, op, record, fields);
    if (!denied.isEmpty()) {
      throw RecordErrors.forbiddenFields(denied);
    }
  }

  /** 쓰기 응답도 읽기다: 읽을 수 없는 필드를 뺀 사본 */
  private RecordData readable(RecordContext ctx, TableMeta table, RecordData record) {
    if (ctx.system()) {
      return record;
    }
    RecordData copy = record.copy();
    access.removeUnreadableFields(ctx, table, List.of(copy));
    return copy;
  }

  private Function<String, TableMeta> tables(RecordContext ctx) {
    Map<String, TableMeta> all = dictionary.tables(ctx.tenant());
    return all::get;
  }

  /** insert 기본값: 딕셔너리 default_value, 메타데이터 테이블의 sys_scope=global */
  private Map<String, Object> defaults(JdbcClient jdbc, TableMeta table, RecordContext ctx) {
    Map<String, Object> values = new LinkedHashMap<>();
    for (FieldMeta f : table.allFields()) {
      if (!f.active() || !f.type().hasColumn() || f.isSystem() || f.defaultValue() == null) {
        continue;
      }
      try {
        Object v = ValueConverter.convert(f, f.defaultValue());
        if (v != null) {
          values.put(f.element(), v);
        }
      } catch (ValueConverter.ConversionException ignored) {
        // 잘못된 기본값은 DB 기본값에 맡긴다
      }
    }
    if (table.isMetadata()) {
      // 사용자의 현재 스코프 (P-07 §2). 패키지 적용처럼 사용자가 없으면 global
      UUID scope = capture.newRecordScope(jdbc, ctx);
      if (scope != null) {
        values.put("sys_scope", scope);
      }
    }
    return values;
  }

  private void assignNumber(JdbcClient jdbc, TableMeta table, RecordData record) {
    Optional<FieldMeta> number = table.activeField("number");
    Object current = record.get("number");
    if (number.isPresent() && (current == null || "".equals(current))) {
      numbering.next(jdbc, table).ifPresent(n -> record.put("number", n));
    }
  }

  /** 계층 테이블마다 행을 넣는다 (루트 먼저). 표준 컬럼·sys_class_name은 루트에만 있다 (ADR-006). */
  private void insertRow(JdbcClient jdbc, RecordContext ctx, TableMeta table, RecordData record) {
    for (String owner : table.hierarchy()) {
      List<String> columns = new ArrayList<>(List.of("sys_id"));
      List<String> marks = new ArrayList<>(List.of("?"));
      List<Object> params = new ArrayList<>(List.of(record.sysId()));
      if (owner.equals(table.root())) {
        columns.addAll(List.of("sys_created_by", "sys_updated_by"));
        marks.addAll(List.of("?", "?"));
        params.addAll(List.of(ctx.actor(), ctx.actor()));
        if (table.has("sys_class_name")) {
          columns.add("sys_class_name");
          marks.add("?");
          params.add(table.name());
        }
      }
      for (Map.Entry<String, Object> e : record.values().entrySet()) {
        FieldMeta f = table.field(e.getKey()).orElse(null);
        if (f == null || !storable(ctx, f) || e.getValue() == null || !f.table().equals(owner)) {
          continue;
        }
        columns.add(f.element());
        marks.add(f.type() == FieldType.JSON ? "CAST(? AS jsonb)" : "?");
        params.add(storedValue(ctx, f, record.sysId(), e.getValue()));
      }
      String sql =
          "INSERT INTO "
              + quote(owner)
              + " ("
              + String.join(", ", columns.stream().map(c -> quote(c)).toList())
              + ") VALUES ("
              + String.join(", ", marks)
              + ")";
      try {
        jdbc.sql(sql).params(params).update();
      } catch (DataAccessException e) {
        throw translate(e);
      }
    }
  }

  /** 루트에서 낙관적 락·표준 컬럼을 갱신하고, 바뀐 필드는 소유 테이블별로 UPDATE (ADR-006). */
  private void updateRow(
      JdbcClient jdbc,
      RecordContext ctx,
      TableMeta table,
      UUID sysId,
      int modCount,
      Map<String, Object> changed) {
    for (String owner : table.hierarchy()) {
      boolean root = owner.equals(table.root());
      List<String> sets = new ArrayList<>();
      List<Object> params = new ArrayList<>();
      for (Map.Entry<String, Object> e : changed.entrySet()) {
        FieldMeta f = table.field(e.getKey()).orElseThrow();
        if (!f.table().equals(owner)) {
          continue;
        }
        sets.add(
            quote(f.element()) + " = " + (f.type() == FieldType.JSON ? "CAST(? AS jsonb)" : "?"));
        params.add(e.getValue() == null ? null : storedValue(ctx, f, sysId, e.getValue()));
      }
      if (root) {
        sets.add("\"sys_updated_on\" = now()");
        sets.add("\"sys_updated_by\" = ?");
        params.add(ctx.actor());
        sets.add("\"sys_mod_count\" = \"sys_mod_count\" + 1");
      } else if (sets.isEmpty()) {
        continue;
      }
      params.add(sysId);
      String where = " WHERE \"sys_id\" = ?";
      if (root) {
        params.add(modCount);
        where += " AND \"sys_mod_count\" = ?";
      }
      int updated;
      try {
        updated =
            jdbc.sql("UPDATE " + quote(owner) + " SET " + String.join(", ", sets) + where)
                .params(params)
                .update();
      } catch (DataAccessException e) {
        throw translate(e);
      }
      if (root && updated == 0) {
        throw RecordErrors.modCountConflict();
      }
    }
  }

  /**
   * 비밀번호는 해시(security.md: Argon2id), {@code password2}는 AES-GCM 암호문으로 저장한다 (P-10 §6.1). AAD는 값이 실제로
   * 놓이는 물리 테이블·컬럼 — 값을 다른 레코드로 옮기면 복호화되지 않는다. 빈 문자열은 "값 없음"이라 NULL로 저장한다.
   */
  private Object storedValue(RecordContext ctx, FieldMeta f, UUID sysId, Object value) {
    if (f.type() == FieldType.PASSWORD && value instanceof String raw) {
      return passwordEncoder.encode(raw);
    }
    if (f.type() == FieldType.ENCRYPTED && value instanceof String raw) {
      return raw.isEmpty()
          ? null
          : fieldCipher.encrypt(
              new FieldCipher.Location(ctx.tenant(), f.table(), sysId, f.element()), raw);
    }
    return value;
  }

  private static Optional<RecordData> select(
      JdbcClient jdbc, TableMeta table, UUID sysId, boolean forUpdate) {
    return jdbc.sql(
            "SELECT "
                + selectList(table)
                + " FROM "
                + quote(table.name())
                + " "
                + ROOT_ALIAS
                + QuerySqlTranslator.hierarchyJoins(table, ROOT_ALIAS, false)
                + " WHERE "
                + ROOT_ALIAS
                + ".\"sys_id\" = ?"
                + (forUpdate ? " FOR UPDATE" : ""))
        .param(sysId)
        .query((rs, i) -> mapRow(rs, table))
        .optional();
  }

  /**
   * OpenAPI 스키마용 필드 (P-10 §4.2): 테이블 read 권한이 있으면 조건 없이 읽을 수 있는 필드만 돌려준다(스키마로 필드 존재를 알리지 않도록 조건부
   * read 필드도 뺀다). 테이블을 읽을 수 없으면 빈 값.
   */
  public Optional<List<FieldMeta>> describe(RecordContext ctx, TableMeta table) {
    if (!ctx.system() && access.readFilter(ctx, table).kind() == ReadFilter.Kind.NONE) {
      return Optional.empty();
    }
    return Optional.of(
        readableFields(table).stream()
            .filter(f -> ctx.system() || access.canQueryField(ctx, table, f.element()))
            .toList());
  }

  /** 읽기 대상 컬럼: 활성, 물리 컬럼 있음, 비밀 아님 */
  private static List<FieldMeta> readableFields(TableMeta table) {
    return table.allFields().stream()
        .filter(f -> f.active() && f.type().hasColumn() && !f.type().isSecret())
        .toList();
  }

  private static String selectList(TableMeta table) {
    return String.join(
        ", ",
        readableFields(table).stream()
            .map(f ->
                QuerySqlTranslator.column(table, ROOT_ALIAS, f)
                    + (f.type() == FieldType.JSON ? "::text" : "")
                    + " AS "
                    + quote(f.element()))
            .toList());
  }

  private static RecordData mapRow(java.sql.ResultSet rs, TableMeta table) throws SQLException {
    Map<String, Object> values = new LinkedHashMap<>();
    for (FieldMeta f : readableFields(table)) {
      values.put(f.element(), ValueConverter.read(rs, f.element(), f.type()));
    }
    return new RecordData(table.name(), values);
  }

  private static RuntimeException translate(DataAccessException e) {
    String state = sqlState(e);
    if (SQLSTATE_UNIQUE.equals(state)) {
      return RecordErrors.validation(
          List.of(new ApiException.FieldError("", Msg.of("server.field.duplicate"))));
    }
    if (SQLSTATE_PROTECTED.equals(state)) {
      return new ApiException(
          HttpStatus.FORBIDDEN, "PROTECTED_RECORD", Msg.of("server.record.protected"));
    }
    return e;
  }

  private static String sqlState(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof SQLException sql && sql.getSQLState() != null) {
        return sql.getSQLState();
      }
    }
    return null;
  }
}
