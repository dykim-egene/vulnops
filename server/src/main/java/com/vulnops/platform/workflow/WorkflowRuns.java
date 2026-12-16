package com.vulnops.platform.workflow;

import com.vulnops.common.ApiException;
import com.vulnops.common.DryRun;
import com.vulnops.common.SysIds;
import com.vulnops.platform.approval.ApprovalService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordSnapshots;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/** 실행 만들기·취소 (P-13 §4·§14.1). 호출자의 트랜잭션에서 실행 기록과 첫 작업을 함께 저장하므로, 저장이 롤백되면 실행도 없다 (ADR-011 결정 1). */
@Component
class WorkflowRuns {

  /** 워크플로우끼리 서로 시작하는 깊이 상한 (P-13 §4.3) */
  static final int MAX_DEPTH = 5;

  static final String RUNNING = "running";
  static final String WAITING = "waiting";
  static final String COMPLETED = "completed";
  static final String CANCELLED = "cancelled";
  static final String ERROR = "error";

  /** 외부 호출 중 서버가 꺼져 성공 여부를 알 수 없다 (P-13 §11) */
  static final String NEEDS_CHECK = "needs_check";

  /** 진행 중 */
  static final String ACTIVE_QUERY = "statusINrunning,waiting";

  static boolean isActive(String status) {
    return RUNNING.equals(status) || WAITING.equals(status);
  }

  /**
   * @param table 대상 레코드의 실제 테이블 (대상이 없으면 null)
   * @param startedBy 시작한 사용자 (system이면 null)
   * @param actor 기록에 남길 이름
   * @param event 이벤트 트리거: {@code {name, parm1, parm2}} (context의 {@code trigger.event}). SLA 트리거:
   *     {@code {name, due, percent, breached}} ({@code trigger.sla})
   */
  record Start(
      Published workflow,
      String triggerType,
      TableMeta table,
      RecordData record,
      RecordData previous,
      ObjectNode variables,
      UUID startedBy,
      String actor,
      ObjectNode event) {

    Start(
        Published workflow,
        String triggerType,
        TableMeta table,
        RecordData record,
        RecordData previous,
        ObjectNode variables,
        UUID startedBy,
        String actor) {
      this(workflow, triggerType, table, record, previous, variables, startedBy, actor, null);
    }
  }

  /** 시작하지 않은 이유 */
  enum Skipped {
    RUNNING,
    NO_RUN_USER,
    TOO_DEEP,
    QUEUE_REFUSED
  }

  /** 시작한 실행 또는 시작하지 않은 이유 */
  record Outcome(UUID run, Skipped skipped) {}

  private final RecordService records;
  private final JobQueue queue;
  private final SyslogWriter syslog;
  private final TenantJdbc tenantJdbc;
  private final ObjectProvider<ApprovalService> approvals;
  private final ObjectProvider<WorkflowEngine> engine;

  WorkflowRuns(
      RecordService records,
      JobQueue queue,
      SyslogWriter syslog,
      TenantJdbc tenantJdbc,
      ObjectProvider<ApprovalService> approvals,
      ObjectProvider<WorkflowEngine> engine) {
    this.engine = engine;
    this.tenantJdbc = tenantJdbc;
    this.approvals = approvals;
    this.records = records;
    this.queue = queue;
    this.syslog = syslog;
  }

  /** 호출자의 트랜잭션에 참여한다. 트랜잭션이 없으면 새로 열어 실행 기록과 첫 작업을 함께 커밋한다 */
  Outcome start(TenantKey tenant, Start s) {
    return tenantJdbc.inTenant(tenant, j -> startInTransaction(tenant, s));
  }

  private Outcome startInTransaction(TenantKey tenant, Start s) {
    Published wf = s.workflow();
    Program.Trigger trigger = wf.program().trigger();
    RecordContext system = RecordContext.system(tenant, s.actor());
    UUID runAs = wf.runAs() != null ? wf.runAs() : s.startedBy();
    if (runAs == null) {
      error(
          tenant,
          s.actor(),
          wf,
          "Workflow was not started: set Run as to start it from system changes");
      return new Outcome(null, Skipped.NO_RUN_USER);
    }
    WorkflowEngine.Current parent = WorkflowEngine.current();
    int depth = parent == null ? 0 : parent.depth() + 1;
    if (depth > MAX_DEPTH) {
      error(
          tenant,
          s.actor(),
          wf,
          "Workflow was not started because workflows started each other more than "
              + MAX_DEPTH
              + " times");
      return new Outcome(null, Skipped.TOO_DEEP);
    }
    UUID document = s.record() == null ? null : s.record().sysId();
    if (document != null) {
      switch (trigger.ifRunning()) {
        case "restart" -> cancelActive(system, wf.sysId(), document);
        case "parallel" -> {}
        default -> {
          if (exists(system, wf.sysId(), document, ACTIVE_QUERY)) {
            return new Outcome(null, Skipped.RUNNING);
          }
        }
      }
    }
    UUID id = insert(system, s, runAs, depth, parent == null ? null : parent.run());
    if (!queue.enqueue(system, WorkflowEngine.request(wf.name(), id, 0))) {
      records.delete(system, WorkflowService.RUN, id, null);
      return new Outcome(null, Skipped.QUEUE_REFUSED);
    }
    return new Outcome(id, null);
  }

