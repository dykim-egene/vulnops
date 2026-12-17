package com.vulnops.platform.notification;

import com.vulnops.common.QuietWrites;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordSnapshots;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.RecordWriteListener;
import com.vulnops.platform.record.query.RecordMatcher;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.tenant.TenantJdbc;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code record} 알림의 발송 조건 검사 (P-12 §B.3.1). 저장 트랜잭션에서 조건과 발송 빈도를 검사하고, 맞는 알림을 모아 작업 하나로 등록한다. 수신자와
 * 내용은 커밋 후 {@link NotificationJob}이 만든다. 조건 오류는 저장을 막지 않고 syslog에 남긴다.
 */
@Component
class NotificationTrigger implements RecordWriteListener {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final NotificationCache cache;
  private final ObjectProvider<ScriptConditions> conditions;
  private final ObjectProvider<JobQueue> queue;
  private final TenantJdbc tenantJdbc;
  private final SyslogWriter syslog;

  NotificationTrigger(
      NotificationCache cache,
      ObjectProvider<ScriptConditions> conditions,
      ObjectProvider<JobQueue> queue,
      TenantJdbc tenantJdbc,
      SyslogWriter syslog) {
    this.cache = cache;
    this.conditions = conditions;
    this.queue = queue;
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
    // 이관은 업무 자동화를 일으키지 않는다 (async BR과 같음)
    // 가져오기로 생긴 레코드는 완료 알림으로 대신한다 (P-14 §9)
    if (QuietWrites.active()
        || ctx.packageApply()
        || ctx.captureMode() == CaptureMode.NONE
        || current == null
        || (operation != Operation.CREATE && operation != Operation.WRITE)) {
      return;
    }
    boolean insert = operation == Operation.CREATE;
    List<UUID> matched = new ArrayList<>();
    for (Notification n : cache.active(ctx.tenant())) {
      if (!Notification.RECORD.equals(n.sendWhen())
          || !appliesTo(n, table)
          || !(insert ? n.onInsert() : n.onUpdate())) {
        continue;
      }
      try {
        if (fires(ctx, table, n, insert, previous, current)) {
          matched.add(n.sysId());
        }
      } catch (RuntimeException e) {
        syslog.write(
            ctx.tenant(),
            ctx.actor(),
            List.of(
                new SyslogWriter.Entry(
                    SyslogWriter.Level.ERROR,
                    Notification.TABLE + ":" + n.name(),
                    Notification.TABLE,
                    n.sysId(),
                    "Notification condition could not be checked: "
                        + e.getClass().getSimpleName())));
      }
    }
    if (matched.isEmpty()) {
      return;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("kind", Notification.RECORD);
    payload.put("table", table.name());
    payload.put("sys_id", current.sysId().toString());
    payload.put("action", insert ? "insert" : "update");
    payload.put("notifications", matched.stream().map(UUID::toString).toList());
    if (ctx.userSysId() != null) {
      payload.put("actor", ctx.userSysId().toString());
    }
    if (previous != null) {
      payload.put("previous", RecordSnapshots.snapshot(table, previous));
    }
    // 같은 레코드의 알림은 저장 순서대로 처리한다 (first_only 검사가 앞의 발송을 본다)
    queue
        .getObject()
        .enqueue(
            RecordContext.system(ctx.tenant(), ctx.actor()),
            new JobRequest(
                NotificationJob.TYPE,
                "Notifications for " + table.name(),
                JSON.writeValueAsString(payload),
                null,
                JobRequest.DEFAULT_PRIORITY,
                NotificationJob.GROUP_PREFIX + current.sysId()));
  }

  /** 값이 같은지 (빈 값 포함) */
  static boolean same(Object a, Object b) {
    return a == null || b == null ? a == b : RecordMatcher.same(a, b);
  }

  static boolean appliesTo(Notification n, TableMeta table) {
    if (n.tableName() == null) {
      return false;
    }
    return n.includeChildren()
        ? table.hierarchy().contains(n.tableName())
        : table.name().equals(n.tableName());
  }

  private boolean fires(
      RecordContext ctx,
      TableMeta table,
      Notification n,
      boolean insert,
      RecordData previous,
      RecordData current) {
    if (!matches(ctx, table, n, current)) {
      return false;
    }
    if (insert) {
      return true;
    }
    return switch (n.frequency()) {
      case "every" -> true;
      case "on_change" ->
          n.changeFields().stream()
              .anyMatch(f -> previous == null || !same(previous.get(f), current.get(f)));
      case "first_only" -> !sentBefore(ctx, n.sysId(), current.sysId());
      default -> previous == null || !matches(ctx, table, n, previous);
    };
  }

  private boolean matches(RecordContext ctx, TableMeta table, Notification n, RecordData record) {
    return conditions
        .getObject()
        .matches(ctx, table, n.condition(), record, "Notification " + n.name());
  }

  /** 이 레코드로 이 알림의 메일을 만든 적이 있는지 (발송 로그 기준) */
  boolean sentBefore(RecordContext ctx, UUID notification, UUID document) {
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc ->
            jdbc.sql(
                    """
                    SELECT EXISTS (SELECT 1 FROM "sys_email_log"
                                    WHERE "notification" = ? AND "document" = ?)
                    """)
                .param(notification)
                .param(document)
                .query(Boolean.class)
                .single());
  }
}
