package com.vulnops.platform.workflow;

import com.vulnops.common.ApiException;
import com.vulnops.common.MailRedirect;
import com.vulnops.common.Msg;
import com.vulnops.platform.approval.ApprovalService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobFailedException;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.job.JobUserResolver;
import com.vulnops.platform.notification.NotificationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordSnapshots;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.script.ScriptException;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.sla.WorkCalendars;
import com.vulnops.platform.workflow.Program.Action;
import com.vulnops.platform.workflow.Program.ActionEnd;
import com.vulnops.platform.workflow.Program.Approval;
import com.vulnops.platform.workflow.Program.Branch;
import com.vulnops.platform.workflow.Program.BranchEnd;
import com.vulnops.platform.workflow.Program.CallAction;
import com.vulnops.platform.workflow.Program.Comparison;
import com.vulnops.platform.workflow.Program.End;
import com.vulnops.platform.workflow.Program.ForEach;
import com.vulnops.platform.workflow.Program.GoTo;
import com.vulnops.platform.workflow.Program.If;
import com.vulnops.platform.workflow.Program.Instruction;
import com.vulnops.platform.workflow.Program.Jump;
import com.vulnops.platform.workflow.Program.Loop;
import com.vulnops.platform.workflow.Program.Outcome;
import com.vulnops.platform.workflow.Program.Parallel;
import com.vulnops.platform.workflow.Program.Stage;
import com.vulnops.platform.workflow.Program.SubTasks;
import com.vulnops.platform.workflow.Program.Subflow;
import com.vulnops.platform.workflow.Program.TryEnd;
import com.vulnops.platform.workflow.Program.TryStart;
import com.vulnops.platform.workflow.Program.UntilCheck;
import com.vulnops.platform.workflow.Program.UntilStart;
import com.vulnops.platform.workflow.Program.UserTask;
import com.vulnops.platform.workflow.Program.Wait;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 워크플로우 실행기 (P-13 §14.1, ADR-011 결정 3). 작업 하나가 액션 스텝 하나를 실행한다: 스텝 실행, 스텝 기록, 실행 위치, 다음 작업 등록이 한
 * 트랜잭션이므로 서버가 꺼져도 레코드 변경이 중복되거나 빠지지 않는다. 흐름 제어(단계·if·종료)는 같은 트랜잭션에서 이어서 처리한다.
 *
 * <p>스텝이 실패하면 savepoint로 그 스텝의 변경만 되돌리고 실행을 {@code error}로 멈춘다.
 */
@Component
class WorkflowEngine implements JobHandler {

  static final String TYPE = "workflow.step";

  /** 실행 하나의 스텝 상한 (P-13 §8) */
  static final int MAX_STEPS = 2000;

  /** 스텝 기록의 입력·출력 상한 (P-13 §11) */
  static final int MAX_VALUE = 64 * 1024;

  /** 오류 컬럼 길이 */
  static final int MAX_ERROR = 4000;

  /** 지금 스텝을 실행 중인 실행. 그 스텝의 저장이 다른 워크플로우를 시작하면 깊이를 잇는다 */
  record Current(UUID run, int depth) {}

  private static final ThreadLocal<Current> CURRENT = new ThreadLocal<>();
  private static final Logger log = LoggerFactory.getLogger(WorkflowEngine.class);

  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final WorkflowCache cache;
  private final WorkflowActions actions;
  private final ScriptConditions conditions;
  private final JobUserResolver users;
  private final JobQueue queue;
  private final SyslogWriter syslog;
  private final WorkflowAssignment assignment;
  private final ObjectProvider<ApprovalService> approvals;
  private final WorkflowOutbound outbound;
  private final ObjectProvider<NotificationService> notifications;
  private final ObjectProvider<WorkflowRuns> runs;
  private final WorkCalendars calendars;

  /** 처리하지 못한 오류 알림 (baseline 호출형 알림) */
  static final String ERROR_NOTIFICATION = "workflow.run.error";

  WorkflowEngine(
      TenantJdbc tenantJdbc,
      RecordService records,
      WorkflowCache cache,
      WorkflowActions actions,
      ScriptConditions conditions,
      JobUserResolver users,
      JobQueue queue,
      SyslogWriter syslog,
      WorkflowAssignment assignment,
      ObjectProvider<ApprovalService> approvals,
      WorkflowOutbound outbound,
      ObjectProvider<NotificationService> notifications,
      ObjectProvider<WorkflowRuns> runs,
      WorkCalendars calendars) {
    this.calendars = calendars;
    this.runs = runs;
    this.outbound = outbound;
    this.notifications = notifications;
    this.assignment = assignment;
    this.approvals = approvals;
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.cache = cache;
    this.actions = actions;
    this.conditions = conditions;
    this.users = users;
    this.queue = queue;
    this.syslog = syslog;
  }

  static Current current() {
    return CURRENT.get();
  }

  private static final ThreadLocal<Boolean> WORKFLOW_WRITE = new ThreadLocal<>();

  /** 워크플로우가 하는 저장 (보호 필드를 바꿀 수 있다, P-13 §5) */
  static <T> T asWorkflow(java.util.function.Supplier<T> work) {
    Boolean before = WORKFLOW_WRITE.get();
    WORKFLOW_WRITE.set(Boolean.TRUE);
    try {
      return work.get();
    } finally {
      if (before == null) {
        WORKFLOW_WRITE.remove();
      } else {
        WORKFLOW_WRITE.set(before);
      }
    }
  }

  /** 지금 저장이 워크플로우가 하는 저장인지 */
  static boolean workflowWriting() {
    return Boolean.TRUE.equals(WORKFLOW_WRITE.get()) || CURRENT.get() != null;
  }

  /** 실행 기록을 잠그고 읽는다 */
  RecordData lock(RecordContext system, UUID runId) {
    tenantJdbc.inTenant(
        system.tenant(),
        jdbc ->
            jdbc.sql("SELECT 1 FROM \"sys_workflow_run\" WHERE \"sys_id\" = ? FOR UPDATE")
                .param(runId)
                .query()
                .listOfRows());
    return records.get(system, WorkflowService.RUN, runId, DisplayMode.FALSE).orElse(null);
  }

  /** 실행이 지금 이 스텝에서 기다리는지 (잠근 실행 기록) */
  static boolean waitingAt(RecordData run, String stepId) {
    if (run == null || !WorkflowRuns.WAITING.equals(run.get("status"))) {
      return false;
    }
    JsonNode c = WorkflowService.parse((String) run.get("context"));
    return c != null && stepId.equals(c.path("waiting").path("step").asString(null));
  }

  /** 기다리는 값 (작업·결재 문서 sys_id) */
  static JsonNode waiting(RecordData run) {
    JsonNode c = WorkflowService.parse((String) run.get("context"));
    return c == null ? WorkflowValues.JSON.missingNode() : c.path("waiting");
  }

  Program program(RecordContext system, RecordData run) {
    // 사용자 정의 액션의 자식 실행은 그 액션 버전 (M8.4d-4a)
    if (run.get("action_version") instanceof UUID action) {
      return cache.action(system.tenant(), action).program();
    }
    return cache.program(system.tenant(), run);
  }

  /**
   * 기다리던 스텝을 마치고 다음 스텝 작업을 등록한다 (호출자의 트랜잭션, ADR-011 결정 2). 결과 값 저장이 실패하면 예외를 그대로 던져 호출자의 변경도 되돌린다.
   *
   * @param run {@link #lock}으로 잠근 실행 ({@link #waitingAt} 확인 후)
   * @param extra 결과 값 외에 저장할 값 (예: {@code assigned_to})
   * @param next 다음 작업 담당자로 고른 사용자·그룹 (manual), 없으면 null
   */
  void resume(
      RecordContext system,
      RecordData run,
      String stepId,
      String type,
      ObjectNode outputs,
      JsonNode values,
      Map<String, Object> extra,
      int target,
      WorkflowAssignment.Assigned next) {
    Execution e = new Execution(system, run);
    e.complete(stepId, type, outputs, values, extra, target, next);
    if (e.failed) {
      return;
    }
    e.save(Map.of("status", WorkflowRuns.RUNNING));
    queue.enqueue(system, request(e.workflowName(), run.sysId(), e.position));
  }

  static JobRequest request(String workflow, UUID run, int position) {
    return request(workflow, run, position, null);
  }

  /**
   * @param runAt 재시도처럼 나중에 실행할 시각 (null이면 바로)
   */
  static JobRequest request(String workflow, UUID run, int position, OffsetDateTime runAt) {
    return new JobRequest(
        TYPE,
        "Workflow " + workflow,
        "{\"run\":\"" + run + "\",\"position\":" + position + "}",
        runAt,
        JobRequest.DEFAULT_PRIORITY,
        group(run));
  }

  /** 실행 하나의 작업은 등록한 순서대로 하나씩 (스텝·REST 호출) */
  static String group(UUID run) {
    return "workflow:" + run;
  }

  @Override
  public String type() {
    return TYPE;
  }

  @Override
  public Mode mode() {
    return Mode.TRANSACTIONAL;
  }

