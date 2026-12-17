package com.vulnops.platform.updateset.pkg;

import com.vulnops.common.SysIds;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.updateset.pkg.PackageApplyResult.Skipped;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Package Loader (P-01 §2.4, ADR-004). 패키지를 테넌트에 적용하고 {@code sys_package_history}에 기록한다.
 *
 * <ul>
 *   <li>패키지 하나 = 트랜잭션 하나. 실패하면 그 패키지의 변경은 모두 롤백된다.
 *   <li>같은 checksum이 이미 적용됐으면 건너뛴다(UNCHANGED). 다른 checksum이어도 값이 같은 레코드는 갱신하지 않는다.
 *   <li>엔트리 적용 순서는 엔진이 정한다(파일 순서 무관): sys_scope → sys_glide_object → sys_db_object → sys_dictionary
 *       → sys_choice → 그 외(테이블 이름순), 같은 테이블은 sys_id 순. 레코드 엔진 경로는 여기에 참조 순서를 더한다(참조 대상 테이블 먼저).
 *   <li>쓰기 경로: {@value #BOOTSTRAP_PACKAGE}는 부트스트랩({@link BootstrapRecordWriter}), 나머지는 레코드
 *       엔진({@link RecordPackageWriter}, Update Set 캡처 없음) (P-03 §9).
 *   <li>테넌트가 수정한 baseline(protected) 레코드는 덮어쓰지 않고 skipped로 기록한다.
 *   <li>언어팩보다 먼저 테넌트가 직접 만든 번역(같은 언어·키)도 유지하고 skipped로 기록한다. 그대로 쓰면 UNIQUE 위반으로 업그레이드 전체가 실패한다.
 * </ul>
 */
@Service
public class PackageLoader {

  /** 다른 레코드가 이름으로 쓰는 테이블을 먼저 (알림·워크플로우가 이름으로 쓰는 이벤트 등록) */
  private static final List<String> TABLE_ORDER =
      List.of(
          "sys_scope",
          "sys_glide_object",
          "sys_db_object",
          "sys_dictionary",
          "sys_choice",
          "sysevent_register");

  public static final Comparator<PackageEntry> APPLY_ORDER =
      Comparator.<PackageEntry>comparingInt(
              e -> {
                int i = TABLE_ORDER.indexOf(e.table());
                return i < 0 ? TABLE_ORDER.size() : i;
              })
          .thenComparing(PackageEntry::table)
          .thenComparing(PackageEntry::sysId);

  /** 딕셔너리 자신을 정의하는 패키지. 레코드 엔진이 딕셔너리 없이는 동작하지 않으므로 부트스트랩 경로로 쓴다. */
  public static final String BOOTSTRAP_PACKAGE = "baseline-core";

  /** 번역 테이블의 자연 키 (UNIQUE 제약과 같음). 관리자가 직접 만든 레코드와 언어팩이 겹칠 수 있다 (P-19 §5) */
  private static final Map<String, List<String>> TRANSLATION_KEYS =
      Map.of(
          "sys_language", List.of("id"),
          "sys_choice", List.of("name", "element", "value", "language"),
          "sys_ui_message", List.of("key", "language"),
          "sys_documentation", List.of("name", "element", "language"),
          "sys_translated", List.of("name", "element", "value", "language"));

  private final TenantJdbc tenantJdbc;
  private final PackageCatalog catalog;
  private final JsonMapper mapper;
  private final RecordService records;
  private final DictionaryService dictionary;

  public PackageLoader(
      TenantJdbc tenantJdbc,
      PackageCatalog catalog,
      JsonMapper mapper,
      RecordService records,
      DictionaryService dictionary) {
    this.tenantJdbc = tenantJdbc;
    this.catalog = catalog;
    this.mapper = mapper;
    this.records = records;
    this.dictionary = dictionary;
  }

  /** classpath의 패키지 전부를 의존 순서로 적용한다. */
  public List<PackageApplyResult> applyAll(TenantKey key) {
    return catalog.ordered().stream().map(doc -> apply(key, doc)).toList();
  }

  public PackageApplyResult apply(TenantKey key, PackageDocument doc) {
    return tenantJdbc.inTenant(key, jdbc -> applyInTenant(jdbc, key, doc));
  }

  private PackageApplyResult applyInTenant(JdbcClient jdbc, TenantKey key, PackageDocument doc) {
    PackageManifest m = doc.manifest();
    // 같은 테넌트에 대한 동시 적용(서버 여러 대 기동 등) 직렬화
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtext(?))")
        .param("vulnops.package:" + key.value())
        .query()
        .listOfRows();

    Optional<String> lastChecksum =
        jdbc.sql(
                "SELECT checksum FROM sys_package_history WHERE package = ?"
                    + " ORDER BY sequence DESC LIMIT 1")
            .param(m.name())
            .query(String.class)
            .optional();
    if (lastChecksum.filter(m.checksum()::equals).isPresent()) {
      return new PackageApplyResult(
          m.name(), m.version(), PackageApplyResult.Status.UNCHANGED, 0, 0, 0, List.of());
    }

    boolean bootstrap = BOOTSTRAP_PACKAGE.equals(m.name());
    TenantSchemaCatalog schema = bootstrap ? TenantSchemaCatalog.load(jdbc) : null;
    Map<String, TableMeta> tables = bootstrap ? Map.of() : dictionary.tables(key);
    RecordContext ctx = RecordContext.packageLoader(key);
    UUID scopeId = resolveScope(jdbc, doc);
    List<PackageEntry> entries =
        bootstrap
            ? doc.entries().stream().sorted(APPLY_ORDER).toList()
            : referenceOrder(doc.entries(), tables);

    int inserted = 0;
    int updated = 0;
    int unchanged = 0;
    List<Skipped> skipped = new ArrayList<>();
    for (PackageEntry entry : entries) {
      if (!PackageEntry.INSERT_OR_UPDATE.equals(entry.action())) {
        // 패키지(baseline·앱)는 현재 상태 스냅샷이라 삭제가 없다. 삭제 이관은 Update Set Commit(P-07)으로 한다.
        throw new PackageIntegrityException(
            "DELETE entries are only supported by Update Set commit: " + m.name());
      }
      BootstrapRecordWriter.Outcome outcome;
      if (bootstrap) {
        TenantSchemaCatalog.Table table =
            schema.table(entry.table()).orElseThrow(() -> unknownTable(m, entry));
        checkPhysicalSchema(schema, entry, m);
        outcome = BootstrapRecordWriter.write(jdbc, table, entry, scopeId, m.isBaseline());
      } else {
        // 앞선 엔트리가 딕셔너리를 바꿨을 수 있으므로 매번 조회한다 (이 트랜잭션의 미커밋 상태)
        TableMeta table =
            dictionary.table(key, entry.table()).orElseThrow(() -> unknownTable(m, entry));
        if (definedByTenant(jdbc, entry, scopeId)) {
          skipped.add(new Skipped(entry.table(), entry.sysId(), "already defined by tenant"));
          continue;
        }
        outcome = RecordPackageWriter.write(records, ctx, table, entry, scopeId, m.isBaseline());
      }
      switch (outcome) {
        case INSERTED -> inserted++;
        case UPDATED -> updated++;
        case UNCHANGED -> unchanged++;
        case SKIPPED_TENANT_MODIFIED ->
            skipped.add(new Skipped(entry.table(), entry.sysId(), "modified by tenant"));
      }
    }

    jdbc.sql(
            """
            INSERT INTO sys_package_history
              (sys_id, sys_created_by, sys_updated_by, package, version, checksum, applied_on,
               entries_applied, entries_skipped)
            VALUES (?, ?, ?, ?, ?, ?, now(), ?, CAST(? AS jsonb))
            """)
        .param(SysIds.newId())
        .param(BootstrapRecordWriter.SYSTEM_USER)
        .param(BootstrapRecordWriter.SYSTEM_USER)
        .param(m.name())
        .param(m.version())
        .param(m.checksum())
        .param(inserted + updated)
        .param(mapper.writeValueAsString(skipped))
        .update();

    if (bootstrap) {
      // 직접 쓴 딕셔너리 변경을 커밋 후 레코드 엔진이 보도록 캐시를 비운다
      dictionary.evictAfterCommit(key);
    }

    return new PackageApplyResult(
        m.name(),
        m.version(),
        PackageApplyResult.Status.APPLIED,
        inserted,
        updated,
        unchanged,
        skipped);
  }

  /** 같은 자연 키를 가진 다른 레코드가 이미 있는지. 식별자는 {@link #TRANSLATION_KEYS} 상수만 쓴다 */
  private static boolean definedByTenant(JdbcClient jdbc, PackageEntry entry, UUID scopeId) {
    List<String> keys = TRANSLATION_KEYS.get(entry.table());
    if (keys == null) {
      return false;
    }
    boolean scoped = "sys_ui_message".equals(entry.table());
    StringBuilder sql =
        new StringBuilder("SELECT count(*) FROM \"" + entry.table() + "\" WHERE sys_id <> ?");
    keys.forEach(k -> sql.append(" AND \"").append(k).append("\" = ?"));
    if (scoped) {
      sql.append(" AND sys_scope = ?");
    }
    JdbcClient.StatementSpec query = jdbc.sql(sql.toString()).param(entry.sysId());
    for (String k : keys) {
      query = query.param(entry.payload().path(k).asString(""));
    }
    if (scoped) {
      query = query.param(scopeId);
    }
    return query.query(Long.class).single() > 0;
  }

  private static PackageIntegrityException unknownTable(PackageManifest m, PackageEntry entry) {
    return new PackageIntegrityException(
        "unknown table in package " + m.name() + ": " + entry.table());
  }

  /** 참조 필드가 아니라 이름으로 가리키고 저장할 때 검사하는 테이블 (결재선의 Role·그룹) */
  private static final Map<String, Set<String>> NAMED_REFERENCES =
      Map.of("sys_approval_template_line", Set.of("sys_user_role", "sys_user_group"));

  /**
   * 레코드 엔진 경로의 적용 순서: 패키지 안에서 참조되는 테이블을 먼저 쓴다 (참조 검증, P-03 §5). 같은 단계에서는 {@link #APPLY_ORDER}. 순환
   * 참조가 있으면 남은 테이블은 {@link #APPLY_ORDER}대로 둔다.
   */
  public static List<PackageEntry> referenceOrder(
      List<PackageEntry> entries, Map<String, TableMeta> tables) {
    List<PackageEntry> sorted = entries.stream().sorted(APPLY_ORDER).toList();
    Map<String, List<PackageEntry>> byTable = new LinkedHashMap<>();
    sorted.forEach(e -> byTable.computeIfAbsent(e.table(), t -> new ArrayList<>()).add(e));

    Map<String, Set<String>> deps = new LinkedHashMap<>();
    for (String t : byTable.keySet()) {
      Set<String> d = new LinkedHashSet<>();
      TableMeta meta = tables.get(t);
      if (meta != null) {
        for (FieldMeta f : meta.allFields()) {
          if (f.isReference()
              && f.reference() != null
              && !f.reference().equals(t)
              && byTable.containsKey(f.reference())) {
            d.add(f.reference());
          }
        }
      }
      NAMED_REFERENCES.getOrDefault(t, Set.of()).stream()
          .filter(byTable::containsKey)
          .forEach(d::add);
      deps.put(t, d);
    }

    List<PackageEntry> out = new ArrayList<>();
    Set<String> done = new LinkedHashSet<>();
    while (done.size() < byTable.size()) {
      String next =
          byTable.keySet().stream()
              .filter(t -> !done.contains(t) && done.containsAll(deps.get(t)))
              .findFirst()
              // 순환: 남은 것 중 첫 테이블
              .orElseGet(() ->
                  byTable.keySet().stream()
                      .filter(t -> !done.contains(t))
                      .findFirst()
                      .orElseThrow());
      done.add(next);
      out.addAll(byTable.get(next));
    }
    return out;
  }

  /** M1에는 DDL 엔진(P-02)이 없다. 테이블·필드 정의 레코드는 이미 존재하는 물리 테이블·컬럼(코어 Flyway)을 설명하는 경우에만 허용한다. */
  private static void checkPhysicalSchema(
      TenantSchemaCatalog schema, PackageEntry entry, PackageManifest m) {
    String table =
        switch (entry.table()) {
          case "sys_db_object", "sys_dictionary" -> entry.payload().path("name").asString(null);
          default -> null;
        };
    if (table == null) {
      return;
    }
    String element =
        "sys_dictionary".equals(entry.table()) ? entry.payload().path("element").asString("") : "";
    boolean exists =
        schema.table(table).map(t -> element.isEmpty() || t.has(element)).orElse(false);
    if (!exists) {
      throw new PackageIntegrityException(
          "package "
              + m.name()
              + " defines "
              + table
              + (element.isEmpty() ? "" : "." + element)
              + " which has no physical schema (runtime DDL arrives with P-02)");
    }
  }

  private static UUID resolveScope(JdbcClient jdbc, PackageDocument doc) {
    String scope = doc.manifest().scope();
    for (PackageEntry e : doc.entries()) {
      if ("sys_scope".equals(e.table()) && scope.equals(e.payload().path("scope").asString(null))) {
        return e.sysId();
      }
    }
    return jdbc.sql("SELECT sys_id FROM sys_scope WHERE scope = ?")
        .param(scope)
        .query(UUID.class)
        .optional()
        .orElseThrow(() ->
            new PackageIntegrityException(
                "scope " + scope + " is not installed: " + doc.manifest().name()));
  }
}
