package com.vulnops.platform.workflow;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.workflow.WorkflowCompiler.Problem;
import com.vulnops.platform.workflow.WorkflowService.Draft;
import com.vulnops.platform.workflow.WorkflowService.VersionInfo;
import com.vulnops.tenant.TenantJdbc;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 사용자 정의 액션 (P-13 §7.2, M8.4d-4a): 초안·검사·게시·버전·사용처. 정의 형식은 {@link WorkflowCompiler#compileAction}.
 * 액션 레코드 자체(이름·라벨·설명·사용)는 Table API로 만들고, 지울 때의 규칙은 {@link WorkflowActionWriteHook}.
 */
@Service
class WorkflowActionService {

  /**
   * @param version 게시한 버전 번호 (없으면 null)
   * @param usedBy 지금 게시한 버전으로 이 액션을 부르는 워크플로우 수
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Summary(
      @JsonProperty("sys_id") UUID sysId,
      String name,
      String label,
      String description,
      boolean active,
      Integer version,
      List<Program.Variable> inputs,
      List<WorkflowCompiler.Value> outputs,
      @JsonProperty("used_by") int usedBy) {}

  record Usage(@JsonProperty("sys_id") UUID sysId, String name) {}

  private final WorkflowService workflows;
  private final RecordService records;
  private final TenantJdbc tenantJdbc;

  WorkflowActionService(WorkflowService workflows, RecordService records, TenantJdbc tenantJdbc) {
    this.workflows = workflows;
    this.records = records;
    this.tenantJdbc = tenantJdbc;
  }

  // ---------------------------------------------------------------- 목록

  List<Summary> list(RecordContext ctx) {
    WorkflowService.requireRole(ctx, WorkflowService.WORKFLOW_ADMIN);
    RecordContext system = WorkflowService.system(ctx);
    List<RecordData> rows =
        records
            .query(
                ctx,
                WorkflowService.ACTION,
                EncodedQuery.parse("ORDERBYname"),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows();
    Map<String, Integer> used = tenantJdbc.inTenant(ctx.tenant(), WorkflowActionService::usage);
    List<Summary> out = new ArrayList<>();
    for (RecordData a : rows) {
      Integer number = null;
      List<Program.Variable> inputs = List.of();
      List<WorkflowCompiler.Value> outputs = List.of();
      if (a.get("current_version") instanceof UUID current) {
        Optional<RecordData> v =
            records.get(system, WorkflowService.ACTION_VERSION, current, DisplayMode.FALSE);
        if (v.isPresent()) {
          number = ((Number) v.get().get("version")).intValue();
          WorkflowCompiler.ActionInfo info =
              WorkflowCompiler.actionInfo(
                  WorkflowService.parse((String) v.get().get("definition")), number);
          inputs = info.inputs();
          outputs = info.outputs();
        }
      }
      String name = (String) a.get("name");
      out.add(
          new Summary(
              a.sysId(),
              name,
              (String) a.get("label"),
              (String) a.get("description"),
              Boolean.TRUE.equals(a.get("active")),
              number,
              inputs,
              outputs,
              used.getOrDefault(name, 0)));
    }
    return out;
  }

  /** 지금 게시한 워크플로우 버전이 부르는 액션 이름 → 워크플로우 수 */
  private static Map<String, Integer> usage(JdbcClient jdbc) {
    Map<String, Integer> out = new HashMap<>();
    jdbc.sql(
            """
            SELECT a.name, count(*) AS n
              FROM "sys_workflow" w
              JOIN "sys_workflow_version" v ON v."sys_id" = w."current_version"
              CROSS JOIN LATERAL jsonb_array_elements_text(v."actions") AS a(name)
             WHERE v."actions" IS NOT NULL
             GROUP BY a.name
            """)
        .query((rs, i) -> out.put(rs.getString("name"), rs.getInt("n")))
        .list();
    return out;
  }

  /** 이 액션을 지금 게시한 버전으로 부르는 워크플로우 */
  List<Usage> usedBy(RecordContext ctx, UUID action) {
    RecordData a = actionFor(ctx, action);
    return tenantJdbc.inTenant(ctx.tenant(), j -> usedBy(j, (String) a.get("name")));
  }

  static List<Usage> usedBy(JdbcClient jdbc, String name) {
    return jdbc.sql(
            """
            SELECT w."sys_id", w."name"
              FROM "sys_workflow" w
              JOIN "sys_workflow_version" v ON v."sys_id" = w."current_version"
             WHERE v."actions" @> jsonb_build_array(CAST(:name AS text))
             ORDER BY w."name"
            """)
        .param("name", name)
        .query((rs, i) -> new Usage(rs.getObject("sys_id", UUID.class), rs.getString("name")))
        .list();
  }

  // ---------------------------------------------------------------- 초안

  /** 초안. 없으면 지금 게시한 버전, 그것도 없으면 빈 정의 (mod_count 0) */
  Draft draft(RecordContext ctx, UUID action) {
    RecordData a = actionFor(ctx, action);
    RecordContext system = WorkflowService.system(ctx);
    return draftRecord(system, action)
        .map(d -> new Draft(WorkflowService.parse((String) d.get("definition")), d.modCount() + 1))
        .orElseGet(() -> {
          JsonNode current = currentDefinition(system, a);
          return new Draft(current == null ? emptyDefinition() : current, 0);
        });
  }

  /** 초안 저장. 게시한 버전에는 영향이 없다. 다른 사람이 먼저 저장했으면 409 */
  Draft saveDraft(RecordContext ctx, UUID action, JsonNode definition, int modCount) {
    RecordData a = actionFor(ctx, action);
    if (definition == null || !definition.isObject()) {
      throw RecordErrors.badRequest("WORKFLOW_DEFINITION", Msg.of("server.workflow.invalid.json"));
    }
    String json = WorkflowValues.JSON.writeValueAsString(definition);
    if (json.length() > WorkflowService.MAX_DEFINITION) {
      throw RecordErrors.badRequest(
          "WORKFLOW_DEFINITION", Msg.of("server.workflow.definitionTooLarge"));
    }
    RecordContext system = WorkflowService.system(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          Optional<RecordData> existing = draftRecord(system, action);
          JsonNode before =
              existing
                  .map(d -> WorkflowService.parse((String) d.get("definition")))
                  .orElseGet(() -> currentDefinition(system, a));
          WorkflowService.checkScriptEdit(ctx, before, definition);
          RecordData saved;
          if (existing.isEmpty()) {
            if (modCount != 0) {
              throw RecordErrors.modCountConflict();
            }
            saved =
                records.insert(
                    system,
                    WorkflowService.ACTION_DRAFT,
                    Map.of("action", action, "definition", json));
          } else {
            if (modCount == 0) {
              throw RecordErrors.modCountConflict();
            }
            saved =
                records.update(
                    system,
                    WorkflowService.ACTION_DRAFT,
                    existing.get().sysId(),
                    Map.of("definition", json),
                    modCount - 1,
                    false);
          }
          return new Draft(definition, saved.modCount() + 1);
        });
  }

  /** 정의 검사. definition이 없으면 초안 */
  List<Problem> validate(RecordContext ctx, UUID action, JsonNode definition) {
    JsonNode def = definition != null ? definition : draft(ctx, action).definition();
    return compile(ctx, def).problems();
  }

  WorkflowCompiler.Result compile(RecordContext ctx, JsonNode definition) {
    return workflows.withScriptProblems(
        WorkflowCompiler.compileAction(definition, workflows.lookup(ctx, definition)), definition);
  }

  /** 스텝 앞에서 쓸 수 있는 값 (값 선택기) */
  List<WorkflowCompiler.Value> values(
      RecordContext ctx, UUID action, JsonNode definition, String step) {
    actionFor(ctx, action);
    return WorkflowCompiler.actionValues(definition, workflows.lookup(ctx, definition), step);
  }

  // ---------------------------------------------------------------- 게시

  /** 게시 (admin). 초안으로 새 버전을 만든다. 검사에 실패하면 400. 이미 게시한 워크플로우는 다시 게시할 때까지 이전 버전을 쓴다 */
  VersionInfo publish(RecordContext ctx, UUID action, String notes) {
    WorkflowService.requireRole(ctx, WorkflowService.ADMIN);
    RecordData a = actionFor(ctx, action);
    if (notes == null || notes.isBlank()) {
      throw RecordErrors.validation(
          List.of(new FieldError("notes", Msg.of("server.workflow.notesRequired"))));
    }
    RecordContext system = WorkflowService.system(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          jdbc.sql("SELECT 1 FROM \"sys_workflow_action\" WHERE \"sys_id\" = ? FOR UPDATE")
              .param(action)
              .query()
              .listOfRows();
          RecordData draft =
              draftRecord(system, action)
                  .orElseThrow(() ->
                      RecordErrors.badRequest(
                          "WORKFLOW_NO_DRAFT", Msg.of("server.workflow.noDraft")));
          JsonNode definition = WorkflowService.parse((String) draft.get("definition"));
          List<Problem> problems = compile(ctx, definition).problems();
          if (!problems.isEmpty()) {
            throw WorkflowService.invalid(problems);
          }
          int number =
              jdbc.sql(
                      "SELECT coalesce(max(\"version\"), 0) + 1 FROM \"sys_workflow_action_version\""
                          + " WHERE \"action\" = ?")
                  .param(action)
                  .query(Integer.class)
                  .single();
          // 게시한 사람의 Update Set에 캡처한다 (워크플로우와 같다)
          RecordContext capture = ctx.elevated();
          Map<String, Object> v = new HashMap<>();
          v.put("action", action);
          v.put("version", number);
          v.put("definition", WorkflowValues.JSON.writeValueAsString(definition));
          v.put("notes", notes.strip());
          v.put("published_by", ctx.actor());
          v.put("published_on", OffsetDateTime.now(ZoneOffset.UTC));
          v.put("sys_scope", a.get("sys_scope"));
          RecordData created = records.insert(capture, WorkflowService.ACTION_VERSION, v);
          records.update(
              capture,
              WorkflowService.ACTION,
              action,
              Map.of("current_version", created.sysId()),
              null,
              false);
          records.delete(system, WorkflowService.ACTION_DRAFT, draft.sysId(), null);
          return info(created);
        });
  }

  List<VersionInfo> versions(RecordContext ctx, UUID action) {
    actionFor(ctx, action);
    return records
        .query(
            WorkflowService.system(ctx),
            WorkflowService.ACTION_VERSION,
            EncodedQuery.parse("action=" + action + "^ORDERBYDESCversion"),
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

  // ---------------------------------------------------------------- 도움

  /** 사용자가 읽을 수 있는 액션 + workflow_admin (없으면 404) */
  RecordData actionFor(RecordContext ctx, UUID action) {
    WorkflowService.requireRole(ctx, WorkflowService.WORKFLOW_ADMIN);
    return records
        .get(ctx, WorkflowService.ACTION, action, DisplayMode.FALSE)
        .orElseThrow(RecordErrors::recordNotFound);
  }

  private JsonNode currentDefinition(RecordContext system, RecordData a) {
    return a.get("current_version") instanceof UUID current
        ? records
            .get(system, WorkflowService.ACTION_VERSION, current, DisplayMode.FALSE)
            .map(v -> WorkflowService.parse((String) v.get("definition")))
            .orElse(null)
        : null;
  }

  private Optional<RecordData> draftRecord(RecordContext system, UUID action) {
    return records
        .query(
            system,
            WorkflowService.ACTION_DRAFT,
            EncodedQuery.parse("action=" + action),
            1,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .findFirst();
  }

  private static VersionInfo info(RecordData r) {
    return new VersionInfo(
        r.sysId(),
        ((Number) r.get("version")).intValue(),
        (String) r.get("notes"),
        (String) r.get("published_by"),
        (OffsetDateTime) r.get("published_on"),
        WorkflowService.parse((String) r.get("definition")));
  }

  static JsonNode emptyDefinition() {
    ObjectNode def = WorkflowValues.JSON.createObjectNode();
    def.putArray("inputs");
    def.putArray("steps");
    def.putArray("outputs");
    return def;
  }
}
