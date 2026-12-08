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

  /** 기본설정의 세트, 없으면 global Default. 조회만으로 세트를 만들지 않는다. */
  public Optional<UpdateSetRef> current(RecordContext ctx) {
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc ->
            resolver
                .preferred(jdbc, ctx.userSysId(), false)
                .or(() -> resolver.findDefault(jdbc, resolver.globalScope(jdbc))));
  }

  /** 현재 세트 전환. 진행 중인 세트만 고를 수 있다. 기본설정은 사용자 대신 서버가 저장한다 (M2 임시 ACL은 admin만 허용). */
  public UpdateSetRef setCurrent(RecordContext ctx, UUID updateSetSysId) {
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
    RecordContext system = ctx.elevated();
    EncodedQuery query =
        EncodedQuery.parse(
            "user=" + ctx.userSysId() + "^name=" + CurrentUpdateSetResolver.PREFERENCE);
    List<RecordData> existing =
        records.query(system, PREFERENCE_TABLE, query, 1, 0, DisplayMode.FALSE).rows();
    if (existing.isEmpty()) {
      Map<String, Object> pref = new LinkedHashMap<>();
      pref.put("user", ctx.userSysId().toString());
      pref.put("name", CurrentUpdateSetResolver.PREFERENCE);
      pref.put("value", set.sysId().toString());
      records.insert(system, PREFERENCE_TABLE, pref);
    } else {
      records.update(
          system,
          PREFERENCE_TABLE,
          existing.getFirst().sysId(),
          Map.of("value", set.sysId().toString()),
          null,
          false);
    }
    return set;
  }
}
