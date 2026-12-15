package com.vulnops.platform.workflow;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.DryRun;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordValidator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 진행 중인 실행이 있는 레코드 (P-13 §5·§14.3). 정의의 {@code protected_fields}는 워크플로우만 바꿀 수 있다 (409). 레코드를 저장하면
 * {@code complete_when}에 맞는 작업을 완료하고 조건을 기다리는 wait를 깨우며, 지우면 진행 중인 실행을 취소한다.
 */
@Component
class WorkflowProtectHook implements SchemaWriteHook {

  private record Running(UUID version, String definition) {}

  private final WorkflowCache cache;
  private final ObjectProvider<WorkflowTasks> tasks;
  private final ObjectProvider<WorkflowRuns> runs;
  private final ObjectProvider<WorkflowEngine> engine;
  private final ObjectProvider<RecordService> records;

  WorkflowProtectHook(
      WorkflowCache cache,
      ObjectProvider<WorkflowTasks> tasks,
      ObjectProvider<WorkflowRuns> runs,
      ObjectProvider<WorkflowEngine> engine,
      ObjectProvider<RecordService> records) {
    this.engine = engine;
    this.records = records;
    this.cache = cache;
    this.tasks = tasks;
    this.runs = runs;
  }

  @Override
  public boolean supports(String table) {
    return !table.startsWith("sys_workflow") && !table.startsWith("sys_approval");
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() != Operation.WRITE
        || e.previous() == null
        || e.current() == null
        || WorkflowEngine.workflowWriting()
        || DryRun.active()) {
      return;
    }
    // 실제 실행 시험은 버전 없이 시험한 정의를 실행 기록에 둔다 (§14.14). 둘 다 없는 실행(시험의 사용자 정의 액션 자식)은 부모 실행이 지킨다
    List<Running> runs =
        e.jdbc()
            .sql(
                """
                SELECT DISTINCT "version", "definition"::text AS "definition"
                  FROM "sys_workflow_run"
                 WHERE "document" = ? AND "status" IN ('running', 'waiting')
                   AND ("version" IS NOT NULL OR "definition" IS NOT NULL)
                """)
            .param(e.previous().sysId())
            .query((rs, i) ->
                new Running(rs.getObject("version", UUID.class), rs.getString("definition")))
            .list();
    List<String> locked = new ArrayList<>();
    for (Running run : runs) {
      Program program =
          run.definition() != null
              ? WorkflowCompiler.load(WorkflowService.parse(run.definition()))
              : cache.program(e.ctx().tenant(), run.version());
      for (String f : program.protectedFields()) {
        if (!locked.contains(f) && changed(e.previous(), e.current(), f)) {
          locked.add(f);
        }
      }
    }
    if (!locked.isEmpty()) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "WORKFLOW_PROTECTED",
          Msg.of("server.workflow.protected"),
          locked.stream()
              .map(f -> new FieldError(f, Msg.of("server.workflow.protectedField")))
              .toList());
    }
  }

  @Override
  public void afterSave(Event e) {
    if (DryRun.active()) {
      return;
    }
    RecordContext system = RecordContext.system(e.ctx().tenant(), e.ctx().actor());
    if (e.operation() == Operation.DELETE) {
      if (e.previous() != null && active(e, e.previous().sysId())) {
        runs.getObject().cancelActive(system, null, e.previous().sysId());
      }
      if (e.previous() != null) {
        subTasks(system, e, e.previous().sysId());
      }
      return;
    }
    if (e.current() != null) {
      tasks.getObject().completeByCondition(system, e.jdbc(), e.table(), e.current());
      waitingByCondition(system, e);
      subTasks(system, e, e.current().sysId());
    }
  }

  /** 하위 작업 (M8.4d-3b): 이 레코드를 기다리는 실행이 있으면 완료 조건을 다시 본다. 워크플로우가 하는 저장은 보지 않는다 */
  private void subTasks(RecordContext system, Event e, UUID record) {
    if (WorkflowEngine.workflowWriting()) {
      return;
    }
    long waiting =
        e.jdbc()
            .sql(
                """
                SELECT count(*) FROM "sys_workflow_run"
                 WHERE "status" = 'waiting'
                   AND CAST("context" -> 'waiting' -> 'sub_tasks' AS jsonb)
                       @> jsonb_build_array(CAST(? AS text))
                """)
            .param(record.toString())
            .query(Long.class)
            .single();
    if (waiting > 0) {
      engine.getObject().subTaskChanged(system, e.jdbc(), record);
    }
  }

  /** 조건을 기다리는 wait (M8.4d-2): 저장한 뒤의 전체 값으로 본다 */
  private void waitingByCondition(RecordContext system, Event e) {
    long waiting =
        e.jdbc()
            .sql(
                """
                SELECT count(*) FROM "sys_workflow_run"
                 WHERE "document" = ? AND "status" = 'waiting'
                   AND "context" -> 'waiting' ->> 'wait' = 'condition'
                """)
            .param(e.current().sysId())
            .query(Long.class)
            .single();
    if (waiting == 0) {
      return;
    }
    RecordData saved =
        records
            .getObject()
            .get(system, e.table().name(), e.current().sysId(), DisplayMode.FALSE)
            .orElse(null);
    if (saved != null) {
      engine.getObject().wakeByCondition(system, e.jdbc(), e.table(), saved);
    }
  }

  private static boolean active(Event e, UUID document) {
    return e.jdbc()
            .sql(
                """
                SELECT count(*) FROM "sys_workflow_run"
                 WHERE "document" = ? AND "status" IN ('running', 'waiting')
                """)
            .param(document)
            .query(Long.class)
            .single()
        > 0;
  }

  private static boolean changed(RecordData before, RecordData after, String field) {
    return after.has(field) && RecordValidator.differs(before.get(field), after.get(field));
  }
}