  /**
   * 실제 실행 시험 (M8.4e-2b): 저장한 초안을 게시하지 않고 실제로 실행한다. 트리거 조건과 이미 실행 중인지는 보지 않는다(수동 시작과 같다). 호출자의
   * 트랜잭션에서 실행 기록과 첫 작업을 등록한다.
   *
   * @param definition 시험할 정의 (실행 기록에 남겨 엔진이 이 정의로 진행한다)
   */
  UUID startLiveTest(RecordContext system, Start s, UUID runAs, UUID tester, String definition) {
    UUID id = insert(system, s, runAs, 0, null, 0, null, null, tester, definition);
    if (!queue.enqueue(system, WorkflowEngine.request(s.workflow().name(), id, 0))) {
      throw new IllegalStateException("The live test run could not be queued");
    }
    return id;
  }

  /** 실제 실행 시험이면 시험하는 사람, 아니면 null */
  UUID liveTester(TenantKey tenant, UUID run) {
    return records
        .get(RecordContext.system(tenant), WorkflowService.RUN, run, DisplayMode.FALSE)
        .map(r -> (UUID) r.get("live_test_by"))
        .orElse(null);
  }

  /** 모의 실행의 실행 기록. 작업을 등록하지 않는다 (엔진이 이어서 진행한다) */
  UUID insertSimulated(RecordContext system, Start s, UUID runAs) {
    return insert(system, s, runAs, 0, null);
  }

  /**
   * 자식 실행 (parallel 갈래·subflow, M8.4d-2b). 부모의 트랜잭션에서 만들고, 모의 실행이 아니면 첫 작업을 등록한다.
   *
   * @param position 시작 위치 (갈래 시작, subflow는 0)
   * @param context 갈래는 부모 context의 복사본, subflow는 null(새로 만든다)
   */
  UUID startChild(
      RecordContext system,
      RecordData parent,
      Start s,
      int position,
      ObjectNode context,
      boolean simulation) {
    int depth = ((Number) parent.get("depth")).intValue() + 1;
    if (depth > MAX_DEPTH) {
      throw new com.vulnops.platform.job.JobFailedException(
          "Workflows started each other more than " + MAX_DEPTH + " times");
    }
    // 실제 실행 시험의 자식도 시험이다. 갈래는 부모와 같은 (시험한) 정의를 실행하고 subflow는 자기 게시 버전을 실행한다
    UUID id =
        insert(
            system,
            s,
            (UUID) parent.get("run_as"),
            depth,
            parent.sysId(),
            position,
            context,
            null,
            (UUID) parent.get("live_test_by"),
            "parallel".equals(s.triggerType()) ? (String) parent.get("definition") : null);
    if (!simulation) {
      queue.enqueueDerived(system, WorkflowEngine.request(s.workflow().name(), id, position));
    }
    return id;
  }

  /**
   * 사용자 정의 액션 호출의 자식 실행 (M8.4d-4a). 부모의 워크플로우·버전·실행 사용자를 그대로 쓰고 {@code action_version}으로 그 액션을 실행한다
   */
  UUID startAction(
      RecordContext system, RecordData parent, Start s, UUID actionVersion, boolean simulation) {
    int depth = ((Number) parent.get("depth")).intValue() + 1;
    if (depth > MAX_DEPTH) {
      throw new com.vulnops.platform.job.JobFailedException(
          "Workflows started each other more than " + MAX_DEPTH + " times");
    }
    UUID id =
        insert(
            system,
            s,
            (UUID) parent.get("run_as"),
            depth,
            parent.sysId(),
            0,
            null,
            actionVersion,
            (UUID) parent.get("live_test_by"),
            null);
    if (!simulation) {
      queue.enqueueDerived(system, WorkflowEngine.request(s.workflow().name(), id, 0));
    }
    return id;
  }

