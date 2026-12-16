package com.vulnops.platform.sla;

import com.vulnops.common.DryRun;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.RecordWriteListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 저장할 때 SLA 조건을 판단해 결과와 저장 시각을 작업으로 등록한다 (P-16 §6). 측정은 {@link SlaEngine}이 한다. 오류는 저장을 막지 않는다. */
@Component
class SlaTrigger implements RecordWriteListener {

  /** 한 레코드의 정의별 판단 */
  private record Flags(
      boolean start, boolean pause, boolean stop, OffsetDateTime from, OffsetDateTime target) {}

  private final SlaCache cache;
  private final ObjectProvider<JobQueue> queue;
  private final ObjectProvider<RecordService> records;
  private final ObjectProvider<ScriptConditions> conditions;
  private final TenantJdbc tenantJdbc;
  private final SyslogWriter syslog;

  SlaTrigger(
      SlaCache cache,
      ObjectProvider<JobQueue> queue,
      ObjectProvider<RecordService> records,
      ObjectProvider<ScriptConditions> conditions,
      TenantJdbc tenantJdbc,
      SyslogWriter syslog) {
    this.cache = cache;
    this.queue = queue;
    this.records = records;
    this.conditions = conditions;
    this.tenantJdbc = tenantJdbc;
    this.syslog = syslog;
  }

  @Override
  public void afterWrite(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current) {
    if (ctx.packageApply()
        || DryRun.active()
        || ctx.captureMode() == CaptureMode.NONE
        || table.name().startsWith("sys")) {
      return;
    }
    List<SlaDefinition> applicable =
        cache.definitions(ctx.tenant()).stream()
            .filter(d -> table.hierarchy().contains(d.table()))
            .toList();
    if (applicable.isEmpty()) {
      return;
    }
    if (operation == Operation.DELETE) {
      if (previous != null) {
        ObjectNode payload = payload(table, previous.sysId(), OffsetDateTime.now(ZoneOffset.UTC));
        payload.put("deleted", true);
        enqueue(ctx.tenant(), previous.sysId(), payload);
      }
      return;
    }
    if (current == null || (operation != Operation.CREATE && operation != Operation.WRITE)) {
      return;
    }
    OffsetDateTime at =
        current.get("sys_updated_on") instanceof OffsetDateTime t
            ? t
            : OffsetDateTime.now(ZoneOffset.UTC);
    ObjectNode payload = payload(table, current.sysId(), at);
    ArrayNode list = payload.putArray("sla");
    for (SlaDefinition d : applicable) {
      try {
        tenantJdbc.inSavepoint(
            ctx.tenant(),
            j -> {
              add(ctx.tenant(), table, d, previous, current, list);
              return null;
            });
      } catch (RuntimeException e) {
        error(syslog, ctx.tenant(), d.sysId(), d.name(), "SLA conditions could not be checked", e);
      }
    }
    if (!list.isEmpty()) {
      enqueue(ctx.tenant(), current.sysId(), payload);
    }
  }

  /** 바뀐 것이 없고 새로 시작할 일도 없으면 등록하지 않는다 */
  private void add(
      TenantKey tenant,
      TableMeta table,
      SlaDefinition d,
      RecordData previous,
      RecordData current,
      ArrayNode list) {
    Flags now = flags(tenant, table, d, current);
    boolean starts = d.active() && now.start() && !now.stop();
    if (previous == null) {
      if (!starts) {
        return;
      }
    } else if (now.equals(flags(tenant, table, d, previous))
        && !(starts && !open(tenant, d, current.sysId()))) {
      return;
    }
    ObjectNode n = list.addObject();
    n.put("id", d.sysId().toString());
    n.put("start", now.start());
    n.put("pause", now.pause());
    n.put("stop", now.stop());
    if (now.from() != null) {
      n.put("from", now.from().toString());
    }
    if (now.target() != null) {
      n.put("target", now.target().toString());
    }
  }

  private Flags flags(TenantKey tenant, TableMeta table, SlaDefinition d, RecordData r) {
    return new Flags(
        matches(tenant, table, d, d.start(), r),
        d.pause() != null && !d.pause().isBlank() && matches(tenant, table, d, d.pause(), r),
        matches(tenant, table, d, d.stop(), r),
        d.startField() == null ? null : (OffsetDateTime) r.get(d.startField()),
        d.targetField() == null ? null : (OffsetDateTime) r.get(d.targetField()));
  }

  private boolean matches(
      TenantKey tenant, TableMeta table, SlaDefinition d, String condition, RecordData r) {
    return conditions
        .getObject()
        .matches(RecordContext.system(tenant), table, condition, r, "SLA " + d.name());
  }

  private boolean open(TenantKey tenant, SlaDefinition d, UUID document) {
    return records
            .getObject()
            .count(
                RecordContext.system(tenant),
                SlaEngine.RECORD,
                EncodedQuery.parse(
                    "document=" + document + "^sla=" + d.sysId() + "^" + SlaEngine.OPEN_QUERY))
        > 0;
  }

  private static ObjectNode payload(TableMeta table, UUID document, OffsetDateTime at) {
    ObjectNode n = SlaTerms.JSON.createObjectNode();
    n.put("table", table.name());
    n.put("document", document.toString());
    n.put("at", at.toString());
    return n;
  }

  /** 레코드별로 저장한 순서대로 처리한다. 작업이 만든 저장이어도 깊이에 세지 않는다 (측정이 빠지면 안 된다) */
  private void enqueue(TenantKey tenant, UUID document, ObjectNode payload) {
    queue
        .getObject()
        .enqueueDerived(RecordContext.system(tenant), SlaJob.request(document, payload));
  }

  static void error(
      SyslogWriter syslog,
      TenantKey tenant,
      UUID sla,
      String name,
      String message,
      RuntimeException e) {
    syslog.write(
        tenant,
        RecordContext.SYSTEM_USER,
        List.of(
            new SyslogWriter.Entry(
                SyslogWriter.Level.ERROR,
                "sla:" + name,
                SlaDefinition.TABLE,
                sla,
                message + ": " + e.getClass().getSimpleName())));
  }
}
