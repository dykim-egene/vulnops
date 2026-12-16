package com.vulnops.platform.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.script.ScriptKind;
import com.vulnops.platform.script.ScriptRunner;
import com.vulnops.platform.sla.CalendarUser;
import com.vulnops.platform.sla.SlaCatalog;
import com.vulnops.platform.sla.WorkCalendars;
import com.vulnops.platform.workflow.Program.Trigger;
import com.vulnops.platform.workflow.Program.Variable;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.platform.workflow.WorkflowCompiler.Lookup;
import com.vulnops.platform.workflow.WorkflowCompiler.Problem;
import com.vulnops.tenant.TenantJdbc;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 워크플로우 정의·게시·시작 (P-13 §9·§14.1) */
@Service
public class WorkflowService implements CalendarUser {

  public static final String WORKFLOW = "sys_workflow";
  public static final String VERSION = "sys_workflow_version";
  public static final String DRAFT = "sys_workflow_draft";
  public static final String ACTION = "sys_workflow_action";
  public static final String ACTION_VERSION = "sys_workflow_action_version";
  public static final String ACTION_DRAFT = "sys_workflow_action_draft";
  public static final String RUN = "sys_workflow_run";
  public static final String STEP_RUN = "sys_workflow_step_run";
  public static final String TASK = "sys_workflow_task";
  public static final String TEST = "sys_workflow_test";
  public static final String ASSIGNMENT_RULE = "sys_assignment_rule";

  public static final String ADMIN = "admin";
  public static final String WORKFLOW_ADMIN = "workflow_admin";
  static final String SCRIPT_ADMIN = "script_admin";

  /** 초안 정의의 크기 상한 */
  static final int MAX_DEFINITION = 512 * 1024;

  /**
   * @param modCount 초안이 없으면 0, 있으면 저장할 때마다 1씩 는다 (초안 레코드의 sys_mod_count + 1)
   */
  record Draft(JsonNode definition, int modCount) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record VersionInfo(
      @JsonProperty("sys_id") UUID sysId,
      int version,
      String notes,
      @JsonProperty("published_by") String publishedBy,
      @JsonProperty("published_on") OffsetDateTime publishedOn,
      JsonNode definition) {}

  record RunSummary(
      @JsonProperty("sys_id") UUID sysId,
      UUID workflow,
      String name,
      String status,
      String stage,
      @JsonProperty("started_on") OffsetDateTime startedOn) {}

  record Startable(@JsonProperty("sys_id") UUID sysId, String name) {}

  record RecordStatus(
      List<RunSummary> runs,
      List<Startable> manual,
      List<WorkflowTasks.TaskView> tasks,
      WorkflowProgress.Progress progress) {}

  private final RecordService records;
  private final DictionaryService dictionary;
  private final TenantJdbc tenantJdbc;
  private final WorkflowCache cache;
  private final WorkflowRuns runs;
  private final ScriptConditions conditions;
  private final ObjectProvider<ScriptRunner> scriptRunner;
  private final ObjectProvider<WorkflowTestService> tests;
  private final ObjectProvider<SlaCatalog> slas;
  private final ObjectProvider<WorkCalendars> calendars;

  WorkflowService(
      RecordService records,
      DictionaryService dictionary,
      TenantJdbc tenantJdbc,
      WorkflowCache cache,
      WorkflowRuns runs,
      ScriptConditions conditions,
      ObjectProvider<ScriptRunner> scriptRunner,
      ObjectProvider<WorkflowTestService> tests,
      ObjectProvider<SlaCatalog> slas,
      ObjectProvider<WorkCalendars> calendars) {
    this.calendars = calendars;
    this.slas = slas;
    this.scriptRunner = scriptRunner;
    this.tests = tests;
    this.records = records;
    this.dictionary = dictionary;
    this.tenantJdbc = tenantJdbc;
    this.cache = cache;
    this.runs = runs;
    this.conditions = conditions;
  }

  // ---------------------------------------------------------------- 목록·복사·값 (설계 화면, M8.4b)