  /** 진행 중인 자식 실행 */
  List<RecordData> activeChildren(RecordContext system, UUID parent) {
    return records
        .query(
            system,
            WorkflowService.RUN,
            EncodedQuery.parse("parent_run=" + parent + "^" + ACTIVE_QUERY),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  private UUID insert(RecordContext system, Start s, UUID runAs, int depth, UUID parentRun) {
    return insert(system, s, runAs, depth, parentRun, 0, null, null, null, null);
  }

  private UUID insert(
      RecordContext system,
      Start s,
      UUID runAs,
      int depth,
      UUID parentRun,
      int position,
      ObjectNode branchContext) {
    return insert(system, s, runAs, depth, parentRun, position, branchContext, null, null, null);
  }

  /** 실행 기록 (실행 시작 시점의 값을 context에 담는다) */
  private UUID insert(
      RecordContext system,
      Start s,
      UUID runAs,
      int depth,
      UUID parentRun,
      int position,
      ObjectNode branchContext,
      UUID actionVersion,
      UUID liveTestBy,
      String definition) {
    Published wf = s.workflow();
    UUID document = s.record() == null ? null : s.record().sysId();
    UUID id = SysIds.newId();
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    ObjectNode context = WorkflowValues.emptyContext();
    ObjectNode triggerNode = (ObjectNode) context.get("trigger");
    if (s.record() != null) {
      triggerNode.set(
          "record",
          WorkflowValues.JSON.valueToTree(RecordSnapshots.snapshot(s.table(), s.record())));
    }
    if (s.previous() != null) {
      triggerNode.set(
          "previous",
          WorkflowValues.JSON.valueToTree(RecordSnapshots.snapshot(s.table(), s.previous())));
    }
    if (s.variables() != null) {
      context.set("variables", s.variables());
    }
    if (s.event() != null) {
      triggerNode.set(Program.SLA.equals(s.triggerType()) ? "sla" : "event", s.event());
    }
    ObjectNode run = (ObjectNode) context.get("run");
    run.put("sys_id", id.toString());
    run.put("started_by", s.startedBy() == null ? null : s.startedBy().toString());
    run.put("started_on", now.toString());
    run.put("table_name", s.table() == null ? null : s.table().name());
    run.put("document", document == null ? null : document.toString());
    if (branchContext != null) {
      context = branchContext;
    }

    Map<String, Object> v = new HashMap<>();
    v.put("sys_id", id);
    v.put("workflow", wf.sysId());
    v.put("version", wf.version());
    v.put("table_name", s.table() == null ? null : s.table().name());
    v.put("document", document);
    v.put("status", RUNNING);
    v.put("position", position);
    v.put("started_by", s.startedBy());
    v.put("run_as", runAs);
    v.put("trigger_type", s.triggerType());
    v.put("depth", depth);
    v.put("parent_run", parentRun);
    v.put("action_version", actionVersion);
    v.put("live_test_by", liveTestBy);
    v.put("definition", definition);
    v.put("context", WorkflowValues.JSON.writeValueAsString(context));
    v.put("started_on", now);
    // 실행 기록과 첫 작업은 한 트랜잭션: 작업이 먼저 커밋되면 실행기가 아직 없는 실행을 보고 지나간다
    records.insert(system, WorkflowService.RUN, v);
    return id;
  }

  /** 레코드에 이 워크플로우의 실행이 조건에 맞게 있는지 */
  boolean exists(RecordContext system, UUID workflow, UUID document, String condition) {
    String q = "workflow=" + workflow + "^document=" + document;
    if (condition != null) {
      q += "^" + condition;
    }
    return records.count(system, WorkflowService.RUN, EncodedQuery.parse(q)) > 0;
  }

  /** 진행 중인 실행을 취소한다. 대기 중인 작업은 실행 상태를 보고 아무것도 하지 않는다 */
  int cancelActive(RecordContext system, UUID workflow, UUID document) {
    String q =
        (workflow == null ? "" : "workflow=" + workflow + "^")
            + "document="
            + document
            + "^parent_runISEMPTY^"
            + ACTIVE_QUERY;
    List<RecordData> active =
        records
            .query(
                system,
                WorkflowService.RUN,
                EncodedQuery.parse(q),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows();
    for (RecordData r : active) {
      cancel(system, r, true);
    }
    return active.size();
  }

  /** 실행을 취소한다: 열린 작업도 취소하고, {@code cancelApproval}이면 기다리던 결재도 취소한다 (결과를 다시 받지 않는다) */
  void cancel(RecordContext system, RecordData run, boolean cancelApproval) {
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    records.update(
        system,
        WorkflowService.RUN,
        run.sysId(),
        Map.of("status", CANCELLED, "ended_on", now),
        null,
        false);
    // 자식 실행(갈래·subflow)도 취소한다. 부모가 기다리던 자식이면 부모에게 알린다
    for (RecordData child : activeChildren(system, run.sysId())) {
      cancel(system, child, true);
    }
    if (run.get("parent_run") != null) {
      engine.getObject().childEnded(system, run.sysId(), CANCELLED, "The run was cancelled");
    }
    for (RecordData t :
        records
            .query(
                system,
                WorkflowService.TASK,
                EncodedQuery.parse("run=" + run.sysId() + "^state=" + WorkflowTasks.OPEN),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows()) {
      records.update(
          system,
          WorkflowService.TASK,
          t.sysId(),
          Map.of("state", WorkflowTasks.CANCELLED),
          null,
          false);
    }
    if (cancelApproval && !DryRun.active()) {
      String request = WorkflowEngine.waiting(run).path("request").asString(null);
      if (request != null) {
        try {
          approvals.getObject().cancel(system, UUID.fromString(request), false);
        } catch (ApiException e) {
          // 이미 끝난 결재
        }
      }
    }
  }

  void error(TenantKey tenant, String actor, Published wf, String message) {
    syslog.write(
        tenant,
        actor,
        List.of(
            new SyslogWriter.Entry(
                SyslogWriter.Level.ERROR,
                WorkflowService.WORKFLOW + ":" + wf.name(),
                WorkflowService.WORKFLOW,
                wf.sysId(),
                message)));
  }
}
