package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.security.acl.AclEngine;
import com.vulnops.platform.updateset.CurrentUpdateSetResolver.UpdateSetRef;
import com.vulnops.platform.updateset.pkg.PackageChecksum;
import com.vulnops.platform.updateset.pkg.PackageEntry;
import com.vulnops.platform.updateset.pkg.PackageManifest;
import com.vulnops.tenant.TenantJdbc;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Update Set 완료·Export, 앱 패키지 Export (P-07 §4·§5). 결과는 ADR-004 패키지 형식이고 {@link
 * com.vulnops.platform.updateset.pkg.PackageReader}로 다시 읽을 수 있다.
 *
 * <p>배치: 부모 세트를 내보내면 자식 세트(재귀)가 완료 순서대로 합쳐진다. 같은 레코드는 마지막 변경의 payload와 처음 변경의 base_mod_count를 쓴다.
 */
@Service
public class UpdateSetExportService {

  static final String COMPLETE = "complete";
  private static final Pattern SCOPE_NAME = Pattern.compile("^[a-z][a-z0-9_]{0,99}$");
  private static final DateTimeFormatter VERSION =
      DateTimeFormatter.ofPattern("yyyyMMdd.HHmmss").withZone(ZoneOffset.UTC);

  private final TenantJdbc tenantJdbc;
  private final CurrentUpdateSetResolver resolver;
  private final RecordService records;
  private final DictionaryService dictionary;
  private final String instanceName;

  public UpdateSetExportService(
      TenantJdbc tenantJdbc,
      CurrentUpdateSetResolver resolver,
      RecordService records,
      DictionaryService dictionary,
      @Value("${vulnops.instance.name:local}") String instanceName) {
    this.tenantJdbc = tenantJdbc;
    this.resolver = resolver;
    this.records = records;
    this.dictionary = dictionary;
    this.instanceName = instanceName;
  }

  // ---------------------------------------------------------------- 완료

