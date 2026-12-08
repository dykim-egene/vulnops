package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.updateset.pkg.RecordPackageWriter;
import com.vulnops.tenant.TenantJdbc;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 레코드 버전 이력·비교·복원 (P-07 §3·§6). 버전은 {@code sys_update_version}(캡처·Commit·Back out 때 기록)에서 읽는다.
 *
 * <p>복원은 사용자 컨텍스트로 레코드 엔진에 쓴다 → ACL 검사, 현재 Update Set에 캡처된다.
 */
@Service
public class UpdateSetVersionService {

  private final TenantJdbc tenantJdbc;
  private final RecordService records;

  public UpdateSetVersionService(TenantJdbc tenantJdbc, RecordService records) {
    this.tenantJdbc = tenantJdbc;
    this.records = records;
  }

  private record Version(
      UUID sysId,
      String action,
      OffsetDateTime createdOn,
      String createdBy,
      String source,
      String remoteUpdateSet,
      String payload) {}

  public List<Map<String, Object>> list(RecordContext ctx, String table, UUID sysId) {
    UpdateSetPayloads.requireAdmin(ctx);
    versionedTable(ctx, table);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc ->
            versions(jdbc, table, sysId, null).stream()
                .map(v ->
                    UpdateSetPayloads.map(
                        "sysId", v.sysId().toString(),
                        "action", v.action(),
                        "createdOn",
                            DateTimeFormatter.ISO_INSTANT.format(v.createdOn().toInstant()),
                        "createdBy", v.createdBy(),
                        "updateSet", v.source(),
                        "remoteUpdateSet", v.remoteUpdateSet()))
                .toList());
  }

  /** 두 버전(또는 버전과 현재 레코드)의 필드 차이. {@code to}가 null이면 현재 레코드와 비교한다. */
  public Map<String, Object> diff(RecordContext ctx, String table, UUID sysId, UUID from, UUID to) {
    UpdateSetPayloads.requireAdmin(ctx);
    TableMeta meta = versionedTable(ctx, table);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          ObjectNode left = payload(version(jdbc, table, sysId, from));
          ObjectNode right;
          if (to != null) {
            right = payload(version(jdbc, table, sysId, to));
          } else {
            right =
                records
                    .get(ctx, table, sysId, DisplayMode.FALSE)
                    .map(r -> UpdateSetPayloads.exportable(meta, r))
                    .orElse(UpdateSetPayloads.JSON.createObjectNode());
          }
          Set<String> fields = new LinkedHashSet<>(left.propertyNames());
          fields.addAll(right.propertyNames());
          List<Map<String, Object>> changes = new ArrayList<>();
          for (String f : fields) {
            JsonNode a = left.has(f) ? left.get(f) : NullNode.getInstance();
            JsonNode b = right.has(f) ? right.get(f) : NullNode.getInstance();
            if (!a.equals(b)) {
              changes.add(UpdateSetPayloads.map("field", f, "from", a, "to", b));
            }
          }
          return UpdateSetPayloads.map(
              "from",
              from.toString(),
              "to",
              to == null ? "current" : to.toString(),
              "changes",
              changes);
        });
  }

  /** 레코드를 버전의 상태로 되돌린다. 레코드가 지워졌으면 그 버전으로 다시 만든다. */
  public RecordData restore(RecordContext ctx, String table, UUID sysId, UUID versionId) {
    UpdateSetPayloads.requireAdmin(ctx);
    TableMeta meta = versionedTable(ctx, table);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          Version v = version(jdbc, table, sysId, versionId);
          JsonNode captured = UpdateSetPayloads.JSON.readTree(v.payload());
          ObjectNode payload = UpdateSetPayloads.JSON.createObjectNode();
          for (Map.Entry<String, JsonNode> e :
              UpdateSetPayloads.exportable(captured).properties()) {
            // 버전 이후 비활성화된 필드는 건너뛴다
            Optional<FieldMeta> f = meta.activeField(e.getKey());
            if (f.isPresent() && f.get().type().hasColumn() && !f.get().type().isSecret()) {
              payload.set(e.getKey(), e.getValue());
            }
          }
          Map<String, Object> values = RecordPackageWriter.input(meta, payload);
          Optional<RecordData> existing = records.get(ctx, table, sysId, DisplayMode.FALSE);
          if (existing.isPresent()) {
            RecordPackageWriter.dropBlankNoOps(values, existing.get());
            return records.update(ctx, table, sysId, values, null, false);
          }
          JsonNode scope = captured.get(UpdateSetPayloads.SCOPE);
          if (scope != null && scope.isString() && meta.has(UpdateSetPayloads.SCOPE)) {
            values.put(UpdateSetPayloads.SCOPE, scope.asString());
          }
          values.put("sys_id", sysId.toString());
          return records.insert(ctx, table, values);
        });
  }

  // ---------------------------------------------------------------- 내부

  private TableMeta versionedTable(RecordContext ctx, String table) {
    TableMeta meta = records.table(ctx, table);
    if (!meta.updateSynch()) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "NOT_VERSIONED", Msg.of("server.updateset.notVersioned"));
    }
    return meta;
  }

  private static ObjectNode payload(Version v) {
    return UpdateSetPayloads.exportable(UpdateSetPayloads.JSON.readTree(v.payload()));
  }

  private static Version version(JdbcClient jdbc, String table, UUID sysId, UUID versionId) {
    return versions(jdbc, table, sysId, versionId).stream()
        .findFirst()
        .orElseThrow(() -> UpdateSetPayloads.notFound(Msg.of("server.updateset.versionRecord")));
  }

  private static List<Version> versions(JdbcClient jdbc, String table, UUID sysId, UUID versionId) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("table", table);
    params.put("target", sysId);
    String filter = "";
    if (versionId != null) {
      filter = " AND v.sys_id = :version";
      params.put("version", versionId);
    }
    return jdbc.sql(
            "SELECT v.sys_id, v.action, v.sys_created_on, v.sys_created_by, v.payload::text AS payload,"
                + " s.name AS source_name, r.name AS remote_name"
                + " FROM sys_update_version v"
                + " LEFT JOIN sys_update_set s ON s.sys_id = v.source"
                + " LEFT JOIN sys_remote_update_set r ON r.sys_id = v.remote_update_set"
                + " WHERE v.table_name = :table AND v.target_sys_id = :target"
                + filter
                + " ORDER BY v.sys_created_on DESC, v.sys_id DESC")
        .params(params)
        .query((rs, n) ->
            new Version(
                rs.getObject("sys_id", UUID.class),
                rs.getString("action"),
                rs.getObject("sys_created_on", OffsetDateTime.class),
                rs.getString("sys_created_by"),
                rs.getString("source_name"),
                rs.getString("remote_name"),
                rs.getString("payload")))
        .list();
  }
}
