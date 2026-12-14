package com.vulnops.platform.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.workflow.Program.Instruction;
import com.vulnops.platform.workflow.Program.Stage;
import com.vulnops.platform.workflow.Program.Waiting;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.tenant.TenantJdbc;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 업무 화면용 진행 상태 (M8.4c-2): 폼 진행 표시줄, 목록의 현재 단계 컬럼, 폼에 워크플로우 영역을 보일지. 스텝의 입력·출력은 내보내지 않는다 (§13). */
@Component
public class WorkflowProgress {

  /** 목록 한 번에 묻는 최대 건수 */
  static final int MAX_IDS = 200;

  static final String DONE = "done";
  static final String CURRENT = "current";
  static final String PENDING = "pending";

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record StageView(
      String id,
      String label,
      String state,
      /** 지난 단계를 마친 사람 (마지막으로 끝낸 작업의 처리자) */
      @JsonProperty("completed_by") String completedBy,
      /** 지난 단계: 마친 시각, 현재 단계: 들어온 시각 */
      @JsonProperty("completed_on") OffsetDateTime completedOn,
      @JsonProperty("entered_on") OffsetDateTime enteredOn,
      /** 현재 단계의 열린 작업 담당자 (없으면 그룹) */
      String assignee) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Progress(
      UUID run,
      UUID workflow,
      String name,
      String status,
      /** 결재를 기다리는 중이면 결재 문서 (P-23) */
      UUID approval,
      List<StageView> stages) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record HistoryEntry(
      String type,
      String label,
      String outcome,
      String by,
      @JsonProperty("on") OffsetDateTime on) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record RunHistory(
      UUID run,
      String name,
      String status,
      @JsonProperty("started_on") OffsetDateTime startedOn,
      @JsonProperty("ended_on") OffsetDateTime endedOn,
      List<HistoryEntry> entries) {}

  private final RecordService records;
  private final TenantJdbc tenantJdbc;
  private final WorkflowCache cache;
  private final TranslationService translations;

  WorkflowProgress(
      RecordService records,
      TenantJdbc tenantJdbc,
      WorkflowCache cache,
      TranslationService translations) {
    this.records = records;
    this.tenantJdbc = tenantJdbc;
    this.cache = cache;
    this.translations = translations;
  }

  // ---------------------------------------------------------------- 폼

  /** 폼에 워크플로우 영역(진행 표시줄·작업 버튼·기록 탭)을 둘지: 이 테이블에 게시된 워크플로우가 있거나 레코드에 실행이 있으면 */
  public boolean show(RecordContext ctx, TableMeta table, UUID document) {
    for (Published p : cache.active(ctx.tenant())) {
      if (p.program().trigger().table() != null
          && WorkflowService.appliesTo(p.program().trigger(), table)) {
        return true;
      }
    }
    return records.count(
            WorkflowService.system(ctx),
            WorkflowService.RUN,
            EncodedQuery.parse("document=" + document))
        > 0;
  }

  /** 이 테이블에 단계가 있는 게시 워크플로우가 있는지 (목록의 현재 단계 컬럼을 고를 수 있게) */
  public boolean hasStages(RecordContext ctx, TableMeta table) {
    for (Published p : cache.active(ctx.tenant())) {
      if (p.program().trigger().table() != null
          && WorkflowService.appliesTo(p.program().trigger(), table)
          && !stages(p.program()).isEmpty()) {
        return true;
      }
    }
    return false;
  }