  /** in_progress → complete. Default 세트는 완료할 수 없다. 이 세트를 현재 세트로 고른 사용자 기본설정은 지운다. */
  public UpdateSetRef complete(RecordContext ctx, UUID id) {
    UpdateSetPayloads.requireAdmin(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          UpdateSetRef set =
              resolver
                  .find(jdbc, id, true)
                  .orElseThrow(() -> UpdateSetPayloads.notFound("Update Set"));
          if (!set.inProgress()) {
            throw CurrentUpdateSetResolver.notInProgress(set);
          }
          if (CurrentUpdateSetResolver.DEFAULT_NAME.equals(set.name())) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "DEFAULT_SET_CANNOT_COMPLETE",
                Msg.of("server.updateset.defaultComplete"));
          }
          RecordContext system = ctx.elevated();
          records.update(
              system,
              "sys_update_set",
              id,
              UpdateSetPayloads.map(
                  "state", COMPLETE, "completed_on", OffsetDateTime.now(ZoneOffset.UTC)),
              null,
              false);
          EncodedQuery prefs =
              EncodedQuery.parse(
                  "nameSTARTSWITH" + CurrentUpdateSetResolver.PREFERENCE + "^value=" + id);
          for (RecordData pref :
              records
                  .query(system, "sys_user_preference", prefs, 1000, 0, DisplayMode.FALSE)
                  .rows()) {
            records.delete(system, "sys_user_preference", pref.sysId(), null);
          }
          return new UpdateSetRef(set.sysId(), set.name(), COMPLETE, set.application());
        });
  }

  // ---------------------------------------------------------------- Update Set Export

  private record SetRow(
      UUID sysId, String name, String state, UUID application, Instant completedOn, String desc) {}

  private record Merged(
      String table, UUID sysId, String action, Integer baseModCount, JsonNode payload) {}

  /** 완료된 세트(+자식 세트)를 패키지 JSON으로. 파일 이름에 쓸 세트 이름도 manifest.name에 있다. */
  public ObjectNode export(RecordContext ctx, UUID id) {
    UpdateSetPayloads.requireAdmin(ctx);
    return exportComplete(ctx, id);
  }

  /** 원격 가져오기 원본 (P-10 §6.7): admin 또는 {@code update_set_source} */
  public ObjectNode exportForSource(RecordContext ctx, UUID id) {
    requireSource(ctx);
    return exportComplete(ctx, id);
  }

  /** 원격 가져오기 원본 목록: 완료된 최상위 세트(배치 자식은 부모 Export에 포함) */
  public List<Map<String, Object>> completeSets(RecordContext ctx) {
    requireSource(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc ->
            jdbc.sql(
                    "SELECT s.sys_id, s.name, s.description, s.completed_on, sc.scope,"
                        + " (SELECT count(*) FROM sys_update_entry x WHERE x.update_set = s.sys_id)"
                        + " AS entries"
                        + " FROM sys_update_set s LEFT JOIN sys_scope sc ON sc.sys_id = s.application"
                        + " WHERE s.state = ? AND s.parent IS NULL"
                        + " ORDER BY s.completed_on DESC NULLS LAST, s.sys_id LIMIT 500")
                .param(COMPLETE)
                .query((rs, n) -> {
                  Map<String, Object> m = new LinkedHashMap<>();
                  m.put("sys_id", rs.getObject("sys_id", UUID.class).toString());
                  m.put("name", rs.getString("name"));
                  m.put("scope", rs.getString("scope"));
                  m.put("description", rs.getString("description"));
                  var completed = rs.getObject("completed_on", OffsetDateTime.class);
                  m.put("completed_on", completed == null ? null : completed.toString());
                  m.put("entries", rs.getLong("entries"));
                  return m;
                })
                .list());
  }

  public static final String UPDATE_SET_SOURCE = "update_set_source";

  private static void requireSource(RecordContext ctx) {
    if (!ctx.hasRole(AclEngine.ADMIN) && !ctx.hasRole(UPDATE_SET_SOURCE)) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "ACCESS_DENIED", Msg.of("server.updateset.sourceRole"));
    }
  }

  private ObjectNode exportComplete(RecordContext ctx, UUID id) {
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          SetRow root = set(jdbc, id);
          List<SetRow> sets = new ArrayList<>();
          collect(jdbc, root, sets);
          for (SetRow s : sets) {
            if (!COMPLETE.equals(s.state())) {
              throw new ApiException(
                  HttpStatus.CONFLICT,
                  "UPDATE_SET_NOT_COMPLETE",
                  Msg.of("server.updateset.notComplete", s.name()));
            }
            if (!s.application().equals(root.application())) {
              throw new ApiException(
                  HttpStatus.BAD_REQUEST,
                  "BATCH_SCOPE_MISMATCH",
                  Msg.of("server.updateset.batchScope", s.name()));
            }
          }
          Map<String, Merged> merged = new LinkedHashMap<>();
          for (SetRow s : sets) {
            jdbc.sql(
                    "SELECT name, table_name, target_sys_id, action, payload::text AS payload,"
                        + " base_mod_count FROM sys_update_entry WHERE update_set = ?"
                        + " ORDER BY sequence")
                .param(s.sysId())
                .query((rs, n) -> {
                  String name = rs.getString("name");
                  Merged prev = merged.get(name);
                  Integer base = (Integer) rs.getObject("base_mod_count");
                  String payload = rs.getString("payload");
                  merged.put(
                      name,
                      new Merged(
                          rs.getString("table_name"),
                          rs.getObject("target_sys_id", UUID.class),
                          rs.getString("action"),
                          prev != null ? prev.baseModCount() : base,
                          payload == null
                              ? UpdateSetPayloads.JSON.createObjectNode()
                              : UpdateSetPayloads.JSON.readTree(payload)));
                  return name;
                })
                .list();
          }
          List<PackageEntry> entries = new ArrayList<>();
          for (Merged m : merged.values()) {
            entries.add(
                new PackageEntry(
                    m.table(),
                    m.sysId(),
                    m.action(),
                    m.baseModCount(),
                    UpdateSetPayloads.exportable(m.payload())));
          }
          String version = root.completedOn() == null ? "0" : VERSION.format(root.completedOn());
          return document(
              root.name(),
              scopeName(jdbc, root.application()),
              version,
              PackageManifest.TYPE_UPDATE_SET,
              root.desc(),
              entries);
        });
  }

  private SetRow set(JdbcClient jdbc, UUID id) {
    UUID global = resolver.globalScope(jdbc);
    return jdbc.sql(
            "SELECT sys_id, name, state, application, completed_on, description"
                + " FROM sys_update_set WHERE sys_id = ?")
        .param(id)
        .query((rs, n) -> row(rs, global))
        .optional()
        .orElseThrow(() -> UpdateSetPayloads.notFound("Update Set"));
  }

  /** 부모 → 자식(완료 순, 재귀) 순서. 순환 참조는 한 번만 방문한다. */
  private void collect(JdbcClient jdbc, SetRow set, List<SetRow> out) {
    if (out.stream().anyMatch(s -> s.sysId().equals(set.sysId()))) {
      return;
    }
    out.add(set);
    UUID global = resolver.globalScope(jdbc);
    List<SetRow> children =
        jdbc.sql(
                "SELECT sys_id, name, state, application, completed_on, description"
                    + " FROM sys_update_set WHERE parent = ?"
                    + " ORDER BY completed_on NULLS LAST, sys_created_on, sys_id")
            .param(set.sysId())
            .query((rs, n) -> row(rs, global))
            .list();
    for (SetRow child : children) {
      collect(jdbc, child, out);
    }
  }

  private static SetRow row(java.sql.ResultSet rs, UUID global) throws java.sql.SQLException {
    UUID app = rs.getObject("application", UUID.class);
    OffsetDateTime completed = rs.getObject("completed_on", OffsetDateTime.class);
    return new SetRow(
        rs.getObject("sys_id", UUID.class),
        rs.getString("name"),
        rs.getString("state"),
        app == null ? global : app,
        completed == null ? null : completed.toInstant(),
        rs.getString("description"));
  }

  private static String scopeName(JdbcClient jdbc, UUID scope) {
    return jdbc.sql("SELECT scope FROM sys_scope WHERE sys_id = ?")
        .param(scope)
        .query(String.class)
        .single();
  }

  // ---------------------------------------------------------------- 앱 패키지 Export

  /**
   * 스코프의 현재 메타데이터 전체 → 앱 패키지 (P-07 §5). 대상: 스코프 컬럼이 있는 {@code update_synch} 테이블의 그 스코프 레코드 + 스코프
   * 레코드 자신. Package Loader로 설치한다.
   */
  public ObjectNode exportApplication(RecordContext ctx, String scope, String version) {
    UpdateSetPayloads.requireAdmin(ctx);
    if (scope == null || !SCOPE_NAME.matcher(scope).matches() || "global".equals(scope)) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "INVALID_SCOPE", Msg.of("server.updateset.appScope"));
    }
    if (version == null || !version.matches("^\\d+\\.\\d+\\.\\d+$")) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "INVALID_VERSION", Msg.of("server.updateset.version"));
    }
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          List<RecordData> scopes =
              records
                  .query(
                      ctx,
                      "sys_scope",
                      EncodedQuery.parse("scope=" + scope),
                      1,
                      0,
                      DisplayMode.FALSE)
                  .rows();
          if (scopes.isEmpty()) {
            throw UpdateSetPayloads.notFound(Msg.of("server.updateset.scopeNamed", scope));
          }
          RecordData scopeRecord = scopes.getFirst();
          UUID scopeId = scopeRecord.sysId();
          TableMeta scopeTable = records.table(ctx, "sys_scope");
          Map<UUID, PackageEntry> entries = new LinkedHashMap<>();
          entries.put(scopeId, entry(scopeTable, scopeRecord));
          List<TableMeta> tables =
              dictionary.tables(ctx.tenant()).values().stream()
                  .filter(t -> t.updateSynch() && t.has(UpdateSetPayloads.SCOPE))
                  .sorted(Comparator.comparing(TableMeta::name))
                  .toList();
          for (TableMeta table : tables) {
            int offset = 0;
            while (true) {
              List<RecordData> rows =
                  records
                      .query(
                          ctx,
                          table.name(),
                          EncodedQuery.parse("sys_scope=" + scopeId + "^ORDERBYsys_id"),
                          RecordService.MAX_LIMIT,
                          offset,
                          DisplayMode.FALSE)
                      .rows();
              for (RecordData r : rows) {
                // 상속: 실제 클래스 테이블에서 한 번만 (자식 필드 포함)
                boolean actual =
                    !table.has("sys_class_name") || table.name().equals(r.get("sys_class_name"));
                if (actual) {
                  entries.putIfAbsent(r.sysId(), entry(table, r));
                }
              }
              if (rows.size() < RecordService.MAX_LIMIT) {
                break;
              }
              offset += rows.size();
            }
          }
          String description = scopeRecord.get("name") instanceof String n ? n : scope;
          return document(
              scope,
              scope,
              version,
              PackageManifest.TYPE_APPLICATION,
              description,
              new ArrayList<>(entries.values()));
        });
  }

  private static PackageEntry entry(TableMeta table, RecordData record) {
    return new PackageEntry(
        table.name(),
        record.sysId(),
        PackageEntry.INSERT_OR_UPDATE,
        null,
        UpdateSetPayloads.exportable(table, record));
  }

  // ---------------------------------------------------------------- 문서

  private ObjectNode document(
      String name,
      String scope,
      String version,
      String type,
      String description,
      List<PackageEntry> entries) {
    ObjectNode doc = UpdateSetPayloads.JSON.createObjectNode();
    ObjectNode m = doc.putObject("manifest");
    m.put("name", name);
    m.put("scope", scope);
    m.put("version", version);
    m.put("type", type);
    m.putArray("dependsOn");
    m.put("createdOn", DateTimeFormatter.ISO_INSTANT.format(Instant.now()));
    m.put("originEnv", instanceName);
    m.put("description", description);
    ArrayNode array = doc.putArray("entries");
    entries.stream()
        .sorted(Comparator.comparing(PackageEntry::table).thenComparing(PackageEntry::sysId))
        .forEach(e -> {
          ObjectNode n = array.addObject();
          n.put("table", e.table());
          n.put("sysId", e.sysId().toString());
          n.put("action", e.action());
          if (e.baseModCount() == null) {
            n.putNull("baseModCount");
          } else {
            n.put("baseModCount", e.baseModCount());
          }
          n.set("payload", e.payload());
        });
    m.put("checksum", PackageChecksum.compute(doc));
    return doc;
  }
}
