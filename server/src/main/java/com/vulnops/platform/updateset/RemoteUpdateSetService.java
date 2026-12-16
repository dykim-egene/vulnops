package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.common.MessageResolver;
import com.vulnops.common.Msg;
import com.vulnops.common.SysIds;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.updateset.PreviewChecker.Problem;
import com.vulnops.platform.updateset.pkg.PackageDocument;
import com.vulnops.platform.updateset.pkg.PackageEntry;
import com.vulnops.platform.updateset.pkg.PackageIntegrityException;
import com.vulnops.platform.updateset.pkg.PackageLoader;
import com.vulnops.platform.updateset.pkg.PackageManifest;
import com.vulnops.platform.updateset.pkg.RecordPackageWriter;
import com.vulnops.tenant.TenantJdbc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Remote Update Set (P-07 §4): Import → Preview → (문제 해결) → Commit → Back out.
 *
 * <p>상태: loaded → previewed → committed → backed_out. 이관 상태 테이블은 Update Set 엔진 내부 쓰기로 기록하고(캡처와 같은
 * 취급), 대상 레코드는 레코드 엔진으로만 쓴다 (system 권한, 현재 Update Set에 캡처하지 않음).
 *
 * <p>Commit·Back out은 테넌트 트랜잭션 하나에서 실행한다 (PostgreSQL DDL 포함). 중간에 실패하면 전체 롤백.
 */
@Service
public class RemoteUpdateSetService {

  static final String LOADED = "loaded";
  static final String PREVIEWED = "previewed";
  static final String COMMITTED = "committed";
  static final String BACKED_OUT = "backed_out";

  private static final Pattern TABLE_NAME = Pattern.compile("^[a-z][a-z0-9_]{0,79}$");
  private static final Set<String> RESOLUTIONS = Set.of("accept", "skip");

  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final DictionaryService dictionary;
  private final PreviewChecker checker;
  private final UpdateSetCaptureService capture;
  private final MessageResolver messages;

  public RemoteUpdateSetService(
      TenantJdbc tenantJdbc,
      RecordService records,
      DictionaryService dictionary,
      PreviewChecker checker,
      UpdateSetCaptureService capture,
      MessageResolver messages) {
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.dictionary = dictionary;
    this.checker = checker;
    this.capture = capture;
    this.messages = messages;
  }

  private record RemoteSet(
      UUID sysId, String name, String scope, String state, JsonNode document) {}

  // ---------------------------------------------------------------- Import

  /**
   * 패키지 JSON → Loaded. 형식이 깨졌으면 400. checksum은 여기서 막지 않고 Preview의 해결 불가 error로 보고한다 (변조된 파일도 무엇이
   * 들었는지 확인할 수 있게, Commit은 불가).
   */
  public Map<String, Object> importPackage(RecordContext ctx, byte[] body) {
    return importPackage(ctx, body, null);
  }