  /**
   * 진행 표시줄: 진행 중인 실행(없으면 가장 최근 실행) 중 단계가 있는 것. 호출자가 레코드 읽기 권한을 확인한다.
   *
   * @return 단계가 있는 실행이 없으면 null
   */
  Progress progress(RecordContext ctx, UUID document) {
    RecordContext system = WorkflowService.system(ctx);
    List<RecordData> runs =
        records
            .query(
                system,
                WorkflowService.RUN,
                EncodedQuery.parse(
                    "document=" + document + "^parent_runISEMPTY^ORDERBYDESCstarted_on"),
                50,
                0,
                DisplayMode.FALSE)
            .rows();
    RecordData chosen = null;
    for (RecordData r : runs) {
      if (stages(cache.program(ctx.tenant(), (UUID) r.get("version"))).isEmpty()) {
        continue;
      }
      if (WorkflowRuns.isActive((String) r.get("status"))) {
        chosen = r;
        break;
      }
      if (chosen == null) {
        chosen = r;
      }
    }
    if (chosen == null) {
      return null;
    }
    RecordData run = chosen;
    return tenantJdbc.inTenant(ctx.tenant(), jdbc -> progress(ctx, system, jdbc, run));
  }

  private Progress progress(
      RecordContext ctx, RecordContext system, JdbcClient jdbc, RecordData run) {
    Program program = cache.program(ctx.tenant(), (UUID) run.get("version"));
    List<Stage> stages = stages(program);
    Map<String, String> stageOfStep = stageOfStep(program);
    String status = (String) run.get("status");
    UUID runId = run.sysId();
    // 단계마다 마지막으로 들어온 시각
    Map<String, OffsetDateTime> entered = new HashMap<>();
    List<OffsetDateTime> entries = new ArrayList<>();
    for (RecordData s :
        records
            .query(
                system,
                WorkflowService.STEP_RUN,
                EncodedQuery.parse("run=" + runId + "^step_type=stage^ORDERBYstarted_on"),
                1000,
                0,
                DisplayMode.FALSE)
            .rows()) {
      OffsetDateTime on = (OffsetDateTime) s.get("started_on");
      entered.put((String) s.get("step_id"), on);
      entries.add(on);
    }
    // 단계마다 마지막으로 끝낸 작업, 현재 단계의 열린 작업
    Map<String, RecordData> lastDone = new HashMap<>();
    RecordData open = null;
    for (RecordData t :
        records
            .query(
                system,
                WorkflowService.TASK,
                EncodedQuery.parse("run=" + runId + "^ORDERBYsys_created_on"),
                1000,
                0,
                DisplayMode.FALSE)
            .rows()) {
      String stage = stageOfStep.get((String) t.get("step_id"));
      if (WorkflowTasks.COMPLETED.equals(t.get("state")) && stage != null) {
        lastDone.put(stage, t);
      } else if (WorkflowTasks.OPEN.equals(t.get("state"))) {
        open = t;
      }
    }
    String current = (String) run.get("stage");
    int currentIndex = -1;
    for (int i = 0; i < stages.size(); i++) {
      if (stages.get(i).id().equals(current)) {
        currentIndex = i;
      }
    }
    boolean finished = WorkflowRuns.COMPLETED.equals(status);
    List<StageView> out = new ArrayList<>();
    for (int i = 0; i < stages.size(); i++) {
      Stage s = stages.get(i);
      String label = translations.text(ctx, null, s.label());
      boolean done = i < currentIndex || (finished && i == currentIndex);
      if (done) {
        RecordData task = lastDone.get(s.id());
        OffsetDateTime on =
            task != null
                ? (OffsetDateTime) task.get("completed_on")
                : i == currentIndex
                    ? (OffsetDateTime) run.get("ended_on")
                    : nextEntry(entries, entered.get(s.id()));
        out.add(
            new StageView(
                s.id(),
                label,
                DONE,
                task == null
                    ? null
                    : WorkflowTasks.name(
                        jdbc, "sys_user", "user_name", (UUID) task.get("completed_by")),
                on,
                entered.get(s.id()),
                null));
      } else if (i == currentIndex) {
        String assignee = null;
        if (open != null) {
          assignee =
              open.get("assigned_to") != null
                  ? WorkflowTasks.name(
                      jdbc, "sys_user", "user_name", (UUID) open.get("assigned_to"))
                  : WorkflowTasks.name(
                      jdbc, "sys_user_group", "name", (UUID) open.get("assignment_group"));
        }
        out.add(new StageView(s.id(), label, CURRENT, null, null, entered.get(s.id()), assignee));
      } else {
        out.add(new StageView(s.id(), label, PENDING, null, null, null, null));
      }
    }
    UUID approval = null;
    if (WorkflowRuns.WAITING.equals(status)) {
      String request = WorkflowEngine.waiting(run).path("request").asString(null);
      approval = request == null ? null : UUID.fromString(request);
    }
    UUID workflow = (UUID) run.get("workflow");
    return new Progress(
        runId,
        workflow,
        WorkflowTasks.name(jdbc, WorkflowService.WORKFLOW, "name", workflow),
        status,
        approval,
        out);
  }