  @Override
  public Duration timeout() {
    // 스크립트 스텝은 최대 60초 (P-13 §7.1)
    return Duration.ofSeconds(90);
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    JsonNode payload = WorkflowService.parse(job.payload());
    UUID runId = UUID.fromString(payload.path("run").asString());
    int position = payload.path("position").asInt();
    TenantKey tenant = ctx.tenant();
    RecordContext system = RecordContext.system(tenant, job.actor());
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          jdbc.sql("SELECT 1 FROM \"sys_workflow_run\" WHERE \"sys_id\" = ? FOR UPDATE")
              .param(runId)
              .query()
              .listOfRows();
          RecordData run =
              records.get(system, WorkflowService.RUN, runId, DisplayMode.FALSE).orElse(null);
          if (run == null
              || !WorkflowRuns.RUNNING.equals(run.get("status"))
              || ((Number) run.get("position")).intValue() != position) {
            return null; // 취소했거나 이미 처리한 작업
          }
          advanceOrFail(system, run);
          return null;
        });
  }

  /**
   * REST 호출 작업의 결과를 받아 이어 간다 (호출자의 트랜잭션). 실행이 그 스텝에서 기다리지 않으면(취소 등) 아무것도 하지 않는다.
   *
   * @param error 호출 실패 (성공이면 null)
   */
  void afterRest(
      RecordContext system, UUID runId, String stepId, ObjectNode outputs, RuntimeException error) {
    RecordData run = lock(system, runId);
    if (!waitingAt(run, stepId) || !"rest".equals(waiting(run).path("external").asString(null))) {
      return;
    }
    Program program = cache.program(system.tenant(), run);
    int position = ((Number) run.get("position")).intValue();
    if (position >= program.code().size()
        || !(program.code().get(position) instanceof Action a)
        || !stepId.equals(a.id())) {
      return;
    }
    JsonNode inputs = waiting(run).path("inputs");
    try {
      tenantJdbc.inSavepoint(
          system.tenant(),
          j -> {
            new Execution(system, run).external(a, inputs, outputs, error);
            return null;
          });
    } catch (RuntimeException e) {
      log.warn("Workflow run {} failed after a REST call: {}", runId, e.getClass().getSimpleName());
      tenantJdbc.inSavepoint(
          system.tenant(),
          j -> {
            new Execution(system, run).fail(stepId, "action", "rest", inputs, e);
            return null;
          });
    }
  }

  // ---------------------------------------------------------------- 하위 작업 (M8.4d-3b)

  /** 하위 작업 레코드를 저장·삭제했을 때: 그 레코드를 기다리는 실행이 끝났는지 본다 (호출자의 트랜잭션) */
  void subTaskChanged(RecordContext system, JdbcClient jdbc, UUID record) {
    List<UUID> waitingRuns =
        jdbc.sql(
                """
                SELECT "sys_id" FROM "sys_workflow_run"
                 WHERE "status" = 'waiting'
                   AND CAST("context" -> 'waiting' -> 'sub_tasks' AS jsonb)
                       @> jsonb_build_array(CAST(:id AS text))
                 ORDER BY "started_on"
                """)
            .param("id", record.toString())
            .query(UUID.class)
            .list();
    for (UUID runId : waitingRuns) {
      RecordData run = lock(system, runId);
      if (run == null || !WorkflowRuns.WAITING.equals(run.get("status"))) {
        continue;
      }
      Program program = program(system, run);
      int position = ((Number) run.get("position")).intValue();
      JsonNode w = waiting(run);
      if (position >= program.code().size()
          || !(program.code().get(position) instanceof SubTasks st)
          || !st.id().equals(w.path("step").asString(null))) {
        continue;
      }
      List<UUID> ids = new ArrayList<>();
      w.path("sub_tasks").forEach(n -> ids.add(UUID.fromString(n.asString())));
      int[] counted = subTasksDone(system, st, ids);
      if (subTasksFinished(st, counted[0], counted[1])) {
        resume(
            system,
            run,
            st.id(),
            "sub_tasks",
            subTaskOutputs(ids, counted[0]),
            null,
            Map.of(),
            Program.NEXT,
            null);
      }
    }
  }

  /**
   * 완료 조건에 맞는 하위 작업 수와 남아 있는 수 (system 권한). 지운 레코드는 기다리지 않는다
   *
   * @return {완료, 남아 있는 레코드}
   */
  private int[] subTasksDone(RecordContext system, SubTasks st, List<UUID> ids) {
    int done = 0;
    int existing = 0;
    for (UUID id : ids) {
      RecordData r = records.get(system, st.table(), id, DisplayMode.FALSE).orElse(null);
      if (r == null) {
        continue;
      }
      existing++;
      TableMeta table = records.table(system, r.table());
      if (conditions.matches(
          system, table, st.completeWhen(), r, "Workflow sub tasks " + st.id())) {
        done++;
      }
    }
    return new int[] {done, existing};
  }

  private static boolean subTasksFinished(SubTasks st, int done, int existing) {
    return "any".equals(st.mode()) ? done > 0 || existing == 0 : done >= existing;
  }

  private static ObjectNode subTaskOutputs(List<UUID> ids, int done) {
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    ArrayNode list = out.putArray("sys_ids");
    ids.forEach(i -> list.add(i.toString()));
    out.put("completed", done);
    return out;
  }

  // ---------------------------------------------------------------- 자식 실행 (M8.4d-2b)

  /** 자식 실행(갈래·subflow)이 끝났다: 부모가 그 자식을 기다리면 이어 간다 (호출자의 트랜잭션) */
  void childEnded(RecordContext system, UUID childId, String status, String error) {
    RecordData child =
        records.get(system, WorkflowService.RUN, childId, DisplayMode.FALSE).orElse(null);
    if (child == null || child.get("parent_run") == null) {
      return;
    }
    RecordData parent = lock(system, (UUID) child.get("parent_run"));
    if (parent == null || !WorkflowRuns.WAITING.equals(parent.get("status"))) {
      return;
    }
    JsonNode children = waiting(parent).path("children");
    if (!children.has(childId.toString())) {
      return;
    }
    new Execution(system, parent)
        .joinChild(child, children.path(childId.toString()).asInt(), status, error);
  }

  // ---------------------------------------------------------------- wait 깨우기 (M8.4d-2)

  /**
   * 기다리던 wait를 마친다 (호출자의 트랜잭션). 실행이 지금 그 wait의 그 회차({@code key})를 기다리지 않으면(이미 깨웠거나 취소) 아무것도 하지 않는다.
   *
   * @param key 기다리기 시작할 때의 스텝 수 (반복 안의 wait가 앞 회차의 작업으로 깨지 않게). null이면 확인하지 않는다
   */
  void wake(RecordContext system, UUID runId, String stepId, Integer key, boolean timedOut) {
    RecordData run = lock(system, runId);
    if (!waitingAt(run, stepId)) {
      return;
    }
    JsonNode w = waiting(run);
    if (w.path("wait").isMissingNode() || (key != null && w.path("key").asInt(-1) != key)) {
      return;
    }
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    out.put("timed_out", timedOut);
    resume(system, run, stepId, "wait", out, null, Map.of(), Program.NEXT, null);
  }

  /** 레코드를 저장한 뒤: 이 레코드의 조건을 기다리는 실행 중 조건에 맞는 것을 깨운다 */
  void wakeByCondition(RecordContext system, JdbcClient jdbc, TableMeta table, RecordData saved) {
    for (Map.Entry<UUID, String> e :
        waitingRuns(jdbc, saved.sysId(), "condition", null).entrySet()) {
      RecordData run = lock(system, e.getKey());
      if (!waitingAt(run, e.getValue())) {
        continue;
      }
      Program program = program(system, run);
      int position = ((Number) run.get("position")).intValue();
      if (position < program.code().size()
          && program.code().get(position) instanceof Wait w
          && w.id().equals(e.getValue())
          && table.name().equals(run.get("table_name"))
          && conditionMet(system, w, saved)) {
        wake(system, run.sysId(), w.id(), null, false);
      }
    }
  }

  /** 이벤트를 나눌 때: 이 레코드에서 이 이벤트를 기다리는 실행을 깨운다 */
  void wakeByEvent(RecordContext system, JdbcClient jdbc, UUID document, String eventName) {
    for (Map.Entry<UUID, String> e : waitingRuns(jdbc, document, "event", eventName).entrySet()) {
      wake(system, e.getKey(), e.getValue(), null, false);
    }
  }

  /** 레코드에서 wait로 기다리는 실행 → 스텝 id */
  private static Map<UUID, String> waitingRuns(
      JdbcClient jdbc, UUID document, String mode, String event) {
    Map<UUID, String> out = new LinkedHashMap<>();
    jdbc.sql(
            """
            SELECT "sys_id", "context" -> 'waiting' ->> 'step' AS "step" FROM "sys_workflow_run"
             WHERE "document" = :document AND "status" = 'waiting'
               AND "context" -> 'waiting' ->> 'wait' = :mode
               AND (CAST(:event AS varchar) IS NULL OR "context" -> 'waiting' ->> 'event' = :event)
             ORDER BY "started_on"
            """)
        .param("document", document)
        .param("mode", mode)
        .param("event", event)
        .query((rs, i) -> Map.entry(rs.getObject("sys_id", UUID.class), rs.getString("step")))
        .list()
        .forEach(e -> out.put(e.getKey(), e.getValue()));
    return out;
  }

  /** 레코드가 wait 조건에 맞는지 (system 권한, 작업의 complete_when과 같다) */
  boolean conditionMet(RecordContext system, Wait w, RecordData record) {
    if (record == null) {
      return false;
    }
    TableMeta table = records.table(system, record.table());
    return conditions.matches(system, table, w.condition(), record, "Workflow wait " + w.id());
  }

  /** 날짜·시간 필드 값 → UTC 시각 (날짜는 그날 0시) */
  static OffsetDateTime time(Object v) {
    return switch (v) {
      case null -> null;
      case OffsetDateTime t -> t;
      case Instant i -> i.atOffset(ZoneOffset.UTC);
      case LocalDate d -> d.atStartOfDay().atOffset(ZoneOffset.UTC);
      case java.sql.Timestamp t -> t.toInstant().atOffset(ZoneOffset.UTC);
      default -> {
        try {
          yield OffsetDateTime.parse(v.toString());
        } catch (RuntimeException e) {
          yield null;
        }
      }
    };
  }

  /** 다음 액션까지 진행한다. 실패하면 실행을 error로 남긴다 */
  private void advanceOrFail(RecordContext system, RecordData run) {
    TenantKey tenant = system.tenant();
    UUID runId = run.sysId();
    try {
      tenantJdbc.inSavepoint(tenant, j -> new Execution(system, run).advance());
    } catch (RuntimeException e) {
      log.warn("Workflow run {} of {} failed: {}", runId, tenant, e.getClass().getSimpleName());
      try {
        tenantJdbc.inSavepoint(
            tenant,
            j -> {
              new Execution(system, run).fail(null, null, null, null, e);
              return null;
            });
      } catch (RuntimeException again) {
        // 실패 기록도 저장할 수 없으면 상태만 바꿔 실행이 running으로 남지 않게 한다
        Map<String, Object> v = new HashMap<>();
        v.put("status", WorkflowRuns.ERROR);
        v.put("error", "Internal error: " + again.getClass().getSimpleName());
        v.put("ended_on", OffsetDateTime.now(ZoneOffset.UTC));
        records.update(system, WorkflowService.RUN, runId, v, null, false);
      }
    }
  }

  // ---------------------------------------------------------------- 실행 관리 (M8.4e-1)

  /**
   * 실패한 실행을 실패한 위치부터 다시 진행한다 (호출자의 트랜잭션, {@link #lock}으로 잠근 실행). 앞 스텝은 다시 실행하지 않는다. skip이면 실패한 스텝을
   * 건너뛴 것으로 기록하고(출력 없음) 다음 명령부터 진행한다 ({@link #skippable}로 확인한 뒤).
   */
  void reopen(RecordContext system, RecordData run, boolean skip) {
    Execution e = new Execution(system, run);
    e.reopen(skip);
    queue.enqueue(system, request(e.workflowName(), run.sysId(), e.position));
  }

  /**
   * 건너뛸 수 있으면 실패한 위치의 스텝 id. 흐름이 다음 명령으로 그대로 이어지는 스텝(액션·subflow·사용자 정의 액션·wait)만 건너뛸 수 있다. 결과에 따라
   * 갈라지는 작업·결재·if 등은 null
   */
  String skippable(RecordContext system, RecordData run) {
    List<Instruction> code = program(system, run).code();
    int p = ((Number) run.get("position")).intValue();
    if (p < 0 || p >= code.size()) {
      return null;
    }
    return switch (code.get(p)) {
      case Action a -> a.id();
      case Subflow f -> f.id();
      case CallAction c -> c.id();
      case Wait w -> w.id();
      default -> null;
    };
  }

  // ---------------------------------------------------------------- 모의 실행

  /** 모의 실행 하나 (P-13 §10): 초안 프로그램, 모은 스텝 기록, 끝낼 시각 */
  static final class Simulation {
    final Program program;
    final long deadlineNanos;
    final List<ObjectNode> steps = new ArrayList<>();
    boolean timedOut;

    /** 모의 실행하는 초안의 임시 버전 (갈래 자식 실행도 이 프로그램, subflow는 게시 버전) */
    UUID version;

    /** 작업 스텝 id → 고른 결과 (없으면 첫 결과) */
    final Map<String, String> outcomes;

    /** 결재 스텝 id → 결과 (없으면 approved) */
    final Map<String, String> approvals;

    /** 조건·이벤트 wait 스텝 id → {@code met}(기본) 또는 {@code timed_out} */
    final Map<String, String> waits;

    Simulation(
        Program program,
        Duration limit,
        Map<String, String> outcomes,
        Map<String, String> approvals,
        Map<String, String> waits) {
      this.program = program;
      this.deadlineNanos = System.nanoTime() + limit.toNanos();
      this.outcomes = outcomes == null ? Map.of() : Map.copyOf(outcomes);
      this.approvals = approvals == null ? Map.of() : Map.copyOf(approvals);
      this.waits = waits == null ? Map.of() : Map.copyOf(waits);
    }
  }

  private static final ThreadLocal<Simulation> SIMULATION = new ThreadLocal<>();

  /**
   * 모의 실행: 실행 하나를 호출자의 트랜잭션에서 끝까지 이어서 진행한다 (작업을 등록하지 않는다). 모든 스텝은 실행 사용자(시험하는 사람)로 실행하고 {@code
   * run_as_system}은 무시한다. 롤백은 호출자 몫이다.
   */
  void simulate(RecordContext system, UUID runId, Simulation sim) {
    SIMULATION.set(sim);
    try {
      if (sim.version == null) {
        sim.version =
            (UUID)
                records
                    .get(system, WorkflowService.RUN, runId, DisplayMode.FALSE)
                    .orElseThrow()
                    .get("version");
      }
      simulateRun(system, runId, sim);
    } finally {
      SIMULATION.remove();
    }
  }

  /** 실행 하나를 끝까지. 자식 실행(갈래·subflow)을 기다리면 자식을 차례로 끝까지 진행한다 */
  private void simulateRun(RecordContext system, UUID runId, Simulation sim) {
    {
      while (true) {
        RecordData run =
            records.get(system, WorkflowService.RUN, runId, DisplayMode.FALSE).orElseThrow();
        if (WorkflowRuns.WAITING.equals(run.get("status"))
            && waiting(run).path("children").isObject()
            && !waiting(run).path("children").isEmpty()) {
          List<UUID> children = new ArrayList<>();
          waiting(run)
              .path("children")
              .propertyNames()
              .forEach(c -> children.add(UUID.fromString(c)));
          for (UUID child : children) {
            simulateRun(system, child, sim);
          }
          RecordData after =
              records.get(system, WorkflowService.RUN, runId, DisplayMode.FALSE).orElseThrow();
          if (WorkflowRuns.WAITING.equals(after.get("status"))) {
            return; // 자식이 끝나지 않았다 (시간 초과 등)
          }
          continue;
        }
        if (!WorkflowRuns.RUNNING.equals(run.get("status"))) {
          return;
        }
        if (System.nanoTime() > sim.deadlineNanos) {
          sim.timedOut = true;
          new Execution(system, run)
              .fail(
                  null, "limit", null, null, new JobFailedException("The test run took too long"));
          return;
        }
        advanceOrFail(system, run);
      }
    }
  }

  /** 실행 하나를 다음 액션까지 진행한다 */
  private final class Execution {

    private final RecordContext system;
    private final RecordData run;
    private final UUID id;
    private final TenantKey tenant;
    private final ObjectNode context;
    private int position;
    private int stepsRun;
    private String stage;

    /** {@link #complete}가 실행을 실패로 끝냈다 */
    boolean failed;

    Execution(RecordContext system, RecordData run) {
      this.system = system;
      this.run = run;
      this.id = run.sysId();
      this.tenant = system.tenant();
      JsonNode c = WorkflowService.parse((String) run.get("context"));
      this.context = c instanceof ObjectNode o ? o : WorkflowValues.emptyContext();
      this.position = ((Number) run.get("position")).intValue();
      this.stepsRun = ((Number) run.get("steps_run")).intValue();
      this.stage = (String) run.get("stage");
    }

    Void advance() {
      // 실제 실행 시험: 이 트랜잭션이 보내는 메일과 등록하는 작업의 메일은 시험하는 사람에게만 (M8.4e-2b)
      if (run.get("live_test_by") instanceof UUID tester) {
        MailRedirect.bindToTransaction(tester);
      }
      Simulation sim = SIMULATION.get();
      Program program = program();
      List<Instruction> code = program.code();
      while (true) {
        if (position >= code.size()) {
          finish(WorkflowRuns.COMPLETED);
          return null;
        }
        if (stepsRun >= MAX_STEPS) {
          fail(
              null,
              "limit",
              null,
              null,
              new JobFailedException("The run reached " + MAX_STEPS + " steps"));
          return null;
        }
        switch (code.get(position)) {
          case Stage s -> {
            stage = s.id();
            stepRun(s.id(), "stage", null, "completed", null, null, null, null);
            stepsRun++;
            if (s.values() != null) {
              try {
                tenantJdbc.inSavepoint(tenant, j -> writeRecord(s.values(), Map.of()));
              } catch (RuntimeException ex) {
                fail(s.id(), "stage", null, s.values(), ex);
                return null;
              }
            }
            position++;
          }
          case Jump j -> position = j.target();
          case GoTo g -> {
            ObjectNode out = WorkflowValues.JSON.createObjectNode();
            out.put("stage", g.stage());
            stepRun(g.id(), "go_to_stage", null, "completed", null, null, out, null);
            stepsRun++;
            if (!goBack(g.id(), g.target())) {
              return null;
            }
          }
          case UserTask t -> {
            userTask(t);
            return null;
          }
          case SubTasks st -> {
            if (!subTasks(st)) {
              return null;
            }
          }
          case Approval a -> {
            approval(a);
            return null;
          }
          case End e -> {
            stepRun(e.id(), "end", null, "completed", null, null, null, null);
            stepsRun++;
            finish(e.state());
            return null;
          }
          case If f -> {
            ObjectNode out = WorkflowValues.JSON.createObjectNode();
            int target;
            try {
              target = tenantJdbc.inSavepoint(tenant, j -> branch(f, out));
            } catch (RuntimeException ex) {
              if (caught(f.id(), "if", null, null, truncate(describe(ex)))) {
                continueLater();
              } else {
                fail(f.id(), "if", null, null, ex);
              }
              return null;
            }
            stepRun(f.id(), "if", null, "completed", null, null, out, null);
            steps().set(f.id(), out);
            stepsRun++;
            position = target;
          }
          case Action a -> {
            if ("set_variable".equals(a.action())) {
              if (!setVariable(a)) {
                return null;
              }
              continue;
            }
            action(a);
            return null;
          }
          case TryStart t -> {
            ObjectNode handler = tries().addObject();
            handler.put("id", t.id());
            handler.put("catch", t.catchTarget());
            // catch로 가면 try 안에서 시작한 반복을 지운다
            ArrayNode active = handler.putArray("loops");
            loops().propertyNames().forEach(active::add);
            position++;
          }
          case ForEach f -> {
            if (!forEach(f)) {
              return null;
            }
          }
          case Loop l -> position = l.target();
          case UntilStart u -> {
            loops().putObject(u.id()).put("count", 0);
            position++;
          }
          case UntilCheck u -> {
            if (!untilCheck(u)) {
              return null;
            }
          }
          case Wait w -> {
            if (!waitStep(w)) {
              return null;
            }
          }
          case Parallel p -> {
            if (!parallel(p)) {
              return null;
            }
          }
          case BranchEnd b -> {
            // 갈래의 자식 실행이 끝났다 (부모 실행은 이 명령에 오지 않는다)
            finish(WorkflowRuns.COMPLETED);
            return null;
          }
          case Subflow f -> {
            if (!subflow(f)) {
              return null;
            }
          }
          case CallAction ca -> {
            if (!callAction(ca)) {
              return null;
            }
          }
          case ActionEnd ae -> {
            // 사용자 정의 액션의 출력: 부른 쪽이 자식 실행이 끝날 때 받는다
            ObjectNode out;
            try {
              out = (ObjectNode) values().resolve(ae.outputs());
            } catch (RuntimeException ex) {
              fail("outputs", "custom_action", null, null, ex);
              return null;
            }
            context.set("outputs", out);
            position++;
          }
          case TryEnd t -> {
            ArrayNode tries = tries();
            if (!tries.isEmpty()) {
              tries.remove(tries.size() - 1);
            }
            position = t.target();
          }
        }
      }
    }

    /** 변수 설정: 실행 기록만 바꾸므로 같은 트랜잭션에서 이어서 진행한다. 실패하면 false */
    private boolean setVariable(Action a) {
      JsonNode inputs;
      try {
        inputs = tenantJdbc.inSavepoint(tenant, j -> inputs(a));
      } catch (RuntimeException ex) {
        return handleError(a, null, ex);
      }
      ObjectNode vars = (ObjectNode) context.get("variables");
      for (Map.Entry<String, JsonNode> e : inputs.path("values").properties()) {
        vars.set(e.getKey(), e.getValue());
        if (run.get("parent_run") != null) {
          // 갈래가 바꾼 변수만 부모로 합친다
          JsonNode changed = context.get("changed");
          ArrayNode list =
              changed instanceof ArrayNode existing ? existing : context.putArray("changed");
          list.add(e.getKey());
        }
      }
      stepRun(a.id(), "action", a.action(), "completed", null, inputs, null, null);
      stepsRun++;
      position++;
      return true;
    }

    private ArrayNode tries() {
      JsonNode t = context.get("tries");
      return t instanceof ArrayNode a ? a : context.putArray("tries");
    }

    /** 진행 중인 반복: 스텝 id → 상태 ({@code for_each}: items·index, {@code until}: count) */
    private ObjectNode loops() {
      JsonNode l = context.get("loops");
      return l instanceof ObjectNode o ? o : context.putObject("loops");
    }

    /** 반복·wait 스텝의 오류: try가 받으면 catch로 이어 가고, 아니면 실행 실패. 이어 갈 수 있으면 true */
    private boolean flowError(String stepId, String type, RuntimeException ex) {
      if (caught(stepId, type, null, null, truncate(describe(ex)))) {
        return true;
      }
      fail(stepId, type, null, null, ex);
      return false;
    }

    /** {@code for_each} 한 회차. 같은 작업에서 계속 진행하면 true */
    private boolean forEach(ForEach f) {
      ObjectNode loops = loops();
      if (!(loops.get(f.id()) instanceof ObjectNode)) {
        ArrayNode items;
        try {
          items = tenantJdbc.inSavepoint(tenant, j -> items(f));
        } catch (RuntimeException ex) {
          return flowError(f.id(), "for_each", ex);
        }
        ObjectNode st = loops.putObject(f.id());
        st.set("items", items);
        st.put("index", -1);
      }
      ObjectNode st = (ObjectNode) loops.get(f.id());
      ArrayNode items = (ArrayNode) st.get("items");
      int index = st.path("index").asInt() + 1;
      ObjectNode out = WorkflowValues.JSON.createObjectNode();
      if (index >= items.size()) {
        loops.remove(f.id());
        JsonNode last = steps().get(f.id());
        out.set("item", last == null ? WorkflowValues.JSON.nullNode() : last.path("item"));
        out.set("index", last == null ? WorkflowValues.JSON.nullNode() : last.path("index"));
        out.put("count", items.size());
        steps().set(f.id(), out);
        stepRun(f.id(), "for_each", null, "completed", null, null, out, null);
        stepsRun++;
        position = f.end();
        return true;
      }
      st.put("index", index);
      out.set("item", items.get(index));
      out.put("index", index);
      out.put("count", items.size());
      steps().set(f.id(), out);
      position++;
      return true;
    }

    /** 반복할 목록: 배열, 쉼표로 구분한 글자, 값 하나. 비면 빈 목록 */
    private ArrayNode items(ForEach f) {
      JsonNode v = values().resolveText(f.items());
      ArrayNode out = WorkflowValues.JSON.createArrayNode();
      if (v.isArray()) {
        v.forEach(out::add);
      } else if (v.isString()) {
        for (String part : v.asString().split(",")) {
          if (!part.isBlank()) {
            out.add(part.strip());
          }
        }
      } else if (!v.isNull() && !v.isMissingNode()) {
        out.add(v);
      }
      if (out.size() > Program.MAX_ITEMS) {
        throw new JobFailedException(
            "The list has " + out.size() + " items. The limit is " + Program.MAX_ITEMS);
      }
      return out;
    }

    /** {@code until} 본문 끝. 같은 작업에서 계속 진행하면 true */
    private boolean untilCheck(UntilCheck u) {
      ObjectNode loops = loops();
      JsonNode st = loops.get(u.id());
      int count = (st == null ? 0 : st.path("count").asInt()) + 1;
      // 조건은 이번 회차까지의 횟수를 본다
      ObjectNode out = WorkflowValues.JSON.createObjectNode();
      out.put("count", count);
      steps().set(u.id(), out);
      boolean met;
      try {
        met = tenantJdbc.inSavepoint(tenant, j -> matches(u.condition(), values()));
      } catch (RuntimeException ex) {
        loops.remove(u.id());
        return flowError(u.id(), "until", ex);
      }
      if (met) {
        loops.remove(u.id());
        stepRun(u.id(), "until", null, "completed", null, null, out, null);
        stepsRun++;
        position++;
        return true;
      }
      if (count >= Program.MAX_UNTIL) {
        loops.remove(u.id());
        return flowError(
            u.id(),
            "until",
            new JobFailedException(
                "The condition was not met after " + Program.MAX_UNTIL + " rounds"));
      }
      loops.putObject(u.id()).put("count", count);
      position = u.start();
      return true;
    }

    /** {@code wait}: 바로 지나가면 true, 기다리면 실행을 waiting으로 저장하고 깨울 작업을 등록한 뒤 false */
    private boolean waitStep(Wait w) {
      Simulation sim = SIMULATION.get();
      boolean timeoutWait = "condition".equals(w.mode()) || "event".equals(w.mode());
      if (sim != null) {
        // 모의 실행: 시간은 바로 지나가고, 조건·이벤트는 고른 결과(기본: 충족)
        waited(w, timeoutWait && "timed_out".equals(sim.waits.get(w.id())));
        return true;
      }
      OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
      OffsetDateTime wake;
      try {
        wake =
            tenantJdbc.inSavepoint(
                tenant,
                j ->
                    switch (w.mode()) {
                      case "duration" ->
                          calendars.after(
                              tenant,
                              w.calendar(),
                              now,
                              Duration.ofSeconds(w.seconds()),
                              "Workflow " + workflowName());
                      case "field" -> {
                        RecordData r = record();
                        OffsetDateTime at = r == null ? null : time(r.get(w.field()));
                        yield at == null || !at.isAfter(now) ? null : at;
                      }
                      case "condition" ->
                          conditionMet(w, record()) ? null : now.plusSeconds(w.timeoutSeconds());
                      default -> now.plusSeconds(w.timeoutSeconds());
                    });
      } catch (RuntimeException ex) {
        return flowError(w.id(), "wait", ex);
      }
      if (wake == null) {
        waited(w, false);
        return true;
      }
      ObjectNode n = context.putObject("waiting");
      n.put("step", w.id());
      n.put("wait", w.mode());
      if (w.event() != null) {
        n.put("event", w.event());
      }
      n.put("key", stepsRun);
      save(Map.of("status", WorkflowRuns.WAITING));
      queue.enqueueDerived(
          system, WorkflowWake.request(workflowName(), id, w.id(), stepsRun, timeoutWait, wake));
      return false;
    }

    private boolean conditionMet(Wait w, RecordData record) {
      return WorkflowEngine.this.conditionMet(system, w, record);
    }

    /** 실행 중인 프로그램 (모의 실행의 초안이면 초안) */
    private Program program() {
      if (run.get("action_version") instanceof UUID action) {
        return cache.action(tenant, action).program();
      }
      Simulation sim = SIMULATION.get();
      return sim != null && sim.version != null && sim.version.equals(run.get("version"))
          ? sim.program
          : cache.program(tenant, run);
    }

    private TableMeta tableMeta() {
      String table = (String) run.get("table_name");
      return table == null ? null : records.table(system, table);
    }

    /** {@code parallel}: 갈래마다 자식 실행을 만들고 기다린다. 만들지 못하면 스텝 오류 */
    private boolean parallel(Parallel p) {
      boolean simulation = SIMULATION.get() != null;
      ObjectNode children = WorkflowValues.JSON.createObjectNode();
      try {
        tenantJdbc.inSavepoint(
            tenant,
            j -> {
              Published wf =
                  new Published(
                      (UUID) run.get("workflow"),
                      workflowName(),
                      0,
                      null,
                      (UUID) run.get("version"),
                      null);
              RecordData record = record();
              for (int i = 0; i < p.starts().size(); i++) {
                // 갈래는 부모의 값을 이어받고, 부모의 try·반복·기다림은 갖지 않는다
                ObjectNode copy = context.deepCopy();
                copy.putArray("tries");
                copy.putObject("loops");
                copy.putArray("changed");
                copy.remove("waiting");
                UUID child =
                    runs.getObject()
                        .startChild(
                            system,
                            run,
                            new WorkflowRuns.Start(
                                wf,
                                "parallel",
                                tableMeta(),
                                record,
                                null,
                                null,
                                (UUID) run.get("started_by"),
                                system.actor()),
                            p.starts().get(i),
                            copy,
                            simulation);
                children.put(child.toString(), i);
              }
              return null;
            });
      } catch (RuntimeException ex) {
        return flowError(p.id(), "parallel", ex);
      }
      ObjectNode w = context.putObject("waiting");
      w.put("step", p.id());
      w.put("join", "parallel");
      w.set("children", children);
      w.put("completed", 0);
      save(Map.of("status", WorkflowRuns.WAITING));
      return false;
    }

    /** {@code subflow}: 게시한 하위 워크플로우를 자식 실행으로 시작하고 기다린다 */
    private boolean subflow(Subflow f) {
      boolean simulation = SIMULATION.get() != null;
      UUID child;
      try {
        child =
            tenantJdbc.inSavepoint(
                tenant,
                j -> {
                  Published wf =
                      cache.active(tenant).stream()
                          .filter(x ->
                              x.name().equals(f.workflow())
                                  && Program.SUBFLOW.equals(x.program().trigger().type()))
                          .findFirst()
                          .orElseThrow(() ->
                              new JobFailedException(
                                  "The subflow " + f.workflow() + " is not published"));
                  Map<String, Object> in = new LinkedHashMap<>();
                  for (Map.Entry<String, JsonNode> e : values().resolve(f.inputs()).properties()) {
                    in.put(e.getKey(), WorkflowActions.plain(e.getValue()));
                  }
                  ObjectNode vars = WorkflowService.variables(wf.program().variables(), in);
                  String table = wf.program().trigger().table();
                  RecordData record = null;
                  TableMeta meta = null;
                  if (table != null) {
                    record = record();
                    if (record == null) {
                      throw new JobFailedException(
                          "The subflow " + f.workflow() + " needs a record of " + table);
                    }
                    meta = records.table(system, record.table());
                  }
                  return runs.getObject()
                      .startChild(
                          system,
                          run,
                          new WorkflowRuns.Start(
                              wf,
                              Program.SUBFLOW,
                              meta,
                              record,
                              null,
                              vars,
                              (UUID) run.get("started_by"),
                              system.actor()),
                          0,
                          null,
                          simulation);
                });
      } catch (RuntimeException ex) {
        return flowError(f.id(), "subflow", ex);
      }
      ObjectNode w = context.putObject("waiting");
      w.put("step", f.id());
      w.put("join", "subflow");
      w.putObject("children").put(child.toString(), 0);
      save(Map.of("status", WorkflowRuns.WAITING));
      return false;
    }

    /** {@code custom_action}: 고정한 액션 버전을 자식 실행으로 시작하고 기다린다 (M8.4d-4a) */
    private boolean callAction(CallAction ca) {
      boolean simulation = SIMULATION.get() != null;
      UUID child;
      try {
        child =
            tenantJdbc.inSavepoint(
                tenant,
                j -> {
                  WorkflowCache.ActionProgram action =
                      cache
                          .action(tenant, ca.action(), ca.version())
                          .orElseThrow(() ->
                              new JobFailedException(
                                  "The action "
                                      + ca.action()
                                      + " version "
                                      + ca.version()
                                      + " is not published"));
                  Map<String, Object> in = new LinkedHashMap<>();
                  for (Map.Entry<String, JsonNode> e : action.defaults().properties()) {
                    in.put(e.getKey(), WorkflowActions.plain(e.getValue()));
                  }
                  for (Map.Entry<String, JsonNode> e : values().resolve(ca.inputs()).properties()) {
                    Object v = WorkflowActions.plain(e.getValue());
                    if (v != null && !"".equals(v)) {
                      in.put(e.getKey(), v);
                    }
                  }
                  ObjectNode inputs = WorkflowService.variables(action.program().variables(), in);
                  return runs.getObject()
                      .startAction(
                          system,
                          run,
                          new WorkflowRuns.Start(
                              new Published(
                                  (UUID) run.get("workflow"),
                                  workflowName(),
                                  0,
                                  null,
                                  (UUID) run.get("version"),
                                  action.program()),
                              Program.ACTION,
                              null,
                              null,
                              null,
                              inputs,
                              (UUID) run.get("started_by"),
                              system.actor()),
                          action.version(),
                          simulation);
                });
      } catch (RuntimeException ex) {
        return flowError(ca.id(), "custom_action", ex);
      }
      ObjectNode w = context.putObject("waiting");
      w.put("step", ca.id());
      w.put("join", "custom_action");
      w.putObject("children").put(child.toString(), 0);
      save(Map.of("status", WorkflowRuns.WAITING));
      return false;
    }

    /**
     * 기다리던 자식 실행이 끝났다 (호출자가 부모를 잠그고 그 자식을 기다리는지 확인했다). 갈래는 출력·바꾼 변수를 합치고, 모두(any면 하나) 끝나면 이어 간다.
     * 자식이 실패·취소되면 다른 자식을 취소하고 이 스텝의 오류로 처리한다
     */
    void joinChild(RecordData child, int index, String status, String error) {
      Instruction ins = program().code().get(position);
      String stepId =
          switch (ins) {
            case Parallel p -> p.id();
            case CallAction ca -> ca.id();
            default -> ((Subflow) ins).id();
          };
      String type =
          switch (ins) {
            case Parallel p -> "parallel";
            case CallAction ca -> "custom_action";
            default -> "subflow";
          };
      ObjectNode w = (ObjectNode) context.get("waiting");
      ObjectNode children = (ObjectNode) w.get("children");
      children.remove(child.sysId().toString());
      JsonNode childContext = WorkflowService.parse((String) child.get("context"));
      if (!WorkflowRuns.COMPLETED.equals(status)) {
        cancelChildren(children);
        context.remove("waiting");
        RuntimeException ex =
            new JobFailedException(
                (switch (ins) {
                      case Parallel p -> "Branch " + (index + 1);
                      case CallAction ca -> "The action " + ca.action();
                      default -> "The subflow";
                    })
                    + " ended as "
                    + status
                    + (error == null ? "" : ": " + error));
        if (caught(stepId, type, null, null, truncate(describe(ex)))) {
          continueLater();
        } else {
          fail(stepId, type, null, null, ex);
        }
        return;
      }
      ObjectNode out = WorkflowValues.JSON.createObjectNode();
      if (ins instanceof Parallel p) {
        for (String sid : p.stepIds().get(index)) {
          JsonNode v = childContext.path("steps").get(sid);
          if (v != null) {
            steps().set(sid, v);
          }
        }
        ObjectNode vars = (ObjectNode) context.get("variables");
        childContext
            .path("changed")
            .forEach(
                n -> vars.set(n.asString(), childContext.path("variables").path(n.asString())));
        if (!w.has("first")) {
          w.put("first", index);
        }
        int completed = w.path("completed").asInt() + 1;
        w.put("completed", completed);
        if (!"any".equals(p.mode()) && !children.isEmpty()) {
          save(Map.of());
          return;
        }
        cancelChildren(children);
        out.put("first", w.path("first").asInt());
        out.put("completed", completed);
        position = p.end();
      } else if (ins instanceof CallAction) {
        childContext.path("outputs").properties().forEach(e -> out.set(e.getKey(), e.getValue()));
        position++;
      } else {
        Program sub = cache.program(tenant, (UUID) child.get("version"));
        for (String name : sub.trigger().outputs()) {
          out.set(name, childContext.path("variables").path(name));
        }
        position++;
      }
      context.remove("waiting");
      steps().set(stepId, out);
      stepRun(stepId, type, null, "completed", null, null, out, null);
      stepsRun++;
      continueLater();
    }

    /** 남은 자식을 기다리지 않게 저장한 뒤 취소한다 (취소가 부모에게 다시 알리지 않게) */
    private void cancelChildren(ObjectNode children) {
      List<String> rest = new ArrayList<>();
      children.propertyNames().forEach(rest::add);
      children.removeAll();
      save(Map.of());
      for (String c : rest) {
        records
            .get(system, WorkflowService.RUN, UUID.fromString(c), DisplayMode.FALSE)
            .filter(r -> WorkflowRuns.isActive((String) r.get("status")))
            .ifPresent(r -> runs.getObject().cancel(system, r, true));
      }
    }

    /** wait를 마치고 다음으로 */
    private void waited(Wait w, boolean timedOut) {
      ObjectNode out = WorkflowValues.JSON.createObjectNode();
      out.put("timed_out", timedOut);
      steps().set(w.id(), out);
      stepRun(w.id(), "wait", null, "completed", null, null, out, null);
      stepsRun++;
      position++;
    }

    private void action(Action a) {
      final RecordContext user;
      final JsonNode inputs;
      try {
        // 실패해도 바깥 트랜잭션을 rollback-only로 만들지 않도록 savepoint 안에서
        // 스크립트 스텝은 system으로 실행하지 않는다 (권한 상승 API 금지, P-13 §7.1)
        boolean asSystem = a.runAsSystem() && !"script".equals(a.action());
        user = tenantJdbc.inSavepoint(tenant, j -> runUser(asSystem));
        inputs = tenantJdbc.inSavepoint(tenant, j -> inputs(a));
      } catch (RuntimeException ex) {
        if (handleError(a, null, ex)) {
          continueLater();
        }
        return;
      }
      if ("rest".equals(a.action()) && SIMULATION.get() == null) {
        // 외부 호출은 트랜잭션 밖에서 (ADR-011 결정 3): 기다리는 상태로 저장하고 호출 작업을 등록한다
        ObjectNode w = context.putObject("waiting");
        w.put("step", a.id());
        w.put("external", "rest");
        w.set("inputs", inputs);
        w.put("key", id + ":" + a.id() + ":" + stepsRun);
        save(Map.of("status", WorkflowRuns.WAITING));
        queue.enqueueDerived(
            system, outbound.request(tenant, workflowName(), id, a.id(), position, inputs, null));
        return;
      }
      ObjectNode outputs;
      try {
        outputs =
            tenantJdbc.inSavepoint(
                tenant,
                j -> {
                  if ("rest".equals(a.action())) {
                    // 모의 실행: DryRun이 외부 호출을 막고 정해 둔 응답을 준다
                    return outbound.call(user, inputs, id + ":" + a.id());
                  }
                  CURRENT.set(new Current(id, ((Number) run.get("depth")).intValue()));
                  try {
                    return actions.run(
                        user,
                        a.action(),
                        inputs,
                        (String) run.get("table_name"),
                        (UUID) run.get("document"),
                        new WorkflowActions.Step(
                            id,
                            (UUID) run.get("version"),
                            workflowName() + "/" + a.id(),
                            system,
                            record()));
                  } finally {
                    CURRENT.remove();
                  }
                });
      } catch (RuntimeException ex) {
        if (handleError(a, inputs, ex)) {
          continueLater();
        }
        return;
      }
      completed(a, user.actor(), inputs, outputs);
      continueLater();
    }

    /** 액션 스텝을 마쳤다 */
    void completed(Action a, String runUser, JsonNode inputs, ObjectNode outputs) {
      stepRun(a.id(), "action", a.action(), "completed", runUser, inputs, outputs, null);
      steps().set(a.id(), kept(outputs));
      retries().remove(a.id());
      stepsRun++;
      position++;
    }

    /** 위치를 저장하고 다음 스텝 작업을 등록한다 (모의 실행은 호출자가 이어서 진행한다) */
    void continueLater() {
      save(Map.of("status", WorkflowRuns.RUNNING));
      if (SIMULATION.get() == null) {
        queue.enqueueDerived(system, WorkflowEngine.request(workflowName(), id, position));
      }
    }

    private ObjectNode retries() {
      JsonNode r = context.get("retries");
      return r instanceof ObjectNode o ? o : context.putObject("retries");
    }

    /**
     * 액션 스텝의 오류 처리 (P-13 §7.3): 재시도 → 계속 → try → 실행 실패. 계속 진행할 수 있으면 true (위치는 다음 스텝 또는 catch).
     *
     * @return true면 호출자가 {@link #continueLater}로 이어 간다. 재시도는 여기서 등록하고 false
     */
    boolean handleError(Action a, JsonNode inputs, RuntimeException ex) {
      Program.ErrorPolicy policy = a.onError() == null ? Program.ErrorPolicy.DEFAULT : a.onError();
      String error = truncate(describe(ex));
      if (Program.ErrorPolicy.RETRY.equals(policy.mode()) && SIMULATION.get() == null) {
        int attempt = retries().path(a.id()).asInt(1);
        if (attempt < policy.attempts()) {
          retries().put(a.id(), attempt + 1);
          stepRun(a.id(), "action", a.action(), "retrying", null, inputs, null, error);
          OffsetDateTime at =
              OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(policy.intervalSeconds());
          retry(a, inputs, at);
          return false;
        }
      }
      retries().remove(a.id());
      if (Program.ErrorPolicy.CONTINUE.equals(policy.mode())) {
        ObjectNode out = WorkflowValues.JSON.createObjectNode();
        out.put("error", error);
        stepRun(a.id(), "action", a.action(), "error", null, inputs, out, error);
        steps().set(a.id(), out);
        stepsRun++;
        position++;
        return true;
      }
      if (caught(a.id(), "action", a.action(), inputs, error)) {
        return true;
      }
      fail(a.id(), "action", a.action(), inputs, ex);
      return false;
    }

    /** 같은 스텝을 나중에 다시 실행한다 */
    private void retry(Action a, JsonNode inputs, OffsetDateTime at) {
      if ("rest".equals(a.action())) {
        ObjectNode w = context.putObject("waiting");
        w.put("step", a.id());
        w.put("external", "rest");
        w.set("inputs", inputs);
        w.put("key", id + ":" + a.id() + ":" + stepsRun);
        save(Map.of("status", WorkflowRuns.WAITING));
        queue.enqueueDerived(
            system, outbound.request(tenant, workflowName(), id, a.id(), position, inputs, at));
        return;
      }
      save(Map.of("status", WorkflowRuns.RUNNING));
      queue.enqueueDerived(system, WorkflowEngine.request(workflowName(), id, position, at));
    }

    /** 처리하지 못한 오류를 가장 안쪽 try가 받는다. 받으면 위치를 catch로 옮기고 true */
    private boolean caught(
        String stepId, String type, String action, JsonNode inputs, String error) {
      ArrayNode tries = tries();
      if (tries.isEmpty()) {
        return false;
      }
      JsonNode handler = tries.remove(tries.size() - 1);
      // try 안에서 시작한 반복은 끝난 것으로 한다
      java.util.Set<String> kept = new java.util.HashSet<>();
      handler.path("loops").forEach(n -> kept.add(n.asString()));
      loops().retain(kept);
      stepRun(stepId, type, action, "error", null, inputs, null, error);
      ObjectNode out = WorkflowValues.JSON.createObjectNode();
      out.put("error", error);
      out.put("failed_step", stepId);
      String tryId = handler.path("id").asString(null);
      if (tryId != null) {
        steps().set(tryId, out);
      }
      stepsRun++;
      position = handler.path("catch").asInt();
      return true;
    }

    /** REST 호출 작업의 결과 (호출자가 실행을 잠그고 이 스텝에서 기다리는지 확인했다) */
    void external(Action a, JsonNode inputs, ObjectNode outputs, RuntimeException error) {
      context.remove("waiting");
      if (error == null) {
        completed(a, users.byId(tenant, (UUID) run.get("run_as")).actor(), inputs, outputs);
        continueLater();
      } else if (handleError(a, inputs, error)) {
        continueLater();
      }
    }

    // -------------------------------------------------------------- 사람 (M8.4c)

    private void userTask(UserTask t) {
      Simulation sim = SIMULATION.get();
      if (sim != null) {
        // 모의 실행: 작업을 만들지 않고 시험하는 사람이 고른 결과로 처리한 것으로 한다
        Outcome o = t.outcome(sim.outcomes.getOrDefault(t.id(), ""));
        if (o == null) {
          o = t.outcomes().getFirst();
        }
        RecordContext tester = runUser(false);
        ObjectNode out = WorkflowValues.JSON.createObjectNode();
        out.put("outcome", o.id());
        out.put("completed_by", tester.userSysId() == null ? null : tester.userSysId().toString());
        out.putNull("comments");
        out.putNull("assigned_to");
        out.putNull("assignment_group");
        Map<String, Object> extra = new HashMap<>();
        if (o.assignToMe() && tester.userSysId() != null) {
          extra.put("assigned_to", tester.userSysId());
        }
        complete(t.id(), "user_task", out, o.values(), extra, o.target(), null);
        if (!failed) {
          save(Map.of());
        }
        return;
      }
      UUID task;
      OffsetDateTime[] due = new OffsetDateTime[1];
      JsonNode[] dueAssignee = new JsonNode[1];
      try {
        task =
            tenantJdbc.inSavepoint(
                tenant,
                j -> {
                  JsonNode next = context.path("next_assignee");
                  WorkflowAssignment.Assigned chosen =
                      next.isObject()
                          ? new WorkflowAssignment.Assigned(
                              uuid(next.path("user")), uuid(next.path("group")))
                          : null;
                  WorkflowAssignment.Assigned a =
                      assignment.task(system, j, assignee(t.assignee()), record(), chosen);
                  Map<String, Object> v = new HashMap<>();
                  v.put("run", id);
                  v.put("workflow", run.get("workflow"));
                  v.put("step_id", t.id());
                  v.put("label", t.label());
                  v.put("table_name", run.get("table_name"));
                  v.put("document", run.get("document"));
                  v.put("state", WorkflowTasks.OPEN);
                  v.put("assigned_to", a.user());
                  v.put("assignment_group", a.group());
                  if (t.due() != null) {
                    due[0] = dueOn(t.due());
                    v.put("due_on", due[0]);
                    if (t.due().assignee() != null) {
                      dueAssignee[0] = assignee(t.due().assignee());
                    }
                  }
                  return records.insert(system, WorkflowService.TASK, v).sysId();
                });
      } catch (RuntimeException ex) {
        fail(t.id(), "user_task", null, t.assignee(), ex);
        return;
      }
      ObjectNode w = context.putObject("waiting");
      w.put("step", t.id());
      w.put("task", task.toString());
      if (dueAssignee[0] != null) {
        w.set("due_assignee", dueAssignee[0]);
      }
      context.remove("next_assignee");
      save(Map.of("status", WorkflowRuns.WAITING));
      if (due[0] != null) {
        queue.enqueueDerived(
            system, WorkflowTaskDue.request(workflowName(), id, task, t.id(), due[0]));
      }
    }

    /** 작업 기한: 만든 뒤 N시간 또는 대상 레코드의 날짜 필드 (비었으면 기한 없음) */
    private OffsetDateTime dueOn(Program.Due d) {
      if (d.afterHours() != null) {
        // DB는 마이크로초까지 저장한다: 작업에 담은 기한과 기한 작업의 값이 같게 초 단위로
        return calendars
            .after(
                tenant,
                d.calendar(),
                OffsetDateTime.now(ZoneOffset.UTC),
                Duration.ofHours(d.afterHours()),
                "Workflow " + workflowName())
            .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
      }
      RecordData r = record();
      return r == null ? null : time(r.get(d.field()));
    }

    /**
     * {@code sub_tasks}: 실행 사용자 권한으로 레코드를 만들고 완료 조건을 기다린다. 만들 때 이미 끝났으면(모의 실행은 항상) 바로 이어 간다
     *
     * @return 이어서 진행하면 true
     */
    private boolean subTasks(SubTasks st) {
      boolean simulation = SIMULATION.get() != null;
      List<UUID> ids = new ArrayList<>();
      try {
        tenantJdbc.inSavepoint(
            tenant,
            j -> {
              RecordContext ctx = runUser(false);
              Object document = run.get("document");
              for (JsonNode v : st.records()) {
                Map<String, Object> m = new LinkedHashMap<>();
                for (Map.Entry<String, JsonNode> e : values().resolve(v).properties()) {
                  m.put(e.getKey(), WorkflowActions.plain(e.getValue()));
                }
                if (st.parentField() != null) {
                  m.put(st.parentField(), document);
                }
                ids.add(records.insert(ctx, st.table(), m).sysId());
              }
              return null;
            });
      } catch (RuntimeException ex) {
        return flowError(st.id(), "sub_tasks", ex);
      }
      int done = simulation ? ids.size() : subTasksDone(system, st, ids)[0];
      if (simulation || subTasksFinished(st, done, ids.size())) {
        complete(
            st.id(), "sub_tasks", subTaskOutputs(ids, done), null, Map.of(), Program.NEXT, null);
        return !failed;
      }
      ObjectNode w = context.putObject("waiting");
      w.put("step", st.id());
      ArrayNode list = w.putArray("sub_tasks");
      ids.forEach(i -> list.add(i.toString()));
      save(Map.of("status", WorkflowRuns.WAITING));
      return false;
    }

    private void approval(Approval a) {
      Simulation sim = SIMULATION.get();
      if (sim != null) {
        String result = sim.approvals.getOrDefault(a.id(), "approved");
        if (!WorkflowCompiler.APPROVAL_RESULTS.contains(result)) {
          result = "approved";
        }
        RecordContext tester = runUser(false);
        ObjectNode out = WorkflowValues.JSON.createObjectNode();
        out.put("result", result);
        out.putNull("request");
        out.put(
            "last_approver",
            "withdrawn".equals(result) || tester.userSysId() == null
                ? null
                : tester.userSysId().toString());
        out.putNull("comments");
        Program.ResultStep r = a.results().get(result);
        complete(
            a.id(),
            "approval",
            out,
            r == null ? null : r.values(),
            Map.of(),
            r == null ? Program.NEXT : r.target(),
            null);
        if (!failed) {
          save(Map.of());
        }
        return;
      }
      UUID request;
      try {
        request =
            tenantJdbc.inSavepoint(
                tenant,
                j -> {
                  UUID template =
                      j.sql(
                              "SELECT \"sys_id\" FROM \"sys_approval_template\" WHERE \"name\" = ?"
                                  + " AND \"active\"")
                          .param(a.template())
                          .query(UUID.class)
                          .optional()
                          .orElseThrow(() ->
                              new JobFailedException(
                                  "The approval template " + a.template() + " does not exist"));
                  Map<Integer, List<UUID>> chosen = new HashMap<>();
                  if (a.chosen() != null) {
                    RecordData record = record();
                    for (Map.Entry<String, JsonNode> e : a.chosen().properties()) {
                      chosen.put(
                          Integer.parseInt(e.getKey()),
                          assignment.approvers(system, j, assignee(e.getValue()), record));
                    }
                  }
                  UUID startedBy = (UUID) run.get("started_by");
                  RecordContext requester =
                      users.byId(tenant, startedBy != null ? startedBy : (UUID) run.get("run_as"));
                  return approvals
                      .getObject()
                      .request(
                          requester,
                          new ApprovalService.NewRequest(
                              template,
                              (String) run.get("table_name"),
                              (UUID) run.get("document"),
                              chosen,
                              WorkflowApprovals.SOURCE,
                              id));
                });
      } catch (RuntimeException ex) {
        fail(a.id(), "approval", null, null, ex);
        return;
      }
      ObjectNode w = context.putObject("waiting");
      w.put("step", a.id());
      w.put("request", request.toString());
      save(Map.of("status", WorkflowRuns.WAITING));
    }

    /**
     * 기다리던 스텝(또는 모의 실행의 작업·결재)을 마친다: 결과 값 저장, 스텝 기록, 다음 위치. 저장은 호출자의 트랜잭션에서 하고 실패하면 예외를 던진다(결정·완료도
     * 저장되지 않게). 되돌아가기 상한을 넘으면 실행을 실패로 끝낸다.
     */
    void complete(
        String stepId,
        String type,
        ObjectNode outputs,
        JsonNode values,
        Map<String, Object> extra,
        int target,
        WorkflowAssignment.Assigned next) {
      // 결과 값에서 이 스텝의 출력을 쓸 수 있게 먼저 담는다
      steps().set(stepId, outputs);
      if (values != null || !extra.isEmpty()) {
        writeRecord(values, extra);
      }
      stepRun(stepId, type, null, "completed", null, null, outputs, null);
      stepsRun++;
      context.remove("waiting");
      if (next != null) {
        ObjectNode n = context.putObject("next_assignee");
        n.put("user", next.user() == null ? null : next.user().toString());
        n.put("group", next.group() == null ? null : next.group().toString());
      }
      if (target == Program.NEXT) {
        position++;
      } else if (!goBack(stepId, target)) {
        failed = true;
      }
    }

    /** 앞 단계로 돌아간다. 상한을 넘으면 실행을 실패로 끝내고 false */
    private boolean goBack(String stepId, int target) {
      int returns = context.path("returns").asInt(0) + 1;
      if (returns > WorkflowCompiler.MAX_RETURNS) {
        fail(
            stepId,
            "limit",
            null,
            null,
            new JobFailedException(
                "The run went back to an earlier stage more than "
                    + WorkflowCompiler.MAX_RETURNS
                    + " times"));
        return false;
      }
      context.put("returns", returns);
      position = target;
      return true;
    }

    /** 워크플로우가 대상 레코드에 저장한다: 실행 사용자 이름으로 system 권한 (모의 실행은 시험하는 사람의 권한) */
    private Void writeRecord(JsonNode values, Map<String, Object> extra) {
      UUID document = (UUID) run.get("document");
      String table = (String) run.get("table_name");
      if (document == null || table == null) {
        throw RecordErrors.badRequest("WORKFLOW_NO_RECORD", Msg.of("server.workflow.noRecord"));
      }
      Map<String, Object> v = new LinkedHashMap<>();
      if (values != null) {
        JsonNode resolved = values().resolve(values);
        for (Map.Entry<String, JsonNode> e : resolved.properties()) {
          v.put(e.getKey(), WorkflowActions.plain(e.getValue()));
        }
      }
      v.putAll(extra);
      RecordContext user = runUser(false);
      RecordContext writer =
          SIMULATION.get() != null ? user : RecordContext.system(tenant, user.actor());
      return asWorkflow(() -> {
        records.update(writer, table, document, v, null, false);
        return null;
      });
    }

    /** 앞 스텝의 출력을 쓰는 담당자 지정({@code value})은 값을 치환한다 */
    private JsonNode assignee(JsonNode spec) {
      return "value".equals(WorkflowCompiler.text(spec.path("type")))
          ? values().resolve(spec)
          : spec;
    }

    private static UUID uuid(JsonNode n) {
      String v = WorkflowCompiler.text(n);
      return v == null ? null : UUID.fromString(v);
    }

    /** 스텝 입력 치환. 조회 query는 조건을 바꾸지 못하게 따로 치환한다 */
    private JsonNode inputs(Action a) {
      WorkflowValues values = values();
      JsonNode resolved = values.resolve(a.inputs());
      JsonNode query = a.inputs().path("query");
      if (resolved instanceof ObjectNode o && query.isString()) {
        String q = values.query(query.asString());
        if (q == null) {
          throw RecordErrors.badRequest(
              "WORKFLOW_EMPTY_QUERY", Msg.of("server.workflow.emptyQuery"));
        }
        o.put("query", q);
      }
      return resolved;
    }

    /** 맞는 첫 가지의 위치 */
    private int branch(If f, ObjectNode out) {
      WorkflowValues values = values();
      for (int i = 0; i < f.branches().size(); i++) {
        Branch b = f.branches().get(i);
        if (matches(b, values)) {
          out.put("branch", i);
          return b.target();
        }
      }
      out.put("branch", "else");
      return f.elseTarget();
    }

    private boolean matches(Branch b, WorkflowValues values) {
      if (b.recordCondition() != null) {
        RecordData record = record();
        if (record == null) {
          return false;
        }
        String condition = values.query(b.recordCondition());
        if (condition == null) {
          return false; // 값이 비어 모든 레코드에 맞는 조건이 되지 않게
        }
        TableMeta table = records.table(system, (String) run.get("table_name"));
        return conditions.matches(
            runUser(false), table, condition, record, "Workflow if " + b.target());
      }
      boolean any = "any".equals(b.match());
      for (Comparison c : b.conditions()) {
        boolean ok =
            compare(values.resolveText(c.value()), c.operator(), values.resolveText(c.compare()));
        if (any && ok) {
          return true;
        }
        if (!any && !ok) {
          return false;
        }
      }
      return !any;
    }

    private RecordContext runUser(boolean asSystem) {
      UUID runAs = (UUID) run.get("run_as");
      if (runAs == null) {
        throw new JobFailedException("The run has no user to run as");
      }
      RecordContext user = users.byId(tenant, runAs);
      // 모의 실행은 시험하는 사람의 권한을 넘지 않는다 (P-13 §10)
      return asSystem && SIMULATION.get() == null
          ? RecordContext.system(tenant, user.actor())
          : user;
    }

    private RecordData record() {
      UUID document = (UUID) run.get("document");
      String table = (String) run.get("table_name");
      if (document == null || table == null) {
        return null;
      }
      // 모의 실행은 시험하는 사람이 읽을 수 있는 필드만 값으로 쓴다 (P-13 §10)
      RecordContext reader = SIMULATION.get() != null ? runUser(false) : system;
      return records.get(reader, table, document, DisplayMode.FALSE).orElse(null);
    }

    private WorkflowValues values() {
      RecordData record = record();
      ObjectNode snapshot =
          record == null
              ? WorkflowValues.JSON.createObjectNode()
              : WorkflowValues.JSON.valueToTree(
                  RecordSnapshots.snapshot(records.table(system, record.table()), record));
      return new WorkflowValues(context, snapshot);
    }

    private ObjectNode steps() {
      return (ObjectNode) context.get("steps");
    }

    private void finish(String status) {
      Map<String, Object> v = new HashMap<>();
      v.put("status", status);
      v.put("ended_on", OffsetDateTime.now(ZoneOffset.UTC));
      save(v);
      notifyParent(status, null);
    }

    /** 자식 실행이 끝나면 기다리는 부모에게 알린다 (같은 트랜잭션) */
    private void notifyParent(String status, String error) {
      if (run.get("parent_run") != null) {
        childEnded(system, id, status, error);
      }
    }

    /** 스텝(또는 실행 전체)의 실패. 스텝의 변경은 이미 되돌렸다 */
    void fail(String stepId, String type, String action, JsonNode inputs, RuntimeException cause) {
      String error = truncate(describe(cause));
      if (stepId != null || type != null) {
        stepRun(stepId == null ? "-" : stepId, type, action, "error", null, inputs, null, error);
      }
      Map<String, Object> v = new HashMap<>();
      v.put("status", WorkflowRuns.ERROR);
      v.put("error", error);
      v.put("ended_on", OffsetDateTime.now(ZoneOffset.UTC));
      save(v);
      boolean child = run.get("parent_run") != null;
      notifyParent(WorkflowRuns.ERROR, error);
      if (SIMULATION.get() != null) {
        return; // 모의 실행은 롤백한다. 별도 트랜잭션인 syslog에도 남기지 않는다
      }
      syslog.write(
          tenant,
          system.actor(),
          List.of(
              new SyslogWriter.Entry(
                  SyslogWriter.Level.ERROR,
                  WorkflowService.WORKFLOW + ":" + workflowName(),
                  WorkflowService.RUN,
                  id,
                  "Workflow run stopped"
                      + (stepId == null ? "" : " at step " + stepId)
                      + ": "
                      + error)));
      if (!child) {
        // 자식 실행의 오류는 부모가 처리하거나 알린다
        notifyAdmins(stepId, error);
      }
    }

    /** 처리하지 못한 오류를 워크플로우 관리자에게 알린다 (P-13 §7.3). 알림이 실패해도 실행 기록은 남긴다 */
    private void notifyAdmins(String stepId, String error) {
      try {
        tenantJdbc.inSavepoint(
            tenant,
            j -> {
              List<UUID> admins =
                  j.sql(
                          """
                          SELECT DISTINCT u."sys_id" FROM "sys_user" u
                            JOIN "sys_user_has_role" h ON h."user" = u."sys_id"
                            JOIN "sys_user_role" r ON r."sys_id" = h."role"
                           WHERE r."name" = ? AND u."active"
                          """)
                      .param(WorkflowService.WORKFLOW_ADMIN)
                      .query(UUID.class)
                      .list();
              if (admins.isEmpty()) {
                return null;
              }
              Map<String, Object> vars = new HashMap<>();
              vars.put("workflow", workflowName());
              vars.put("step", stepId == null ? "" : stepId);
              vars.put("error", error);
              notifications
                  .getObject()
                  .call(
                      system, ERROR_NOTIFICATION, WorkflowService.RUN, id, admins, List.of(), vars);
              return null;
            });
      } catch (RuntimeException e) {
        log.warn(
            "Cannot notify workflow admins about run {} of {}: {}",
            id,
            tenant,
            e.getClass().getSimpleName());
      }
    }

    /** {@link WorkflowEngine#reopen}: 기다리던 값을 지우고 running으로. skip이면 실패한 스텝을 건너뛴 것으로 기록한다 */
    void reopen(boolean skip) {
      context.remove("waiting");
      if (skip) {
        switch (program().code().get(position)) {
          case Action a -> stepRun(a.id(), "action", a.action(), "skipped", null, null, null, null);
          case Subflow f -> stepRun(f.id(), "subflow", null, "skipped", null, null, null, null);
          case CallAction c ->
              stepRun(c.id(), "custom_action", c.action(), "skipped", null, null, null, null);
          case Wait w -> stepRun(w.id(), "wait", null, "skipped", null, null, null, null);
          default -> throw new IllegalStateException("The step cannot be skipped");
        }
        stepsRun++;
        position++;
      }
      Map<String, Object> v = new HashMap<>();
      v.put("status", WorkflowRuns.RUNNING);
      v.put("error", null);
      v.put("ended_on", null);
      save(v);
    }

    void save(Map<String, Object> extra) {
      Map<String, Object> v = new HashMap<>(extra);
      v.put("position", position);
      v.put("steps_run", stepsRun);
      v.put("stage", stage);
      v.put("context", WorkflowValues.JSON.writeValueAsString(context));
      records.update(system, WorkflowService.RUN, id, v, null, false);
    }

    private void stepRun(
        String stepId,
        String type,
        String action,
        String status,
        String runUser,
        JsonNode inputs,
        JsonNode outputs,
        String error) {
      OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
      Map<String, Object> v = new LinkedHashMap<>();
      v.put("run", id);
      v.put("step_id", stepId == null ? "-" : stepId);
      v.put("step_type", type);
      v.put("action", action);
      v.put("status", status);
      v.put("run_user", runUser);
      v.put("inputs", inputs == null ? null : capped(inputs, MAX_VALUE));
      v.put("outputs", outputs == null ? null : capped(outputs, MAX_VALUE));
      v.put("error", error);
      v.put("started_on", now);
      v.put("ended_on", now);
      records.insert(system, WorkflowService.STEP_RUN, v);
      Simulation sim = SIMULATION.get();
      if (sim != null) {
        ObjectNode n = WorkflowValues.JSON.createObjectNode();
        n.put("step_id", stepId == null ? "-" : stepId);
        n.put("step_type", type);
        n.put("action", action);
        n.put("status", status);
        n.set("inputs", inputs == null ? null : WorkflowService.parse(capped(inputs, MAX_VALUE)));
        n.set(
            "outputs", outputs == null ? null : WorkflowService.parse(capped(outputs, MAX_VALUE)));
        n.put("error", error);
        sim.steps.add(n);
      }
    }

    String workflowName() {
      return records
          .get(system, WorkflowService.WORKFLOW, (UUID) run.get("workflow"), DisplayMode.FALSE)
          .map(r -> (String) r.get("name"))
          .orElse(String.valueOf(run.get("workflow")));
    }
  }

  /** 값 비교 (P-13 §14.1 if). 둘 다 숫자면 숫자로, 아니면 문자열로 */
  static boolean compare(JsonNode left, String operator, JsonNode right) {
    String l = WorkflowCompiler.text(left);
    String r = WorkflowCompiler.text(right);
    return switch (operator) {
      case "empty" -> l == null;
      case "not_empty" -> l != null;
      case "contains" -> l != null && r != null && l.contains(r);
      case "=" -> order(l, r) == 0;
      case "!=" -> order(l, r) != 0;
      case ">" -> l != null && r != null && order(l, r) > 0;
      case ">=" -> l != null && r != null && order(l, r) >= 0;
      case "<" -> l != null && r != null && order(l, r) < 0;
      case "<=" -> l != null && r != null && order(l, r) <= 0;
      default -> false;
    };
  }

  private static int order(String l, String r) {
    if (l == null || r == null) {
      return l == r ? 0 : (l == null ? -1 : 1);
    }
    try {
      return new BigDecimal(l).compareTo(new BigDecimal(r));
    } catch (NumberFormatException e) {
      return l.compareTo(r);
    }
  }

  /** 오류 컬럼(4,000자)에 맞게 */
  static String truncate(String error) {
    return error == null || error.length() <= MAX_ERROR
        ? error
        : error.substring(0, MAX_ERROR - 1) + "…";
  }

  /** 실행 기록의 context에 남길 출력. 크기를 넘으면 뒤 스텝에서 쓸 수 없다 */
  static JsonNode kept(ObjectNode outputs) {
    return WorkflowValues.JSON.writeValueAsString(outputs).length() <= MAX_VALUE
        ? outputs
        : WorkflowValues.JSON.createObjectNode().put("truncated", true);
  }

  /** 크기를 넘으면 잘랐다는 표시만 남긴다 */
  static String capped(JsonNode node, int max) {
    String s = WorkflowValues.JSON.writeValueAsString(node);
    return s.length() <= max ? s : "{\"truncated\":true,\"size\":" + s.length() + "}";
  }

  /** 관리자에게 보일 이유. 예상하지 못한 예외의 메시지에는 SQL·레코드 값이 있을 수 있어 종류만 남긴다 */
  static String describe(Throwable e) {
    return switch (e) {
      case JobFailedException f -> f.getMessage();
      case ScriptException s -> s.detail();
      case ApiException a ->
          a.code()
              + ": "
              + a.getMessage()
              + (a.errors() == null || a.errors().isEmpty()
                  ? ""
                  : " ("
                      + a.errors().stream()
                          .map(ApiException.FieldError::field)
                          .collect(Collectors.joining(", "))
                      + ")");
      default -> "Internal error: " + e.getClass().getSimpleName();
    };
  }
}
