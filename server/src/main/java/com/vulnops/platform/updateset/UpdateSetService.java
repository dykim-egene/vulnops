package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.updateset.CurrentUpdateSetResolver.UpdateSetRef;
import com.vulnops.tenant.TenantJdbc;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 현재 Update Set 조회·전환 (P-07 §6 중 M2분). */
@Service
public class UpdateSetService {

  private static final String PREFERENCE_TABLE = "sys_user_preference";

  private final TenantJdbc tenantJdbc;
  private final CurrentUpdateSetResolver resolver;
  private final RecordService records;

  public UpdateSetService(
      TenantJdbc tenantJdbc, CurrentUpdateSetResolver resolver, RecordService records) {
    this.tenantJdbc = tenantJdbc;
    this.resolver = resolver;
    this.records = records;
  }

  /** 현재 스코프(Application) */
  public record ScopeRef(UUID sysId, String scope, String name) {}

  /** 현재 스코프에서 고른 세트, 없으면 그 스코프의 Default. 조회만으로 세트를 만들지 않는다. */
  public Optional<UpdateSetRef> current(RecordContext ctx) {
    requireFulfiller(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          UUID scope = resolver.currentScope(jdbc, ctx.userSysId());
          return resolver
              .preferred(jdbc, ctx.userSysId(), scope, false)
              .or(() -> resolver.findDefault(jdbc, scope));
        });
  }

  /** 선택기 목록의 세트 */
  public record SetOption(UUID sysId, String name) {}

  /**
   * 스코프와 Update Set을 고를 수 있는 사람: Role이 하나 이상 있는 사용자(fulfiller). Role이 없는 요청자는 메타데이터를 고치지 않으므로 고를 일이
   * 없다.
   */
  public static void requireFulfiller(RecordContext ctx) {
    if (ctx.userSysId() == null || ctx.roles().isEmpty()) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "ACCESS_DENIED", Msg.of("server.updateset.fulfillerOnly"));
    }
  }

  /** 고를 수 있는 스코프 (스코프 이름 순). 테이블 ACL은 admin만이라 선택기용으로 필요한 값만 준다 */
  public List<ScopeRef> scopes(RecordContext ctx) {
    requireFulfiller(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc ->
            jdbc.sql("SELECT sys_id, scope, name FROM sys_scope ORDER BY scope")
                .query((rs, i) ->
                    new ScopeRef(
                        rs.getObject("sys_id", UUID.class),
                        rs.getString("scope"),
                        rs.getString("name")))
                .list());
  }

  /** 현재 스코프의 진행 중인 세트 (이름 순). 스코프가 없는 예전 세트는 global로 본다 */
  public List<SetOption> inProgressSets(RecordContext ctx) {
    requireFulfiller(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          UUID scope = resolver.currentScope(jdbc, ctx.userSysId());
          UUID global = resolver.globalScope(jdbc);
          return jdbc.sql(
                  "SELECT sys_id, name FROM sys_update_set WHERE state = ? AND COALESCE(application,"
                      + " ?) = ? ORDER BY name, sys_id")
              .param(CurrentUpdateSetResolver.IN_PROGRESS)
              .param(global)
              .param(scope)
              .query((rs, i) ->
                  new SetOption(rs.getObject("sys_id", UUID.class), rs.getString("name")))
              .list();
        });
  }

  public ScopeRef currentScope(RecordContext ctx) {
    requireFulfiller(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(), jdbc -> scope(jdbc, resolver.currentScope(jdbc, ctx.userSysId())));
  }

  /** 현재 스코프 전환. 그 스코프에서 마지막으로 고른 세트(없으면 Default)가 현재 세트가 된다 */
  public ScopeRef setCurrentScope(RecordContext ctx, UUID scopeSysId) {
    requireFulfiller(ctx);
    ScopeRef scope =
        tenantJdbc.inTenant(
            ctx.tenant(),
            jdbc ->
                jdbc.sql("SELECT count(*) FROM sys_scope WHERE sys_id = ?")
                            .param(scopeSysId)
                            .query(Long.class)
                            .single()
                        > 0
                    ? scope(jdbc, scopeSysId)
                    : null);
    if (scope == null) {
      throw new ApiException(
          HttpStatus.NOT_FOUND, "SCOPE_NOT_FOUND", Msg.of("server.updateset.scopeNotFound"));
    }
    savePreference(ctx, CurrentUpdateSetResolver.SCOPE_PREFERENCE, scopeSysId.toString());
    return scope;
  }

  /** 현재 세트 전환. 진행 중인 세트만 고를 수 있고, 세트의 스코프가 현재 스코프가 된다. */
  public UpdateSetRef setCurrent(RecordContext ctx, UUID updateSetSysId) {
    requireFulfiller(ctx);
    UpdateSetRef set =
        tenantJdbc
            .inTenant(ctx.tenant(), jdbc -> resolver.find(jdbc, updateSetSysId, false))
            .orElseThrow(() ->
                new ApiException(
                    HttpStatus.NOT_FOUND,
                    "UPDATE_SET_NOT_FOUND",
                    Msg.of("server.updateset.notFound")));
    if (!set.inProgress()) {
      throw CurrentUpdateSetResolver.notInProgress(set);
    }
    savePreference(
        ctx, CurrentUpdateSetResolver.setPreference(set.application()), set.sysId().toString());
    savePreference(ctx, CurrentUpdateSetResolver.SCOPE_PREFERENCE, set.application().toString());
    return set;
  }

  public String scopeName(RecordContext ctx, UUID scope) {
    return tenantJdbc.inTenant(ctx.tenant(), jdbc -> resolver.scopeName(jdbc, scope));
  }

  private static ScopeRef scope(org.springframework.jdbc.core.simple.JdbcClient jdbc, UUID id) {
    return jdbc.sql("SELECT sys_id, scope, name FROM sys_scope WHERE sys_id = ?")
        .param(id)
        .query((rs, i) ->
            new ScopeRef(
                rs.getObject("sys_id", UUID.class), rs.getString("scope"), rs.getString("name")))
        .single();
  }

  /** 기본설정은 사용자 대신 서버가 저장한다 */
  private void savePreference(RecordContext ctx, String name, String value) {
    RecordContext system = ctx.elevated();
    EncodedQuery query = EncodedQuery.parse("user=" + ctx.userSysId() + "^name=" + name);
    List<RecordData> existing =
        records.query(system, PREFERENCE_TABLE, query, 1, 0, DisplayMode.FALSE).rows();
    if (existing.isEmpty()) {
      Map<String, Object> pref = new LinkedHashMap<>();
      pref.put("user", ctx.userSysId().toString());
      pref.put("name", name);
      pref.put("value", value);
      records.insert(system, PREFERENCE_TABLE, pref);
    } else {
      records.update(
          system,
          PREFERENCE_TABLE,
          existing.getFirst().sysId(),
          Map.of("value", value),
          null,
          false);
    }
  }
}
