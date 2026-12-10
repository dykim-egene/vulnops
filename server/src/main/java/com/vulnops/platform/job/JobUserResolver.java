package com.vulnops.platform.job;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.security.role.RoleResolver;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 작업의 실행 사용자 (P-12 §A.3). 저장할 때의 Role이 아니라 실행 시점의 Role을 쓰고, elevate한 Role은 주지 않는다. 로그인 실패로 잠긴 사용자가
 * 이미 만든 작업은 실행한다 (잠금은 로그인만 막는다).
 */
@Component
public class JobUserResolver {

  private final TenantJdbc tenantJdbc;
  private final RoleResolver roles;

  public JobUserResolver(TenantJdbc tenantJdbc, RoleResolver roles) {
    this.tenantJdbc = tenantJdbc;
    this.roles = roles;
  }

  /** 사용자가 없거나 비활성이면 {@link JobFailedException} */
  RecordContext resolve(TenantKey tenant, Job job) {
    if (job.runUser() == null) {
      return RecordContext.system(tenant, job.actor());
    }
    return find(tenant, "\"sys_id\" = ?", job.runUser(), job.impersonator());
  }

  /** 사용자 sys_id로 (워크플로우 실행 사용자, P-13 §14.1). 사용자가 없거나 비활성이면 {@link JobFailedException} */
  public RecordContext byId(TenantKey tenant, UUID user) {
    return find(tenant, "\"sys_id\" = ?", user, null);
  }

  /** 예약 작업의 {@code run_as}. 사용자가 없거나 비활성이면 {@link JobFailedException} */
  RecordContext byName(TenantKey tenant, String userName) {
    return find(tenant, "\"user_name\" = ?", userName, null);
  }

  /**
   * @param where 고정 SQL 조건
   */
  private RecordContext find(TenantKey tenant, String where, Object value, String impersonator) {
    return tenantJdbc.inTenant(
        tenant,
        jdbc ->
            jdbc.sql(
                    """
                    SELECT "sys_id", "user_name", "language", "time_zone" FROM "sys_user"
                     WHERE "active" AND\s\
                    """
                        + where)
                .param(value)
                .query((rs, i) ->
                    new RecordContext(
                        tenant,
                        rs.getObject("sys_id", UUID.class),
                        rs.getString("user_name"),
                        Set.copyOf(
                            roles.effectiveRoles(
                                jdbc, rs.getObject("sys_id", UUID.class), Set.of())),
                        false,
                        CaptureMode.CURRENT,
                        false,
                        impersonator,
                        rs.getString("language"),
                        rs.getString("time_zone")))
                .optional()
                .orElseThrow(() ->
                    new JobFailedException("The user who runs this job is missing or inactive")));
  }
}
