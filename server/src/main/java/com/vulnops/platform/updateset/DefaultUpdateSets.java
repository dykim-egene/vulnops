package com.vulnops.platform.updateset;

import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import org.springframework.stereotype.Component;

/**
 * 스코프(Application)마다 Default Update Set (P-07 §2). 테넌트를 만들거나 올릴 때 모든 스코프에 만들고, 새 스코프가 생기면 같은 트랜잭션에서
 * 만든다. 그래서 아무 세트도 고르지 않은 사용자도 상단바에서 Default를 보고 고를 수 있다.
 */
@Component
public class DefaultUpdateSets implements SchemaWriteHook {

  private static final String ACTOR = "system";

  private final TenantJdbc tenantJdbc;
  private final CurrentUpdateSetResolver resolver;

  DefaultUpdateSets(TenantJdbc tenantJdbc, CurrentUpdateSetResolver resolver) {
    this.tenantJdbc = tenantJdbc;
    this.resolver = resolver;
  }

  /** 모든 스코프에 Default가 있게 한다 (이미 있으면 그대로) */
  public void ensure(TenantKey tenant) {
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          resolver.ensureDefaults(jdbc, ACTOR);
          return null;
        });
  }

  @Override
  public boolean supports(String table) {
    return "sys_scope".equals(table);
  }

  @Override
  public void afterSave(Event e) {
    if (e.operation() == Operation.CREATE) {
      resolver.defaultFor(e.jdbc(), e.current().sysId(), e.ctx().actor());
    }
  }
}