  /**
   * @param origin 원격 가져오기의 출처 표시 (원격 인스턴스 이름, P-10 §6.7). null이면 manifest.originEnv
   */
  public Map<String, Object> importPackage(RecordContext ctx, byte[] body, String origin) {
    UpdateSetPayloads.requireAdmin(ctx);
    JsonNode tree;
    PackageDocument doc;
    try {
      tree = UpdateSetPayloads.JSON.readTree(body);
      doc = UpdateSetPayloads.JSON.treeToValue(tree, PackageDocument.class);
    } catch (JacksonException | IllegalArgumentException e) {
      throw invalid(Msg.of("server.package.json"));
    }
    PackageManifest m = doc.manifest();
    if (m == null || blank(m.name()) || blank(m.scope()) || blank(m.version())) {
      throw invalid(Msg.of("server.package.manifest"));
    }
    if (!PackageManifest.TYPE_UPDATE_SET.equals(m.type())) {
      throw invalid(Msg.of("server.package.type"));
    }
    Set<String> names = new HashSet<>();
    for (PackageEntry e : doc.entries()) {
      if (e == null
          || e.table() == null
          || !TABLE_NAME.matcher(e.table()).matches()
          || e.sysId() == null
          || e.payload() == null
          || !(PackageEntry.INSERT_OR_UPDATE.equals(e.action())
              || PackageEntry.DELETE.equals(e.action()))) {
        throw invalid(Msg.of("server.package.entry"));
      }
      if (!names.add(e.table() + "_" + e.sysId())) {
        throw invalid(Msg.of("server.package.duplicate", e.table(), e.sysId()));
      }
    }
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          UUID id = SysIds.newId();
          jdbc.sql(
                  "INSERT INTO sys_remote_update_set (sys_id, sys_created_by, sys_updated_by, name,"
                      + " origin_env, scope, state, description, manifest, document, checksum)"
                      + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS jsonb), ?)")
              .param(id)
              .param(ctx.actor())
              .param(ctx.actor())
              .param(truncate(m.name(), 100))
              .param(truncate(origin != null ? origin : m.originEnv(), 100))
              .param(truncate(m.scope(), 100))
              .param(LOADED)
              .param(truncate(m.description(), 4000))
              .param(tree.get("manifest").toString())
              .param(tree.toString())
              .param(truncate(m.checksum(), 80))
              .update();
          int seq = 0;
          for (PackageEntry e : doc.entries()) {
            jdbc.sql(
                    "INSERT INTO sys_remote_update_entry (sys_id, sys_created_by, sys_updated_by,"
                        + " remote_update_set, name, table_name, target_sys_id, action, payload,"
                        + " base_mod_count, sequence)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?)")
                .param(SysIds.newId())
                .param(ctx.actor())
                .param(ctx.actor())
                .param(id)
                .param(e.table() + "_" + e.sysId())
                .param(e.table())
                .param(e.sysId())
                .param(e.action())
                .param(e.payload().toString())
                .param(e.baseModCount())
                .param(seq++)
                .update();
          }
          return summary(jdbc, id);
        });
  }

  // ---------------------------------------------------------------- Preview

  /** 문제 목록을 새로 만든다 (이전 해결 선택은 지워진다 — 선행 세트 적용 후 재검사). */
  public Map<String, Object> preview(RecordContext ctx, UUID id) {
    UpdateSetPayloads.requireAdmin(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RemoteSet set = lock(jdbc, id);
          requireState(set, LOADED, PREVIEWED);
          RecordContext system = systemContext(ctx);
          boolean scopeInstalled = scopeId(jdbc, set.scope()).isPresent();
          // 설명은 Preview를 실행한 사용자의 언어로 저장한다
          List<Problem> problems =
              checker.check(system, set.document(), set.scope(), scopeInstalled, entries(jdbc, id));
          jdbc.sql("DELETE FROM sys_update_preview_problem WHERE remote_update_set = ?")
              .param(id)
              .update();
          for (Problem p : problems) {
            jdbc.sql(
                    "INSERT INTO sys_update_preview_problem (sys_id, sys_created_by, sys_updated_by,"
                        + " remote_update_set, entry, type, code, description, allowed_resolutions)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .param(SysIds.newId())
                .param(ctx.actor())
                .param(ctx.actor())
                .param(id)
                .param(p.entry())
                .param(p.type())
                .param(p.code())
                .param(truncate(messages.resolve(p.description()), 4000))
                .param(p.allowed())
                .update();
          }
          setState(jdbc, ctx, id, PREVIEWED, null);
          return summary(jdbc, id);
        });
  }

  /** 문제 해결 선택: accept(원격 적용) / skip(건너뛰기). 허용되지 않은 선택은 400. */
  public Map<String, Object> resolve(
      RecordContext ctx, UUID id, UUID problemId, String resolution) {
    UpdateSetPayloads.requireAdmin(ctx);
    if (resolution == null || !RESOLUTIONS.contains(resolution)) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", Msg.of("server.preview.resolution"));
    }
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RemoteSet set = lock(jdbc, id);
          requireState(set, PREVIEWED);
          String allowed =
              jdbc.sql(
                      "SELECT allowed_resolutions FROM sys_update_preview_problem"
                          + " WHERE sys_id = ? AND remote_update_set = ?")
                  .param(problemId)
                  .param(id)
                  .query(String.class)
                  .optional()
                  .orElseThrow(() -> UpdateSetPayloads.notFound(Msg.of("server.preview.problem")));
          if (!List.of(allowed.split(",")).contains(resolution)) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "RESOLUTION_NOT_ALLOWED",
                allowed.isEmpty()
                    ? Msg.of("server.preview.notResolvable")
                    : Msg.of("server.preview.allowed", allowed));
          }
          jdbc.sql(
                  "UPDATE sys_update_preview_problem SET resolution = ?, sys_updated_by = ?,"
                      + " sys_updated_on = now(), sys_mod_count = sys_mod_count + 1"
                      + " WHERE sys_id = ?")
              .param(resolution)
              .param(ctx.actor())
              .param(problemId)
              .update();
          return summary(jdbc, id);
        });
  }

  // ---------------------------------------------------------------- Commit

  private record Snapshot(RemoteEntry entry, boolean existed, ObjectNode payload) {}

  public Map<String, Object> commit(RecordContext ctx, UUID id) {
    UpdateSetPayloads.requireAdmin(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RemoteSet set = lock(jdbc, id);
          requireState(set, PREVIEWED);
          Set<UUID> skipped = checkProblems(jdbc, id);
          RecordContext system = systemContext(ctx);

          Map<PackageEntry, RemoteEntry> byEntry = new LinkedHashMap<>();
          for (RemoteEntry re : entries(jdbc, id)) {
            if (!skipped.contains(re.id())) {
              byEntry.put(re.entry(), re);
            }
          }
          List<PackageEntry> ordered =
              PackageLoader.referenceOrder(
                  new ArrayList<>(byEntry.keySet()), dictionary.tables(ctx.tenant()));

          // 적용 직전 상태 (Back out 복원용). 엔트리끼리 영향을 주므로 적용 전에 모두 읽는다
          List<Snapshot> snapshots = new ArrayList<>();
          for (PackageEntry e : ordered) {
            Optional<RecordData> before = read(system, e.table(), e.sysId());
            snapshots.add(
                new Snapshot(
                    byEntry.get(e),
                    before.isPresent(),
                    before
                        .map(r -> UpdateSetPayloads.snapshot(table(system, e.table()), r))
                        .orElse(null)));
          }

          int applied = 0;
          int unchanged = 0;
          int deleted = 0;
          UUID scope = null;
          // 서로 가리키는 레코드(워크플로우 ↔ 게시 버전)는 순서로 풀 수 없다: 아직 없는 쪽을 비워 넣고 모두 적용한 뒤 채운다
          Set<UUID> pending = new HashSet<>();
          ordered.stream()
              .filter(e -> !PackageEntry.DELETE.equals(e.action()))
              .forEach(e -> pending.add(e.sysId()));
          List<PackageEntry> incomplete = new ArrayList<>();
          for (PackageEntry e : ordered) {
            try {
              if (scope == null) {
                scope = scopeId(jdbc, set.scope()).orElse(null);
              }
              PackageEntry first = withoutPendingReferences(system, e, pending);
              if (first != e) {
                incomplete.add(e);
              }
              switch (apply(jdbc, system, first, scope, id, first == e)) {
                case APPLIED -> applied++;
                case UNCHANGED -> unchanged++;
                case DELETED -> deleted++;
              }
              pending.remove(e.sysId());
            } catch (ApiException | PackageIntegrityException | DataAccessException ex) {
              throw commitFailed(e, ex);
            }
          }
          for (PackageEntry e : incomplete) {
            try {
              apply(jdbc, system, e, scope, id, true);
            } catch (ApiException | PackageIntegrityException | DataAccessException ex) {
              throw commitFailed(e, ex);
            }
          }

          // Commit 이후 상태 (Back out 시 이후 변경 감지). 엔트리끼리의 부수 효과까지 반영된 최종 값
          int seq = 0;
          for (Snapshot s : snapshots) {
            PackageEntry e = s.entry().entry();
            Integer modAfter =
                read(system, e.table(), e.sysId()).map(RecordData::modCount).orElse(null);
            jdbc.sql(
                    "INSERT INTO sys_update_backout (sys_id, sys_created_by, sys_updated_by,"
                        + " remote_update_set, sequence, table_name, target_sys_id, existed, payload,"
                        + " mod_count_after) VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)")
                .param(SysIds.newId())
                .param(ctx.actor())
                .param(ctx.actor())
                .param(id)
                .param(seq++)
                .param(e.table())
                .param(e.sysId())
                .param(s.existed())
                .param(s.payload() == null ? null : s.payload().toString())
                .param(modAfter)
                .update();
          }
          setState(jdbc, ctx, id, COMMITTED, "committed_on");
          Map<String, Object> out = summary(jdbc, id);
          out.put(
              "commit",
              UpdateSetPayloads.map(
                  "applied", applied,
                  "unchanged", unchanged,
                  "deleted", deleted,
                  "skipped", skipped.size()));
          return out;
        });
  }

  private enum Outcome {
    APPLIED,
    UNCHANGED,
    DELETED
  }

  /** 트랜잭션 전체 롤백 (예외가 테넌트 트랜잭션 밖으로 나간다) */
  private static ApiException commitFailed(PackageEntry e, RuntimeException ex) {
    return new ApiException(
        HttpStatus.CONFLICT,
        "COMMIT_FAILED",
        Msg.of("server.commit.failed", e.table(), e.sysId(), cause(ex)),
        ex instanceof ApiException api ? api.errors() : List.of());
  }

  /**
   * 아직 적용하지 않아 이 환경에 없는 레코드를 가리키는 선택 참조 필드를 비운 엔트리. 그런 필드가 없으면 그대로 돌려준다.
   *
   * @param pending 아직 적용하지 않은 엔트리의 sys_id
   */
  private PackageEntry withoutPendingReferences(
      RecordContext system, PackageEntry e, Set<UUID> pending) {
    if (PackageEntry.DELETE.equals(e.action())) {
      return e;
    }
    ObjectNode payload = null;
    for (FieldMeta f : table(system, e.table()).allFields()) {
      String ref = e.payload().path(f.element()).asString("");
      if (!f.isReference() || f.reference() == null || f.mandatory() || ref.isEmpty()) {
        continue;
      }
      // 형식이 틀린 값은 여기서 거르지 않고 저장할 때의 검증에 맡긴다
      Optional<UUID> target =
          pending.stream()
              .filter(id -> id.toString().equalsIgnoreCase(ref) && !id.equals(e.sysId()))
              .findFirst();
      if (target.isPresent() && read(system, f.reference(), target.get()).isEmpty()) {
        payload = payload == null ? e.payload().deepCopy() : payload;
        payload.putNull(f.element());
      }
    }
    return payload == null
        ? e
        : new PackageEntry(e.table(), e.sysId(), e.action(), e.baseModCount(), payload);
  }

  /**
   * @param record 적용한 값을 버전 이력에 남길지 (참조를 비워 먼저 넣을 때는 남기지 않는다)
   */
  private Outcome apply(
      JdbcClient jdbc,
      RecordContext system,
      PackageEntry e,
      UUID scope,
      UUID remoteSet,
      boolean record) {
    // 앞선 엔트리가 딕셔너리를 바꿨을 수 있으므로 매번 조회한다 (이 트랜잭션의 미커밋 상태)
    TableMeta table = table(system, e.table());
    Optional<RecordData> current = read(system, table.name(), e.sysId());
    if (PackageEntry.DELETE.equals(e.action())) {
      if (current.isEmpty()) {
        return Outcome.UNCHANGED; // 이미 없음 (예: 테이블 삭제가 부속 메타데이터를 먼저 지움)
      }
      records.delete(system, table.name(), e.sysId(), null);
      capture.recordCommittedVersion(jdbc, system, table, current.get(), true, remoteSet);
      return Outcome.DELETED;
    }
    Map<String, Object> values = RecordPackageWriter.input(table, e.payload());
    if (table.has(UpdateSetPayloads.SCOPE) && !RecordPackageWriter.isScopeRecord(table)) {
      if (scope == null) {
        throw new PackageIntegrityException("scope is not installed");
      }
      values.put(UpdateSetPayloads.SCOPE, scope.toString());
    }
    RecordData saved;
    if (current.isEmpty()) {
      values.put("sys_id", e.sysId().toString());
      saved = records.insert(system, table.name(), values);
    } else {
      RecordPackageWriter.dropBlankNoOps(values, current.get());
      saved = records.update(system, table.name(), e.sysId(), values, null, false);
      if (saved.modCount() == current.get().modCount()) {
        return Outcome.UNCHANGED;
      }
    }
    RecordData full = read(system, table.name(), saved.sysId()).orElse(saved);
    if (record) {
      capture.recordCommittedVersion(jdbc, system, table, full, false, remoteSet);
    }
    return Outcome.APPLIED;
  }

  /** 해결 불가 error나 해결 선택이 없는 문제가 있으면 409. skip을 고른 엔트리 id를 돌려준다. */
  private static Set<UUID> checkProblems(JdbcClient jdbc, UUID id) {
    record Row(UUID entry, String allowed, String resolution) {}
    List<Row> rows =
        jdbc.sql(
                "SELECT entry, allowed_resolutions, resolution FROM sys_update_preview_problem"
                    + " WHERE remote_update_set = ?")
            .param(id)
            .query((rs, n) ->
                new Row(
                    rs.getObject("entry", UUID.class),
                    rs.getString("allowed_resolutions"),
                    rs.getString("resolution")))
            .list();
    if (rows.stream().anyMatch(r -> r.allowed().isEmpty())) {
      throw new ApiException(
          HttpStatus.CONFLICT, "COMMIT_BLOCKED", Msg.of("server.commit.blocked"));
    }
    if (rows.stream().anyMatch(r -> r.resolution() == null)) {
      throw new ApiException(
          HttpStatus.CONFLICT, "PROBLEMS_UNRESOLVED", Msg.of("server.commit.unresolved"));
    }
    Set<UUID> skipped = new HashSet<>();
    rows.stream()
        .filter(r -> "skip".equals(r.resolution()) && r.entry() != null)
        .forEach(r -> skipped.add(r.entry()));
    return skipped;
  }

  // ---------------------------------------------------------------- Back out

  private record Backout(
      int sequence,
      String table,
      UUID target,
      boolean existed,
      ObjectNode payload,
      Integer modCountAfter) {}

  /**
   * Commit 이전 상태로 복원. Commit이 만든 레코드는 지우고(필드는 P-02 규칙대로 비활성, 테이블은 DROP), 바꾼·지운 레코드는 스냅샷으로 되돌린다.
   * Commit 이후 그 레코드가 다시 바뀌었으면 409 BACKOUT_SUPERSEDED, Commit이 만든 테이블에 데이터가 있으면 409
   * BACKOUT_DATA_EXISTS.
   */
  public Map<String, Object> backout(RecordContext ctx, UUID id) {
    UpdateSetPayloads.requireAdmin(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RemoteSet set = lock(jdbc, id);
          requireState(set, COMMITTED);
          RecordContext system = systemContext(ctx);
          List<Backout> rows =
              jdbc.sql(
                      "SELECT sequence, table_name, target_sys_id, existed, payload::text AS payload,"
                          + " mod_count_after FROM sys_update_backout WHERE remote_update_set = ?"
                          + " ORDER BY sequence")
                  .param(id)
                  .query((rs, n) -> {
                    String p = rs.getString("payload");
                    return new Backout(
                        rs.getInt("sequence"),
                        rs.getString("table_name"),
                        rs.getObject("target_sys_id", UUID.class),
                        rs.getBoolean("existed"),
                        p == null ? null : (ObjectNode) UpdateSetPayloads.JSON.readTree(p),
                        (Integer) rs.getObject("mod_count_after"));
                  })
                  .list();

          // 1. 검사 (아무것도 바꾸기 전에)
          Map<Backout, RecordData> current = new HashMap<>();
          Set<String> droppedTables = new HashSet<>();
          for (Backout b : rows) {
            Optional<RecordData> now = read(system, b.table(), b.target());
            Integer mod = now.map(RecordData::modCount).orElse(null);
            if (!Objects.equals(mod, b.modCountAfter())) {
              throw new ApiException(
                  HttpStatus.CONFLICT,
                  "BACKOUT_SUPERSEDED",
                  Msg.of("server.backout.superseded", b.table(), b.target()));
            }
            now.ifPresent(r -> current.put(b, r));
            if (!b.existed() && "sys_db_object".equals(b.table()) && now.isPresent()) {
              String name = (String) now.get().get("name");
              if (records.count(system, name, EncodedQuery.EMPTY) > 0) {
                throw new ApiException(
                    HttpStatus.CONFLICT,
                    "BACKOUT_DATA_EXISTS",
                    Msg.of("server.backout.dataExists", name));
              }
              droppedTables.add(name);
            }
          }

          // 2. Commit이 만든 레코드 삭제 (역순). 삭제될 테이블의 부속 메타데이터는 테이블 삭제가 정리한다
          int removed = 0;
          for (Backout b : rows.reversed()) {
            RecordData now = current.get(b);
            if (b.existed()
                || now == null
                || belongsToDroppedTable(b.table(), now, droppedTables)) {
              continue;
            }
            if (read(system, b.table(), b.target()).isEmpty()) {
              continue;
            }
            TableMeta table = table(system, b.table());
            records.delete(system, b.table(), b.target(), null);
            capture.recordCommittedVersion(jdbc, system, table, now, true, id);
            removed++;
          }

          // 3. 바꾼·지운 레코드 복원 (적용 순서대로: 테이블 → 필드 → 그 밖)
          int restored = 0;
          for (Backout b : rows) {
            if (!b.existed()) {
              continue;
            }
            TableMeta table = table(system, b.table());
            ObjectNode payload = b.payload().deepCopy();
            Object scope =
                payload.has(UpdateSetPayloads.SCOPE)
                    ? payload.remove(UpdateSetPayloads.SCOPE).asString()
                    : null;
            Map<String, Object> values = RecordPackageWriter.input(table, payload);
            if (scope != null && table.has(UpdateSetPayloads.SCOPE)) {
              values.put(UpdateSetPayloads.SCOPE, scope);
            }
            RecordData saved;
            Optional<RecordData> existing = read(system, b.table(), b.target());
            if (existing.isPresent()) {
              RecordPackageWriter.dropBlankNoOps(values, existing.get());
              saved = records.update(system, b.table(), b.target(), values, null, false);
            } else {
              values.put("sys_id", b.target().toString());
              saved = records.insert(system, b.table(), values);
            }
            RecordData full = read(system, b.table(), saved.sysId()).orElse(saved);
            capture.recordCommittedVersion(jdbc, system, table, full, false, id);
            restored++;
          }
          setState(jdbc, ctx, id, BACKED_OUT, "backed_out_on");
          Map<String, Object> out = summary(jdbc, id);
          out.put("backout", UpdateSetPayloads.map("removed", removed, "restored", restored));
          return out;
        });
  }

  private static boolean belongsToDroppedTable(String table, RecordData r, Set<String> dropped) {
    return switch (table) {
      case "sys_dictionary", "sys_choice" -> dropped.contains(String.valueOf(r.get("name")));
      case "sys_number" -> dropped.contains(String.valueOf(r.get("category")));
      default -> false;
    };
  }

  // ---------------------------------------------------------------- 공용

  /** Commit·Back out·Preview 읽기: 사용자 이름으로 기록하되 system 권한, 현재 Update Set에 캡처하지 않음 */
  private static RecordContext systemContext(RecordContext ctx) {
    return ctx.elevated().withCaptureMode(CaptureMode.NONE);
  }

  private TableMeta table(RecordContext system, String name) {
    return dictionary
        .table(system.tenant(), name)
        .orElseThrow(() -> new PackageIntegrityException("table does not exist: " + name));
  }

  /** 테이블이 없으면 empty (Commit이 만들 테이블) */
  private Optional<RecordData> read(RecordContext system, String table, UUID id) {
    if (dictionary.table(system.tenant(), table).isEmpty()) {
      return Optional.empty();
    }
    return records.get(system, table, id, DisplayMode.FALSE);
  }

  private static Optional<UUID> scopeId(JdbcClient jdbc, String scope) {
    return jdbc.sql("SELECT sys_id FROM sys_scope WHERE scope = ?")
        .param(scope)
        .query(UUID.class)
        .optional();
  }

  private static RemoteSet lock(JdbcClient jdbc, UUID id) {
    return jdbc.sql(
            "SELECT sys_id, name, scope, state, document::text AS document"
                + " FROM sys_remote_update_set WHERE sys_id = ? FOR UPDATE")
        .param(id)
        .query((rs, n) ->
            new RemoteSet(
                rs.getObject("sys_id", UUID.class),
                rs.getString("name"),
                rs.getString("scope"),
                rs.getString("state"),
                UpdateSetPayloads.JSON.readTree(rs.getString("document"))))
        .optional()
        .orElseThrow(() -> UpdateSetPayloads.notFound("Remote Update Set"));
  }

  private static void requireState(RemoteSet set, String... allowed) {
    if (!List.of(allowed).contains(set.state())) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "INVALID_STATE",
          Msg.of("server.remoteSet.state", set.state(), String.join(", ", allowed)));
    }
  }

  private static void setState(
      JdbcClient jdbc, RecordContext ctx, UUID id, String state, String timestampColumn) {
    String ts = timestampColumn == null ? "" : ", \"" + timestampColumn + "\" = now()"; // 상수 컬럼명만
    jdbc.sql(
            "UPDATE sys_remote_update_set SET state = ?, sys_updated_by = ?, sys_updated_on = now(),"
                + " sys_mod_count = sys_mod_count + 1"
                + ts
                + " WHERE sys_id = ?")
        .param(state)
        .param(ctx.actor())
        .param(id)
        .update();
  }

  private static List<RemoteEntry> entries(JdbcClient jdbc, UUID id) {
    return jdbc.sql(
            "SELECT sys_id, table_name, target_sys_id, action, base_mod_count,"
                + " payload::text AS payload FROM sys_remote_update_entry"
                + " WHERE remote_update_set = ? ORDER BY sequence")
        .param(id)
        .query((rs, n) ->
            new RemoteEntry(
                rs.getObject("sys_id", UUID.class),
                new PackageEntry(
                    rs.getString("table_name"),
                    rs.getObject("target_sys_id", UUID.class),
                    rs.getString("action"),
                    (Integer) rs.getObject("base_mod_count"),
                    (ObjectNode) UpdateSetPayloads.JSON.readTree(rs.getString("payload")))))
        .list();
  }

  /** API 응답: 세트 요약 + 문제 목록 */
  private static Map<String, Object> summary(JdbcClient jdbc, UUID id) {
    Map<String, Object> out =
        jdbc.sql(
                "SELECT sys_id, name, origin_env, scope, state, checksum,"
                    + " (SELECT count(*) FROM sys_remote_update_entry e WHERE e.remote_update_set = s.sys_id)"
                    + " AS entry_count FROM sys_remote_update_set s WHERE sys_id = ?")
            .param(id)
            .query((rs, n) ->
                UpdateSetPayloads.map(
                    "sysId", rs.getObject("sys_id", UUID.class).toString(),
                    "name", rs.getString("name"),
                    "originEnv", rs.getString("origin_env"),
                    "scope", rs.getString("scope"),
                    "state", rs.getString("state"),
                    "checksum", rs.getString("checksum"),
                    "entryCount", rs.getLong("entry_count")))
            .single();
    List<Map<String, Object>> problems =
        jdbc.sql(
                "SELECT p.sys_id, p.type, p.code, p.description, p.allowed_resolutions,"
                    + " p.resolution, e.table_name, e.target_sys_id"
                    + " FROM sys_update_preview_problem p"
                    + " LEFT JOIN sys_remote_update_entry e ON e.sys_id = p.entry"
                    + " WHERE p.remote_update_set = ? ORDER BY p.type, e.sequence NULLS FIRST")
            .param(id)
            .query((rs, n) -> {
              String allowed = rs.getString("allowed_resolutions");
              UUID target = rs.getObject("target_sys_id", UUID.class);
              return UpdateSetPayloads.map(
                  "sysId", rs.getObject("sys_id", UUID.class).toString(),
                  "type", rs.getString("type"),
                  "code", rs.getString("code"),
                  "description", rs.getString("description"),
                  "table", rs.getString("table_name"),
                  "targetSysId", target == null ? null : target.toString(),
                  "allowedResolutions", allowed.isEmpty() ? List.of() : List.of(allowed.split(",")),
                  "resolution", rs.getString("resolution"));
            })
            .list();
    out.put("problems", problems);
    return out;
  }

  private static Msg cause(RuntimeException ex) {
    return switch (ex) {
      case ApiException api -> api.msg();
      case DataAccessException db -> Msg.of("server.commit.databaseError");
      default -> Msg.text(ex.getMessage());
    };
  }

  private static ApiException invalid(Msg message) {
    return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PACKAGE", message);
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }

  private static String truncate(String s, int max) {
    return s == null || s.length() <= max ? s : s.substring(0, max);
  }
}
