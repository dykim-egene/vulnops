package com.vulnops.platform.workflow;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.event.EventReceiver;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.tenant.TenantJdbc;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * 이벤트를 나누는 트랜잭션에서 (P-13 §4.2·§8):
 *
 * <ul>
 *   <li>이벤트 트리거 워크플로우를 시작한다 (M8.4d-3a). 워크플로우에 테이블이 있으면 이벤트의 레코드가 그 테이블이고 조건에 맞을 때만. 시작한 사람은 이벤트를
 *       발생시킨 사용자
 *   <li>같은 레코드·같은 이름을 기다리는 wait 스텝을 깨운다 (M8.4d-2)
 * </ul>
 */
@Component
class WorkflowEvents implements EventReceiver {

  private static final String EVENT_TABLE = "sysevent";

  private final ObjectProvider<WorkflowEngine> engine;
  private final ObjectProvider<WorkflowRuns> runs;
  private final ObjectProvider<RecordService> records;
  private final ObjectProvider<ScriptConditions> conditions;
  private final WorkflowCache cache;
  private final TenantJdbc tenantJdbc;

  WorkflowEvents(
      ObjectProvider<WorkflowEngine> engine,
      ObjectProvider<WorkflowRuns> runs,
      ObjectProvider<RecordService> records,
      ObjectProvider<ScriptConditions> conditions,
      WorkflowCache cache,
      TenantJdbc tenantJdbc) {
    this.engine = engine;
    this.runs = runs;
    this.records = records;
    this.conditions = conditions;
    this.cache = cache;
    this.tenantJdbc = tenantJdbc;
  }

  @Override
  public void dispatch(RecordContext ctx, UUID event, String eventName) {
    RecordContext system = RecordContext.system(ctx.tenant(), ctx.actor());
    RecordData e =
        records.getObject().get(system, EVENT_TABLE, event, DisplayMode.FALSE).orElse(null);
    if (e == null) {
      return;
    }
    UUID document = (UUID) e.get("document");
    for (Published wf : cache.active(ctx.tenant())) {
      Program.Trigger t = wf.program().trigger();
      if (Program.EVENT.equals(t.type()) && eventName.equals(t.event())) {
        start(system, wf, e, document);
      }
    }
    if (document != null) {
      tenantJdbc.inTenant(
          ctx.tenant(),
          j -> {
            engine
                .getObject()
                .wakeByEvent(RecordContext.system(ctx.tenant()), j, document, eventName);
            return null;
          });
    }
  }

  /** 워크플로우 하나. 오류는 다른 워크플로우·이벤트 처리를 막지 않는다 */
  private void start(RecordContext system, Published wf, RecordData event, UUID document) {
    Program.Trigger t = wf.program().trigger();
    try {
      tenantJdbc.inSavepoint(
          system.tenant(),
          j -> {
            TableMeta table = null;
            RecordData record = null;
            if (t.table() != null) {
              String eventTable = (String) event.get("table_name");
              if (document == null || eventTable == null) {
                return null; // 레코드가 없는 이벤트
              }
              RecordService rs = records.getObject();
              record = rs.get(system, eventTable, document, DisplayMode.FALSE).orElse(null);
              if (record == null) {
                return null;
              }
              table = rs.table(system, record.table());
              if (!WorkflowService.appliesTo(t, table)
                  || !conditions
                      .getObject()
                      .matches(system, table, t.condition(), record, "Workflow " + wf.name())) {
                return null;
              }
            }
            ObjectNode values = WorkflowValues.JSON.createObjectNode();
            values.put("name", (String) event.get("name"));
            values.put("parm1", (String) event.get("parm1"));
            values.put("parm2", (String) event.get("parm2"));
            runs.getObject()
                .start(
                    system.tenant(),
                    new WorkflowRuns.Start(
                        wf,
                        Program.EVENT,
                        table,
                        record,
                        null,
                        null,
                        (UUID) event.get("user"),
                        system.actor(),
                        values));
            return null;
          });
    } catch (RuntimeException ex) {
      runs.getObject()
          .error(
              system.tenant(),
              system.actor(),
              wf,
              "Workflow could not be started by event "
                  + event.get("name")
                  + ": "
                  + WorkflowEngine.describe(ex));
    }
  }
}
