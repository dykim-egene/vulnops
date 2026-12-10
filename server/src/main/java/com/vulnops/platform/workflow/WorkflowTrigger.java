package com.vulnops.platform.workflow;

import com.vulnops.common.DryRun;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.RecordWriteListener;
import com.vulnops.platform.record.query.RecordMatcher;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import com.vulnops.platform.workflow.Program.Trigger;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.tenant.TenantJdbc;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 레코드 트리거 (P-13 §4.1, ADR-011 결정 1). 저장 트랜잭션에서 조건과 실행 빈도를 검사하고 실행과 첫 작업을 등록한다. 조건 오류는 저장을 막지 않고
 * syslog에 남긴다. Package Loader와 Update Set Commit은 워크플로우를 시작하지 않는다. 레코드를 지우면 그 레코드의 진행 중인 실행을 취소한다.
 */
@Component
class WorkflowTrigger implements RecordWriteListener {

  private final WorkflowCache cache;
  private final ObjectProvider<WorkflowRuns> runs;
  private final ObjectProvider<ScriptConditions> conditions;
  private final TenantJdbc tenantJdbc;

  WorkflowTrigger(
      WorkflowCache cache,
      ObjectProvider<WorkflowRuns> runs,
      ObjectProvider<ScriptConditions> conditions,
      TenantJdbc tenantJdbc) {
    this.cache = cache;
    this.runs = runs;
    this.conditions = conditions;
    this.tenantJdbc = tenantJdbc;
  }

  @Override
  public void afterWrite(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current) {
    if (ctx.packageApply()
        || DryRun.active() // 모의 실행 중에는 다른 워크플로우를 시작하지 않는다 (P-13 §14.2)
        || ctx.captureMode() == CaptureMode.NONE
        || table.name().startsWith(WorkflowService.WORKFLOW)) {
      return;
    }
    if (operation == Operation.DELETE) {
      if (previous != null) {
        runs.getObject()
            .cancelActive(RecordContext.system(ctx.tenant(), ctx.actor()), null, previous.sysId());
      }
      return;
    }
    if (current == null || (operation != Operation.CREATE && operation != Operation.WRITE)) {
      return;
    }
    boolean insert = operation == Operation.CREATE;
    boolean integration =
        AuthenticatedUser.current().map(AuthenticatedUser::integration).orElse(false);
    for (Published wf : cache.active(ctx.tenant())) {
      Trigger t = wf.program().trigger();
      if (!t.onRecord()
          || !(insert ? t.onInsert() : t.onUpdate())
          || !WorkflowService.appliesTo(t, table)
          || ("ui".equals(t.source()) && integration)
          || ("api".equals(t.source()) && !integration)
          || (!t.roles().isEmpty() && t.roles().stream().noneMatch(ctx::hasRole))) {
        continue;
      }
      try {
        // 오류는 저장을 막지 않는다: savepoint로 이 워크플로우의 변경만 되돌린다
        tenantJdbc.inSavepoint(
            ctx.tenant(),
            j -> {
              if (fires(ctx, table, wf, insert, previous, current)) {
                runs.getObject()
                    .start(
                        ctx.tenant(),
                        new WorkflowRuns.Start(
                            wf,
                            t.type(),
                            table,
                            current,
                            previous,
                            null,
                            ctx.userSysId(),
                            ctx.actor()));
              }
              return null;
            });
      } catch (RuntimeException e) {
        runs.getObject()
            .error(
                ctx.tenant(),
                ctx.actor(),
                wf,
                "Workflow trigger could not be checked: " + WorkflowEngine.describe(e));
      }
    }
  }

  private boolean fires(
      RecordContext ctx,
      TableMeta table,
      Published wf,
      boolean insert,
      RecordData previous,
      RecordData current) {
    Trigger t = wf.program().trigger();
    if (!matches(ctx, table, wf, current)) {
      return false;
    }
    if (insert) {
      return true;
    }
    return switch (t.frequency()) {
      case "every" -> true;
      case "on_change" ->
          t.changeFields().stream()
              .anyMatch(f -> previous == null || !same(previous.get(f), current.get(f)));
      case "first_only" ->
          !runs.getObject()
              .exists(
                  RecordContext.system(ctx.tenant(), ctx.actor()),
                  wf.sysId(),
                  current.sysId(),
                  null);
      default -> previous == null || !matches(ctx, table, wf, previous);
    };
  }

  private boolean matches(RecordContext ctx, TableMeta table, Published wf, RecordData record) {
    return conditions
        .getObject()
        .matches(ctx, table, wf.program().trigger().condition(), record, "Workflow " + wf.name());
  }

  private static boolean same(Object a, Object b) {
    return a == null || b == null ? a == b : RecordMatcher.same(a, b);
  }
}