  /** 정렬된 단계 진입 시각 중 {@code after} 다음 것 (지난 단계를 마친 시각) */
  private static OffsetDateTime nextEntry(List<OffsetDateTime> entries, OffsetDateTime after) {
    if (after == null) {
      return null;
    }
    for (OffsetDateTime e : entries) {
      if (e.isAfter(after)) {
        return e;
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- 진행 기록 탭

  /** 실행마다 들어간 단계와 끝낸 작업 (누가·결과·언제). 호출자가 레코드 읽기 권한을 확인한다 */
  List<RunHistory> history(RecordContext ctx, UUID document) {
    RecordContext system = WorkflowService.system(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          List<RunHistory> out = new ArrayList<>();
          for (RecordData run :
              records
                  .query(
                      system,
                      WorkflowService.RUN,
                      EncodedQuery.parse(
                          "document=" + document + "^parent_runISEMPTY^ORDERBYDESCstarted_on"),
                      50,
                      0,
                      DisplayMode.FALSE)
                  .rows()) {
            Program program = cache.program(ctx.tenant(), (UUID) run.get("version"));
            Map<String, String> stageLabels = new HashMap<>();
            Map<String, Map<String, String>> outcomeLabels = new HashMap<>();
            for (Instruction i : program.code()) {
              if (i instanceof Stage s) {
                stageLabels.put(s.id(), s.label());
              } else if (i instanceof Program.UserTask u) {
                Map<String, String> m = new HashMap<>();
                u.outcomes().forEach(o -> m.put(o.id(), o.label()));
                outcomeLabels.put(u.id(), m);
              }
            }
            List<Entry> entries = new ArrayList<>();
            for (RecordData s :
                records
                    .query(
                        system,
                        WorkflowService.STEP_RUN,
                        EncodedQuery.parse(
                            "run=" + run.sysId() + "^step_type=stage^ORDERBYstarted_on"),
                        1000,
                        0,
                        DisplayMode.FALSE)
                    .rows()) {
              String id = (String) s.get("step_id");
              entries.add(
                  new Entry(
                      (OffsetDateTime) s.get("started_on"),
                      new HistoryEntry(
                          "stage",
                          translations.text(ctx, null, stageLabels.getOrDefault(id, id)),
                          null,
                          null,
                          (OffsetDateTime) s.get("started_on"))));
            }
            for (RecordData t :
                records
                    .query(
                        system,
                        WorkflowService.TASK,
                        EncodedQuery.parse(
                            "run=" + run.sysId() + "^state!=open^ORDERBYsys_created_on"),
                        1000,
                        0,
                        DisplayMode.FALSE)
                    .rows()) {
              String outcome = (String) t.get("outcome");
              String outcomeLabel =
                  outcome == null
                      ? null
                      : outcomeLabels
                          .getOrDefault((String) t.get("step_id"), Map.of())
                          .getOrDefault(outcome, outcome);
              OffsetDateTime on =
                  t.get("completed_on") != null
                      ? (OffsetDateTime) t.get("completed_on")
                      : (OffsetDateTime) t.get("sys_updated_on");
              entries.add(
                  new Entry(
                      on,
                      new HistoryEntry(
                          WorkflowTasks.COMPLETED.equals(t.get("state")) ? "task" : "cancelled",
                          translations.text(ctx, null, (String) t.get("label")),
                          outcomeLabel == null ? null : translations.text(ctx, null, outcomeLabel),
                          WorkflowTasks.name(
                              jdbc, "sys_user", "user_name", (UUID) t.get("completed_by")),
                          on)));
            }
            entries.sort((a, b) -> a.on().compareTo(b.on()));
            UUID workflow = (UUID) run.get("workflow");
            out.add(
                new RunHistory(
                    run.sysId(),
                    WorkflowTasks.name(jdbc, WorkflowService.WORKFLOW, "name", workflow),
                    (String) run.get("status"),
                    (OffsetDateTime) run.get("started_on"),
                    (OffsetDateTime) run.get("ended_on"),
                    entries.stream().map(Entry::entry).toList()));
          }
          return out;
        });
  }

  private record Entry(OffsetDateTime on, HistoryEntry entry) {}

  // ---------------------------------------------------------------- 목록 컬럼

  /**
   * 목록의 현재 단계: 레코드마다 진행 중인 실행(없으면 가장 최근 실행)의 단계 이름. 사용자가 읽을 수 있는 레코드만 답한다.
   *
   * @return sys_id → 단계 이름 (단계 없는 레코드는 빠진다)
   */
  Map<UUID, String> stageLabels(RecordContext ctx, String tableName, Collection<UUID> ids) {
    Map<UUID, String> out = new LinkedHashMap<>();
    if (ids.isEmpty()) {
      return out;
    }
    TableMeta table = records.table(ctx, tableName);
    List<UUID> limited = ids.stream().distinct().limit(MAX_IDS).toList();
    String in = String.join(",", limited.stream().map(UUID::toString).toList());
    List<UUID> readable =
        records
            .query(
                ctx,
                table.name(),
                EncodedQuery.parse("sys_idIN" + in),
                MAX_IDS,
                0,
                DisplayMode.FALSE)
            .rows()
            .stream()
            .map(RecordData::sysId)
            .toList();
    if (readable.isEmpty()) {
      return out;
    }
    String readableIn = String.join(",", readable.stream().map(UUID::toString).toList());
    Map<UUID, RecordData> chosen = new HashMap<>();
    for (RecordData r :
        records
            .query(
                WorkflowService.system(ctx),
                WorkflowService.RUN,
                EncodedQuery.parse(
                    "documentIN"
                        + readableIn
                        + "^stageISNOTEMPTY^parent_runISEMPTY^ORDERBYDESCstarted_on"),
                5000,
                0,
                DisplayMode.FALSE)
            .rows()) {
      UUID document = (UUID) r.get("document");
      RecordData prev = chosen.get(document);
      if (prev == null
          || (!WorkflowRuns.isActive((String) prev.get("status"))
              && WorkflowRuns.isActive((String) r.get("status")))) {
        chosen.put(document, r);
      }
    }
    for (UUID id : readable) {
      RecordData run = chosen.get(id);
      if (run == null) {
        continue;
      }
      String stage = (String) run.get("stage");
      Program program = cache.program(ctx.tenant(), (UUID) run.get("version"));
      stages(program).stream()
          .filter(s -> s.id().equals(stage))
          .findFirst()
          .ifPresent(s -> out.put(id, translations.text(ctx, null, s.label())));
    }
    return out;
  }

  // ---------------------------------------------------------------- 도움

  static List<Stage> stages(Program program) {
    return program.code().stream().filter(Stage.class::isInstance).map(Stage.class::cast).toList();
  }

  /** 스텝 id → 그 스텝이 든 단계 id (명령은 단계 순서대로 펼쳐져 있다) */
  static Map<String, String> stageOfStep(Program program) {
    Map<String, String> out = new HashMap<>();
    String stage = null;
    for (Instruction i : program.code()) {
      if (i instanceof Stage s) {
        stage = s.id();
      } else if (i instanceof Waiting w && stage != null) {
        out.put(w.id(), stage);
      }
    }
    return out;
  }
}
