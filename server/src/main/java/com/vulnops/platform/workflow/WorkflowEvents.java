package com.vulnops.platform.workflow;

import com.vulnops.platform.event.EventReceiver;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.tenant.TenantJdbc;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 이벤트를 기다리는 wait 스텝을 깨운다 (P-13 §8, M8.4d-2). 이벤트를 나누는 트랜잭션에서 같은 레코드·같은 이름을 기다리는 실행만 */
@Component
class WorkflowEvents implements EventReceiver {

  private final ObjectProvider<WorkflowEngine> engine;
  private final TenantJdbc tenantJdbc;

  WorkflowEvents(ObjectProvider<WorkflowEngine> engine, TenantJdbc tenantJdbc) {
    this.engine = engine;
    this.tenantJdbc = tenantJdbc;
  }

  @Override
  public void dispatch(RecordContext ctx, UUID event, String eventName) {
    RecordContext system = RecordContext.system(ctx.tenant());
    tenantJdbc.inTenant(
        ctx.tenant(),
        j -> {
          UUID document =
              j.sql("SELECT \"document\" FROM \"sysevent\" WHERE \"sys_id\" = ?")
                  .param(event)
                  .query(UUID.class)
                  .optional()
                  .orElse(null);
          if (document != null) {
            engine.getObject().wakeByEvent(system, j, document, eventName);
          }
          return null;
        });
  }
}