  /**
   * 목록 한 줄
   *
   * @param status {@code draft}(게시한 버전 없음), {@code published}, {@code inactive}(게시했으나 사용 중지)
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Summary(
      @JsonProperty("sys_id") UUID sysId,
      String name,
      @JsonProperty("table_name") String tableName,
      String description,
      String trigger,
      String status,
      Integer version,
      @JsonProperty("has_draft") boolean hasDraft,
      long running,
      long errors) {}

  /** 워크플로우 목록 (사용자가 읽을 수 있는 것) */
  List<Summary> list(RecordContext ctx) {
    requireRole(ctx, WORKFLOW_ADMIN);
    List<RecordData> workflows =
        records
            .query(
                ctx,
                WORKFLOW,
                EncodedQuery.parse("ORDERBYname"),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows();
    if (workflows.isEmpty()) {
      return List.of();
    }
    RecordContext system = system(ctx);
    Set<UUID> drafts = new HashSet<>();
    records
        .query(system, DRAFT, EncodedQuery.parse(""), RecordService.MAX_LIMIT, 0, DisplayMode.FALSE)
        .rows()
        .forEach(d -> drafts.add((UUID) d.get("workflow")));
    Map<UUID, long[]> counts = new HashMap<>();
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          jdbc.sql(
                  "SELECT \"workflow\", \"status\", count(*) AS n FROM \"sys_workflow_run\""
                      + " WHERE \"status\" IN ('running', 'waiting', 'error')"
                      + " GROUP BY \"workflow\", \"status\"")
              .query(rs -> {
                long[] c =
                    counts.computeIfAbsent(rs.getObject("workflow", UUID.class), k -> new long[2]);
                c["error".equals(rs.getString("status")) ? 1 : 0] += rs.getLong("n");
              });
          return null;
        });
    List<Summary> out = new ArrayList<>();
    for (RecordData wf : workflows) {
      UUID current = (UUID) wf.get("current_version");
      Integer number = null;
      String trigger = null;
      if (current != null) {
        RecordData v = records.get(system, VERSION, current, DisplayMode.FALSE).orElse(null);
        if (v != null) {
          number = ((Number) v.get("version")).intValue();
          trigger =
              WorkflowCompiler.text(
                  parse((String) v.get("definition")).path("trigger").path("type"));
        }
      }
      String status =
          current == null
              ? "draft"
              : Boolean.TRUE.equals(wf.get("active")) ? "published" : "inactive";
      long[] c = counts.getOrDefault(wf.sysId(), new long[2]);
      out.add(
          new Summary(
              wf.sysId(),
              (String) wf.get("name"),
              (String) wf.get("table_name"),
              (String) wf.get("description"),
              trigger,
              status,
              number,
              drafts.contains(wf.sysId()),
              c[0],
              c[1]));
    }
    return out;
  }

  /** 복사: 새 워크플로우를 만들고 원본의 초안(없으면 현재 버전)을 초안으로 넣는다. 실행 사용자는 복사하지 않는다 */
  UUID copy(RecordContext ctx, UUID workflow, String name) {
    RecordData source = workflowFor(ctx, workflow);
    if (name == null || name.isBlank()) {
      throw RecordErrors.validation(
          List.of(new FieldError("name", Msg.of("server.workflow.nameRequired"))));
    }
    JsonNode definition = draft(ctx, workflow).definition();
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          Map<String, Object> v = new HashMap<>();
          v.put("name", name.strip());
          v.put("table_name", source.get("table_name"));
          v.put("description", source.get("description"));
          RecordData created = records.insert(ctx, WORKFLOW, v);
          saveDraft(ctx, created.sysId(), definition, 0);
          return created.sysId();
        });
  }

  /** 정의의 스텝 앞에서 쓸 수 있는 값 (P-13 §3.2 값 선택기) */
  List<WorkflowCompiler.Value> values(
      RecordContext ctx, UUID workflow, JsonNode definition, String step) {
    workflowFor(ctx, workflow);
    Map<String, TableMeta> tables = dictionary.tables(ctx.tenant());
    return WorkflowCompiler.values(
        definition,
        new Lookup(
            tables::get, null, null, null, null, null, null, null, subflows(ctx), actions(ctx)),
        step);
  }

  /** 부를 수 있는 사용자 정의 액션: 게시·활성 (M8.4d-4a) */
  Map<String, WorkflowCompiler.ActionInfo> actions(RecordContext ctx) {
    Map<String, WorkflowCompiler.ActionInfo> out = new HashMap<>();
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          jdbc.sql(
                  """
                  SELECT a."name", v."version", v."definition"::text AS "definition"
                    FROM "sys_workflow_action" a
                    JOIN "sys_workflow_action_version" v ON v."sys_id" = a."current_version"
                   WHERE a."active"
                  """)
              .query((rs, i) -> {
                out.put(
                    rs.getString("name"),
                    WorkflowCompiler.actionInfo(
                        parse(rs.getString("definition")), rs.getInt("version")));
                return null;
              })
              .list();
          return null;
        });
    return out;
  }

  /**
   * 게시할 때: {@code custom_action} 스텝에 지금 게시한 액션 버전 번호를 넣는다 (새 액션 버전을 쓰려면 워크플로우를 다시 게시한다)
   *
   * @return 부르는 액션 이름
   */
  static java.util.SortedSet<String> pinActions(
      JsonNode node, Map<String, WorkflowCompiler.ActionInfo> actions) {
    java.util.SortedSet<String> used = new java.util.TreeSet<>();
    if (node == null) {
      return used;
    }
    if (node instanceof ObjectNode o
        && "custom_action".equals(o.path("type").asString(null))
        && o.path("action").isString()) {
      String name = o.path("action").asString();
      WorkflowCompiler.ActionInfo info = actions.get(name);
      if (info != null) {
        o.put("version", info.version());
      }
      used.add(name);
    }
    if (node.isObject() || node.isArray()) {
      for (JsonNode child : node) {
        used.addAll(pinActions(child, actions));
      }
    }
    return used;
  }

  /** 부를 수 있는 하위 워크플로우: 게시한 subflow 트리거 워크플로우 */
  private Map<String, WorkflowCompiler.SubflowInfo> subflows(RecordContext ctx) {
    Map<String, WorkflowCompiler.SubflowInfo> out = new HashMap<>();
    for (WorkflowCache.Published p : cache.active(ctx.tenant())) {
      Program.Trigger t = p.program().trigger();
      if (Program.SUBFLOW.equals(t.type())) {
        out.put(
            p.name(),
            new WorkflowCompiler.SubflowInfo(t.table(), p.program().variables(), t.outputs()));
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- 초안

  /** 초안. 없으면 지금 게시한 버전, 그것도 없으면 빈 정의 (mod_count 0) */
  Draft draft(RecordContext ctx, UUID workflow) {
    RecordData wf = workflowFor(ctx, workflow);
    RecordContext system = system(ctx);
    return draftRecord(system, workflow)
        .map(d -> new Draft(parse((String) d.get("definition")), d.modCount() + 1))
        .orElseGet(() -> {
          UUID current = (UUID) wf.get("current_version");
          JsonNode def =
              current == null
                  ? emptyDefinition((String) wf.get("table_name"))
                  : records
                      .get(system, VERSION, current, DisplayMode.FALSE)
                      .map(v -> parse((String) v.get("definition")))
                      .orElseGet(() -> emptyDefinition((String) wf.get("table_name")));
          return new Draft(def, 0);
        });
  }

  /** 초안 저장. 게시한 버전에는 영향이 없다. 다른 사람이 먼저 저장했으면 409 */
  Draft saveDraft(RecordContext ctx, UUID workflow, JsonNode definition, int modCount) {
    RecordData wf = workflowFor(ctx, workflow);
    if (definition == null || !definition.isObject()) {
      throw RecordErrors.badRequest("WORKFLOW_DEFINITION", Msg.of("server.workflow.invalid.json"));
    }
    String json = WorkflowValues.JSON.writeValueAsString(definition);
    if (json.length() > MAX_DEFINITION) {
      throw RecordErrors.badRequest(
          "WORKFLOW_DEFINITION", Msg.of("server.workflow.definitionTooLarge"));
    }
    RecordContext system = system(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          Optional<RecordData> existing = draftRecord(system, workflow);
          JsonNode before =
              existing
                  .map(d -> parse((String) d.get("definition")))
                  .orElseGet(() -> currentDefinition(system, wf));
          checkScriptEdit(ctx, before, definition);
          RecordData saved;
          if (existing.isEmpty()) {
            if (modCount != 0) {
              throw RecordErrors.modCountConflict();
            }
            saved = records.insert(system, DRAFT, Map.of("workflow", workflow, "definition", json));
          } else {
            if (modCount == 0) {
              throw RecordErrors.modCountConflict();
            }
            saved =
                records.update(
                    system,
                    DRAFT,
                    existing.get().sysId(),
                    Map.of("definition", json),
                    modCount - 1,
                    false);
          }
          return new Draft(definition, saved.modCount() + 1);
        });
  }

  /** 정의 검사. definition이 없으면 초안 */
  List<Problem> validate(RecordContext ctx, UUID workflow, JsonNode definition) {
    JsonNode def = definition != null ? definition : draft(ctx, workflow).definition();
    return compile(ctx, def).problems();
  }

  // ---------------------------------------------------------------- 게시

  /**
   * 게시 (admin). 초안 또는 이전 버전({@code fromVersion}, 되돌리기)으로 새 버전을 만든다. 검사에 실패하면 400. 초안으로 게시하면 초안을
   * 지운다.
   */
  VersionInfo publish(RecordContext ctx, UUID workflow, String notes, Integer fromVersion) {
    requireRole(ctx, ADMIN);
    RecordData wf = workflowFor(ctx, workflow);
    if (notes == null || notes.isBlank()) {
      throw RecordErrors.validation(
          List.of(new FieldError("notes", Msg.of("server.workflow.notesRequired"))));
    }
    RecordContext system = system(ctx);
    // 저장한 시험은 게시 트랜잭션 밖에서(모의 실행은 별도 트랜잭션) 초안으로 돌린다. 되돌리기 게시는 이미 게시했던 버전이므로 돌리지 않는다
    JsonNode tested = null;
    if (fromVersion == null) {
      tested =
          draftRecord(system, workflow).map(d -> parse((String) d.get("definition"))).orElse(null);
      if (tested != null && compile(ctx, tested).ok()) {
        tests.getObject().requirePassing(ctx, workflow, tested);
      }
    }
    JsonNode testedDefinition = tested;
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          jdbc.sql("SELECT 1 FROM \"sys_workflow\" WHERE \"sys_id\" = ? FOR UPDATE")
              .param(workflow)
              .query()
              .listOfRows();
          Optional<RecordData> draft = Optional.empty();
          JsonNode definition;
          if (fromVersion != null) {
            definition =
                versionRecord(system, workflow, fromVersion)
                    .map(v -> parse((String) v.get("definition")))
                    .orElseThrow(RecordErrors::recordNotFound);
          } else {
            draft = draftRecord(system, workflow);
            definition =
                draft
                    .map(d -> parse((String) d.get("definition")))
                    .orElseThrow(() ->
                        RecordErrors.badRequest(
                            "WORKFLOW_NO_DRAFT", Msg.of("server.workflow.noDraft")));
            // 시험한 뒤 초안이 바뀌었으면 다시 게시하게 한다
            if (testedDefinition != null && !testedDefinition.equals(definition)) {
              throw RecordErrors.modCountConflict();
            }
          }
          List<Problem> problems = new ArrayList<>(compile(ctx, definition).problems());
          // 예약·SLA 트리거는 시작한 사람이 없다: 실행 사용자가 있어야 한다 (P-13 §4.2)
          String triggerType = definition.path("trigger").path("type").asString(null);
          if ((Program.SCHEDULED.equals(triggerType) || Program.SLA.equals(triggerType))
              && wf.get("run_as") == null) {
            problems.add(
                new Problem(
                    "trigger.type",
                    "RUN_AS_REQUIRED",
                    Msg.of(
                        Program.SLA.equals(triggerType)
                            ? "server.workflow.invalid.slaRunAs"
                            : "server.workflow.invalid.scheduledRunAs")));
          }
          if (!problems.isEmpty()) {
            throw invalid(problems);
          }
          java.util.SortedSet<String> used = pinActions(definition, actions(ctx));
          int number =
              jdbc.sql(
                      "SELECT coalesce(max(\"version\"), 0) + 1 FROM \"sys_workflow_version\""
                          + " WHERE \"workflow\" = ?")
                  .param(workflow)
                  .query(Integer.class)
                  .single();
          // 게시한 사람의 Update Set에 캡처한다 (P-13 §9 이관)
          RecordContext capture = ctx.elevated();
          OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
          Map<String, Object> v = new HashMap<>();
          v.put("workflow", workflow);
          v.put("version", number);
          v.put("definition", WorkflowValues.JSON.writeValueAsString(definition));
          v.put("notes", notes.strip());
          v.put("published_by", ctx.actor());
          v.put("published_on", now);
          v.put("sys_scope", wf.get("sys_scope"));
          v.put("actions", used.isEmpty() ? null : WorkflowValues.JSON.writeValueAsString(used));
          RecordData created = records.insert(capture, VERSION, v);
          records.update(
              capture, WORKFLOW, workflow, Map.of("current_version", created.sysId()), null, false);
          draft.ifPresent(d -> records.delete(system, DRAFT, d.sysId(), null));
          return info(created);
        });
  }

  List<VersionInfo> versions(RecordContext ctx, UUID workflow) {
    workflowFor(ctx, workflow);
    return records
        .query(
            system(ctx),
            VERSION,
            EncodedQuery.parse("workflow=" + workflow + "^ORDERBYDESCversion"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .map(r -> {
          VersionInfo i = info(r);
          return new VersionInfo(
              i.sysId(), i.version(), i.notes(), i.publishedBy(), i.publishedOn(), null);
        })
        .toList();
  }

  VersionInfo version(RecordContext ctx, UUID workflow, int number) {
    workflowFor(ctx, workflow);
    return versionRecord(system(ctx), workflow, number)
        .map(this::info)
        .orElseThrow(RecordErrors::recordNotFound);
  }

  // ---------------------------------------------------------------- 시작

  /**
   * 수동·API 시작 (P-13 §4.2). 트리거의 Role, 대상 레코드 읽기 권한과 조건, 입력 변수를 검사한다.
   *
   * @param integration OAuth 연계 호출 여부 (트리거의 source 검사)
   */
  public UUID start(
      RecordContext ctx,
      Published wf,
      String tableName,
      UUID document,
      Map<String, Object> inputs,
      boolean integration) {
    // 검사·실행 기록·첫 작업을 한 트랜잭션으로 (스크립트에서 부르면 그 트랜잭션에 참여한다)
    return tenantJdbc.inTenant(
        ctx.tenant(), j -> startInTransaction(ctx, wf, tableName, document, inputs, integration));
  }

  private UUID startInTransaction(
      RecordContext ctx,
      Published wf,
      String tableName,
      UUID document,
      Map<String, Object> inputs,
      boolean integration) {
    Trigger trigger = wf.program().trigger();
    if (!trigger.startable()) {
      throw RecordErrors.badRequest(
          "WORKFLOW_NOT_STARTABLE", Msg.of("server.workflow.notStartable", wf.name()));
    }
    if (!canStart(ctx, trigger)) {
      throw RecordErrors.forbidden();
    }
    if (("ui".equals(trigger.source()) && integration)
        || ("api".equals(trigger.source()) && !integration)) {
      throw RecordErrors.forbidden();
    }
    TableMeta table = null;
    RecordData record = null;
    if (trigger.table() != null) {
      if (tableName == null || document == null) {
        throw RecordErrors.badRequest(
            "WORKFLOW_RECORD_REQUIRED", Msg.of("server.workflow.recordRequired"));
      }
      table = records.table(ctx, tableName);
      if (!appliesTo(trigger, table)) {
        throw RecordErrors.badRequest(
            "WORKFLOW_RECORD_REQUIRED", Msg.of("server.workflow.recordRequired"));
      }
      // 사용자가 읽을 수 있는 레코드여야 한다. 조건 검사와 실행 기록에는 전체 값을 쓴다
      records
          .get(ctx, table.name(), document, DisplayMode.FALSE)
          .orElseThrow(RecordErrors::recordNotFound);
      record =
          records
              .get(system(ctx), table.name(), document, DisplayMode.FALSE)
              .orElseThrow(RecordErrors::recordNotFound);
      if (!conditions.matches(ctx, table, trigger.condition(), record, "Workflow " + wf.name())) {
        throw new ApiException(
            HttpStatus.CONFLICT, "WORKFLOW_CONDITION", Msg.of("server.workflow.condition"));
      }
    } else if (tableName != null || document != null) {
      throw RecordErrors.badRequest(
          "WORKFLOW_NO_RECORD", Msg.of("server.workflow.noRecordExpected"));
    }
    ObjectNode variables = variables(wf.program().variables(), inputs);
    WorkflowRuns.Outcome outcome =
        runs.start(
            ctx.tenant(),
            new WorkflowRuns.Start(
                wf, trigger.type(), table, record, null, variables, ctx.userSysId(), ctx.actor()));
    if (outcome.run() == null) {
      throw switch (outcome.skipped()) {
        case RUNNING ->
            new ApiException(
                HttpStatus.CONFLICT, "WORKFLOW_RUNNING", Msg.of("server.workflow.running"));
        case NO_RUN_USER ->
            RecordErrors.badRequest("WORKFLOW_RUN_AS", Msg.of("server.workflow.runAsRequired"));
        default ->
            new ApiException(
                HttpStatus.CONFLICT, "WORKFLOW_TOO_DEEP", Msg.of("server.workflow.tooDeep"));
      };
    }
    return outcome.run();
  }

  /** 시작할 수 있게 켜 두고 게시한 워크플로우. 시작 권한은 {@link #start}가 트리거의 Role로 검사한다 */
  Published startable(RecordContext ctx, UUID workflow) {
    return cache
        .find(ctx.tenant(), workflow)
        .orElseThrow(() ->
            new ApiException(
                HttpStatus.CONFLICT, "WORKFLOW_NOT_ACTIVE", Msg.of("server.workflow.notActive")));
  }

  /** 스크립트용: 이름으로. 읽기 권한과 관계없이 트리거의 Role로 판단한다 */
  public Published publishedByName(RecordContext ctx, String name) {
    return cache
        .findByName(ctx.tenant(), name)
        .orElseThrow(() ->
            new ApiException(
                HttpStatus.CONFLICT, "WORKFLOW_NOT_ACTIVE", Msg.of("server.workflow.notActive")));
  }

  /** 폼용: 레코드의 실행과 지금 시작할 수 있는 수동 워크플로우 */
  /** 사용자가 읽을 수 있는 레코드인지 (아니면 404) */
  TableMeta readable(RecordContext ctx, String tableName, UUID document) {
    TableMeta table = records.table(ctx, tableName);
    records
        .get(ctx, table.name(), document, DisplayMode.FALSE)
        .orElseThrow(RecordErrors::recordNotFound);
    return table;
  }

  RecordStatus recordStatus(RecordContext ctx, String tableName, UUID document) {
    TableMeta table = readable(ctx, tableName, document);
    RecordContext system = system(ctx);
    RecordData record =
        records.get(system, table.name(), document, DisplayMode.FALSE).orElseThrow();
    Map<UUID, String> names = new HashMap<>();
    List<RunSummary> list = new ArrayList<>();
    for (RecordData r :
        records
            .query(
                system,
                RUN,
                EncodedQuery.parse("document=" + document + "^ORDERBYDESCstarted_on"),
                100,
                0,
                DisplayMode.FALSE)
            .rows()) {
      UUID wf = (UUID) r.get("workflow");
      String name =
          names.computeIfAbsent(
              wf,
              id ->
                  records
                      .get(system, WORKFLOW, id, DisplayMode.FALSE)
                      .map(w -> (String) w.get("name"))
                      .orElse(null));
      list.add(
          new RunSummary(
              r.sysId(),
              wf,
              name,
              (String) r.get("status"),
              (String) r.get("stage"),
              (OffsetDateTime) r.get("started_on")));
    }
    List<Startable> manual = new ArrayList<>();
    for (Published p : cache.active(ctx.tenant())) {
      Trigger t = p.program().trigger();
      if (!Program.MANUAL.equals(t.type()) || !appliesTo(t, table) || !canStart(ctx, t)) {
        continue;
      }
      try {
        if (conditions.matches(ctx, table, t.condition(), record, "Workflow " + p.name())) {
          manual.add(new Startable(p.sysId(), p.name()));
        }
      } catch (RuntimeException e) {
        // 조건 오류는 버튼을 보여 주지 않는다 (시작할 때 오류로 알린다)
      }
    }
    return new RecordStatus(list, manual, List.of(), null);
  }

  // ---------------------------------------------------------------- 도움

  /** 트리거의 Role 중 하나. 비우면 admin만 */
  static boolean canStart(RecordContext ctx, Trigger trigger) {
    if (ctx.system() || ctx.hasRole(ADMIN)) {
      return true;
    }
    return trigger.roles().stream().anyMatch(ctx::hasRole);
  }

  static boolean appliesTo(Trigger trigger, TableMeta table) {
    return trigger.includeChildren()
        ? table.hierarchy().contains(trigger.table())
        : table.name().equals(trigger.table());
  }

  /** 입력 변수: 선언한 이름만, 필수 검사, 타입 변환 */
  static ObjectNode variables(List<Variable> declared, Map<String, Object> inputs) {
    Map<String, Object> in = inputs == null ? Map.of() : inputs;
    Set<String> names = new HashSet<>();
    List<FieldError> errors = new ArrayList<>();
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    for (Variable v : declared) {
      names.add(v.name());
      Object raw = in.get(v.name());
      if (raw == null || (raw instanceof String s && s.isBlank())) {
        if (v.mandatory()) {
          errors.add(
              new FieldError(
                  "inputs." + v.name(), Msg.of("server.workflow.invalid.required", v.name())));
        }
        out.putNull(v.name());
        continue;
      }
      try {
        switch (v.type()) {
          case "integer" -> out.put(v.name(), Long.parseLong(String.valueOf(raw).strip()));
          case "boolean" -> {
            String b = String.valueOf(raw).strip();
            if (!b.equals("true") && !b.equals("false")) {
              throw new IllegalArgumentException(b);
            }
            out.put(v.name(), Boolean.parseBoolean(b));
          }
          case "reference" -> out.put(v.name(), UUID.fromString(String.valueOf(raw)).toString());
          default -> {
            if (raw instanceof Map || raw instanceof List) {
              throw new IllegalArgumentException("object");
            }
            out.put(v.name(), String.valueOf(raw));
          }
        }
      } catch (IllegalArgumentException e) {
        errors.add(
            new FieldError(
                "inputs." + v.name(), Msg.of("server.workflow.invalid.value", v.name())));
      }
    }
    for (String k : in.keySet()) {
      if (!names.contains(k)) {
        errors.add(new FieldError("inputs." + k, Msg.of("server.workflow.unknownInput", k)));
      }
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
    return out;
  }

  WorkflowCompiler.Result compile(RecordContext ctx, JsonNode definition) {
    return withScriptProblems(
        WorkflowCompiler.compile(definition, lookup(ctx, definition)), definition);
  }

  /** 게시한 워크플로우·사용자 정의 액션이 이 업무 시간표를 쓰는지 */
  @Override
  public boolean uses(com.vulnops.tenant.TenantKey tenant, String calendar) {
    return tenantJdbc.inTenant(
        tenant,
        jdbc ->
            jdbc.sql(
                        """
                        SELECT count(*) FROM (
                          SELECT v."definition" FROM "sys_workflow" w
                            JOIN "sys_workflow_version" v ON v."sys_id" = w."current_version"
                          UNION ALL
                          SELECT v."definition" FROM "sys_workflow_action" a
                            JOIN "sys_workflow_action_version" v ON v."sys_id" = a."current_version"
                        ) d, jsonb_build_object('n', CAST(:name AS text)) p
                        WHERE jsonb_path_exists(d."definition", '$.**.due.calendar ? (@ == $n)', p)
                           OR jsonb_path_exists(
                                d."definition", '$.** ? (@.type == "wait").calendar ? (@ == $n)', p)
                        """)
                    .param("name", calendar)
                    .query(Long.class)
                    .single()
                > 0);
  }

  /** 정의에 쓴 이름을 확인할 재료 */
  Lookup lookup(RecordContext ctx, JsonNode definition) {
    Map<String, TableMeta> tables = dictionary.tables(ctx.tenant());
    Set<String> roles = new HashSet<>();
    Set<String> groups = new HashSet<>();
    Set<String> users = new HashSet<>();
    Set<String> templates = new HashSet<>();
    Set<String> notifications = new HashSet<>();
    Set<String> events = new HashSet<>();
    Map<String, String> restMethods = new HashMap<>();
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          roles.addAll(
              jdbc.sql("SELECT \"name\" FROM \"sys_user_role\"").query(String.class).list());
          // 담당자·결재 양식은 이름으로 저장한다 (이관). 정의에 쓴 이름만 확인한다
          List<String> named = names(definition);
          String[] arr = named.toArray(String[]::new);
          groups.addAll(
              jdbc.sql(
                      "SELECT \"name\" FROM \"sys_user_group\" WHERE \"active\" AND \"name\" = ANY(?)")
                  .param(arr)
                  .query(String.class)
                  .list());
          users.addAll(
              jdbc.sql(
                      "SELECT \"user_name\" FROM \"sys_user\" WHERE \"active\" AND \"user_name\" = ANY(?)")
                  .param(arr)
                  .query(String.class)
                  .list());
          templates.addAll(
              jdbc.sql(
                      "SELECT \"name\" FROM \"sys_approval_template\" WHERE \"active\" AND \"name\" = ANY(?)")
                  .param(arr)
                  .query(String.class)
                  .list());
          // 액션이 부르는 알림·이벤트·REST 메시지 (M8.4d-1)
          notifications.addAll(
              jdbc.sql(
                      "SELECT \"name\" FROM \"sysevent_email_action\" WHERE \"send_when\" = 'called' AND \"name\" = ANY(?)")
                  .param(arr)
                  .query(String.class)
                  .list());
          events.addAll(
              jdbc.sql("SELECT \"name\" FROM \"sysevent_register\" WHERE \"name\" = ANY(?)")
                  .param(arr)
                  .query(String.class)
                  .list());
          jdbc.sql(
                  """
                  SELECT s."scope" || '.' || m."name" || '#' || f."name" AS "key", f."http_method"
                    FROM "sys_rest_message" m
                    JOIN "sys_scope" s ON s."sys_id" = m."sys_scope"
                    JOIN "sys_rest_message_fn" f ON f."rest_message" = m."sys_id"
                   WHERE m."active" AND s."scope" || '.' || m."name" = ANY(?)
                  """)
              .param(arr)
              .query((rs, i) -> Map.entry(rs.getString("key"), rs.getString("http_method")))
              .list()
              .forEach(e -> restMethods.put(e.getKey(), e.getValue()));
          return null;
        });
    return new Lookup(
        tables::get,
        roles,
        groups,
        users,
        templates,
        notifications,
        events,
        restMethods,
        subflows(ctx),
        actions(ctx),
        slas.getObject().checkpoints(ctx.tenant()).entrySet().stream()
            .collect(
                Collectors.toMap(
                    Map.Entry::getKey,
                    e ->
                        new WorkflowCompiler.SlaInfo(
                            e.getValue().table(), e.getValue().checkpoints()))),
        calendars.getObject().names(ctx.tenant()));
  }

  /** 스크립트 스텝 구문 검사 (패키지로 들어온 정의도 게시 전에 같은 검사를 받는다) */
  WorkflowCompiler.Result withScriptProblems(WorkflowCompiler.Result result, JsonNode definition) {
    List<Problem> problems = new ArrayList<>(result.problems());
    for (Map.Entry<String, String> e : scripts(definition).entrySet()) {
      for (ScriptRunner.SyntaxProblem p :
          scriptRunner.getObject().validate(ScriptKind.WORKFLOW_SCRIPT, e.getValue())) {
        problems.add(
            new Problem(
                e.getKey(),
                "SCRIPT_SYNTAX",
                Msg.of("server.workflow.invalid.script", p.line(), p.column(), p.message())));
      }
    }
    return problems.size() == result.problems().size()
        ? result
        : new WorkflowCompiler.Result(null, List.copyOf(problems));
  }

  /** 게시한 현재 버전의 정의 (없으면 null) */
  private JsonNode currentDefinition(RecordContext system, RecordData wf) {
    UUID current = (UUID) wf.get("current_version");
    return current == null
        ? null
        : records
            .get(system, VERSION, current, DisplayMode.FALSE)
            .map(v -> parse((String) v.get("definition")))
            .orElse(null);
  }

  /** 정의 안의 스크립트 스텝: 경로 → 스크립트 (편집 권한·구문 검사) */
  static Map<String, String> scripts(JsonNode definition) {
    Map<String, String> out = new java.util.LinkedHashMap<>();
    collectScripts(definition, "", out);
    return out;
  }

  private static void collectScripts(JsonNode node, String path, Map<String, String> out) {
    if (node == null) {
      return;
    }
    if (node.isObject()) {
      if ("action".equals(node.path("type").asString(null))
          && "script".equals(node.path("action").asString(null))
          && node.path("inputs").path("script").isString()) {
        String id = node.path("id").asString("");
        out.put(
            path.isEmpty() ? id : path + ".inputs.script",
            node.path("inputs").path("script").asString());
      }
      for (Map.Entry<String, JsonNode> e : node.properties()) {
        collectScripts(e.getValue(), path + (path.isEmpty() ? "" : ".") + e.getKey(), out);
      }
    } else if (node.isArray()) {
      for (int i = 0; i < node.size(); i++) {
        collectScripts(node.get(i), path + "[" + i + "]", out);
      }
    }
  }

  /** 스크립트 스텝을 바꾸려면 script_admin 또는 admin (P-13 §13) */
  static void checkScriptEdit(RecordContext ctx, JsonNode before, JsonNode after) {
    if (ctx.system() || ctx.hasRole(ADMIN) || ctx.hasRole(SCRIPT_ADMIN)) {
      return;
    }
    if (!new HashSet<>(scripts(before).values()).equals(new HashSet<>(scripts(after).values()))) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "WORKFLOW_SCRIPT_ROLE", Msg.of("server.workflow.scriptRole"));
    }
  }

  /** 정의 안의 모든 문자열 (이름 확인용) */
  private static List<String> names(JsonNode node) {
    List<String> out = new ArrayList<>();
    if (node == null) {
      return out;
    }
    if (node.isString()) {
      out.add(node.asString());
    } else if (node.isArray() || node.isObject()) {
      for (JsonNode child : node) {
        out.addAll(names(child));
      }
      if (out.size() > 10_000) {
        return out.subList(0, 10_000);
      }
    }
    return out;
  }

  /** 사용자가 읽을 수 있는 워크플로우 정의 + workflow_admin (없으면 404) */
  RecordData workflowFor(RecordContext ctx, UUID workflow) {
    requireRole(ctx, WORKFLOW_ADMIN);
    return records
        .get(ctx, WORKFLOW, workflow, DisplayMode.FALSE)
        .orElseThrow(RecordErrors::recordNotFound);
  }

  static void requireRole(RecordContext ctx, String role) {
    if (!ctx.system() && !ctx.hasRole(ADMIN) && !ctx.hasRole(role)) {
      throw RecordErrors.forbidden();
    }
  }

  private Optional<RecordData> draftRecord(RecordContext system, UUID workflow) {
    return records
        .query(system, DRAFT, EncodedQuery.parse("workflow=" + workflow), 1, 0, DisplayMode.FALSE)
        .rows()
        .stream()
        .findFirst();
  }

  private Optional<RecordData> versionRecord(RecordContext system, UUID workflow, int number) {
    return records
        .query(
            system,
            VERSION,
            EncodedQuery.parse("workflow=" + workflow + "^version=" + number),
            1,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .findFirst();
  }

  private VersionInfo info(RecordData r) {
    return new VersionInfo(
        r.sysId(),
        ((Number) r.get("version")).intValue(),
        (String) r.get("notes"),
        (String) r.get("published_by"),
        (OffsetDateTime) r.get("published_on"),
        parse((String) r.get("definition")));
  }

  private static JsonNode emptyDefinition(String table) {
    ObjectNode def = WorkflowValues.JSON.createObjectNode();
    ObjectNode trigger = def.putObject("trigger");
    trigger.put("type", table == null ? Program.API : Program.RECORD_CREATED);
    if (table != null) {
      trigger.put("table", table);
    }
    def.putArray("variables");
    def.putArray("stages");
    return def;
  }

  /** 검사 실패 400 */
  static ApiException invalid(List<Problem> problems) {
    return new ApiException(
        HttpStatus.BAD_REQUEST,
        "WORKFLOW_INVALID",
        Msg.of("server.workflow.invalid"),
        problems.stream().map(p -> new FieldError(p.path(), p.message())).toList());
  }

  static RecordContext system(RecordContext ctx) {
    return RecordContext.system(ctx.tenant(), ctx.actor());
  }

  static JsonNode parse(String json) {
    if (json == null) {
      return tools.jackson.databind.node.JsonNodeFactory.instance.nullNode();
    }
    try {
      return WorkflowValues.JSON.readTree(json);
    } catch (JacksonException e) {
      throw new IllegalStateException("Stored workflow JSON is not valid");
    }
  }
}
