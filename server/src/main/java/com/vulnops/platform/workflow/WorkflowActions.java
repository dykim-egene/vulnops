package com.vulnops.platform.workflow;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.event.EventService;
import com.vulnops.platform.job.JobFailedException;
import com.vulnops.platform.notification.NotificationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.QueryResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordSnapshots;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.ScriptRunner;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.script.api.ScriptApiException;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 기본 액션 (P-13 §7.1). 레코드 액션(M8.4a)과 스크립트·알림·이벤트·로그·담당자 지정(M8.4d-1). 모두 레코드 엔진을 거치므로 실행 사용자의
 * ACL·BR·감사가 그대로 적용된다. REST 호출은 트랜잭션 밖에서 하므로 {@link WorkflowOutbound}가, 변수 설정은 실행 기록을 바꾸므로 엔진이 한다.
 */
@Component
class WorkflowActions {

  /**
   * 실행 중인 스텝
   *
   * @param source 스크립트·로그 출처 이름 ({@code 워크플로우/스텝})
   * @param system 실행 기록을 읽는 system 문맥 (담당자 지정)
   * @param record 대상 레코드 (없으면 null)
   */
  record Step(UUID run, UUID version, String source, RecordContext system, RecordData record) {}

  private final RecordService records;
  private final TenantJdbc tenantJdbc;
  private final ObjectProvider<ScriptRunner> scripts;
  private final ObjectProvider<EventService> events;
  private final ObjectProvider<NotificationService> notifications;
  private final SyslogWriter syslog;
  private final WorkflowAssignment assignment;

  WorkflowActions(
      RecordService records,
      TenantJdbc tenantJdbc,
      ObjectProvider<ScriptRunner> scripts,
      ObjectProvider<EventService> events,
      ObjectProvider<NotificationService> notifications,
      SyslogWriter syslog,
      WorkflowAssignment assignment) {
    this.records = records;
    this.tenantJdbc = tenantJdbc;
    this.scripts = scripts;
    this.events = events;
    this.notifications = notifications;
    this.syslog = syslog;
    this.assignment = assignment;
  }

  /**
   * @param inputs 치환한 입력
   * @param table 실행의 대상 테이블 (없으면 null)
   * @param document 실행의 대상 레코드 (없으면 null)
   * @return 출력
   */
  ObjectNode run(
      RecordContext ctx, String action, JsonNode inputs, String table, UUID document, Step step) {
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    switch (action) {
      case "script" -> script(ctx, inputs, step, out);
      case "send_notification" -> notify(ctx, inputs, table, document, out);
      case "fire_event" -> {
        String parm1 = WorkflowCompiler.text(inputs.path("parm1"));
        String parm2 = WorkflowCompiler.text(inputs.path("parm2"));
        try {
          events
              .getObject()
              .fire(
                  ctx,
                  required(inputs, "event"),
                  table == null ? null : records.table(ctx, table),
                  document,
                  parm1,
                  parm2);
        } catch (ScriptApiException e) {
          throw new JobFailedException(e.getMessage());
        }
        out.put("fired", true);
      }
      case "log" -> {
        String level = WorkflowCompiler.text(inputs.path("level"));
        syslog.write(
            ctx.tenant(),
            ctx.actor(),
            List.of(
                new SyslogWriter.Entry(
                    "error".equals(level)
                        ? SyslogWriter.Level.ERROR
                        : "warn".equals(level) ? SyslogWriter.Level.WARN : SyslogWriter.Level.INFO,
                    "workflow:" + step.source(),
                    WorkflowService.RUN,
                    step.run(),
                    String.valueOf(WorkflowCompiler.text(inputs.path("message"))))));
      }
      case "assign" -> assign(ctx, inputs, table, document, step, out);
      case "lookup_record" -> {
        String t = required(inputs, "table");
        QueryResult r = records.query(ctx, t, query(inputs), 1, 0, DisplayMode.FALSE);
        boolean found = !r.rows().isEmpty();
        out.put("found", found);
        if (found) {
          RecordData row = r.rows().getFirst();
          TableMeta meta = records.table(ctx, t);
          out.put("sys_id", row.sysId().toString());
          out.set("values", WorkflowValues.JSON.valueToTree(RecordSnapshots.snapshot(meta, row)));
        } else {
          out.putNull("sys_id");
          out.set("values", WorkflowValues.JSON.createObjectNode());
        }
      }
      case "lookup_records" -> {
        String t = required(inputs, "table");
        int limit = inputs.has("limit") ? inputs.path("limit").asInt(100) : 100;
        limit = Math.max(1, Math.min(limit, WorkflowCompiler.LOOKUP_MAX));
        QueryResult r = records.query(ctx, t, query(inputs), limit, 0, DisplayMode.FALSE);
        ArrayNode ids = out.putArray("sys_ids");
        r.rows().forEach(row -> ids.add(row.sysId().toString()));
        out.put("count", r.rows().size());
      }
      case "create_record" -> {
        RecordData created = records.insert(ctx, required(inputs, "table"), values(inputs));
        out.put("sys_id", created.sysId().toString());
      }
      case "update_record" -> {
        Target t = target(ctx, inputs, table, document);
        records.update(ctx, t.table(), t.sysId(), values(inputs), null, false);
        out.put("sys_id", t.sysId().toString());
      }
      case "delete_record" -> {
        Target t = target(ctx, inputs, table, document);
        records.delete(ctx, t.table(), t.sysId(), null);
        out.put("sys_id", t.sysId().toString());
      }
      default -> throw new IllegalStateException("Unknown workflow action " + action);
    }
    return out;
  }

  /** 스크립트 스텝: 실행 사용자 권한, 외부 호출 없음, 선언한 출력만 남긴다 */
  private void script(RecordContext ctx, JsonNode inputs, Step step, ObjectNode out) {
    JsonNode in = inputs.path("inputs");
    String json =
        WorkflowValues.JSON.writeValueAsString(
            in.isObject() ? in : WorkflowValues.JSON.createObjectNode());
    int seconds =
        Math.clamp(
            inputs.has("timeout")
                ? inputs.path("timeout").asInt(WorkflowCompiler.SCRIPT_TIMEOUT)
                : WorkflowCompiler.SCRIPT_TIMEOUT,
            1,
            WorkflowCompiler.SCRIPT_TIMEOUT_MAX);
    String result =
        scripts
            .getObject()
            .runWorkflowScript(
                ctx,
                step.version(),
                step.source(),
                required(inputs, "script"),
                json,
                Duration.ofSeconds(seconds));
    JsonNode produced = WorkflowService.parse(result);
    for (JsonNode name : inputs.path("outputs")) {
      JsonNode v = produced == null ? null : produced.get(name.asString());
      out.set(name.asString(), v == null ? WorkflowValues.JSON.nullNode() : v);
    }
  }

  /** 알림 전송 (P-12 §B.5 호출형 알림). 수신자는 sys_id 또는 이름 */
  private void notify(
      RecordContext ctx, JsonNode inputs, String table, UUID document, ObjectNode out) {
    List<UUID> users = new ArrayList<>();
    List<UUID> groups = new ArrayList<>();
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          for (JsonNode u : inputs.path("users")) {
            UUID id =
                idOrName(u.asString(), () -> WorkflowAssignment.userByName(jdbc, u.asString()));
            if (id != null) {
              users.add(id);
            }
          }
          for (JsonNode g : inputs.path("groups")) {
            UUID id =
                idOrName(g.asString(), () -> WorkflowAssignment.groupByName(jdbc, g.asString()));
            if (id != null) {
              groups.add(id);
            }
          }
          return null;
        });
    Map<String, Object> variables = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> e : inputs.path("variables").properties()) {
      variables.put(e.getKey(), plain(e.getValue()));
    }
    NotificationService.CallResult r =
        notifications
            .getObject()
            .call(ctx, required(inputs, "notification"), table, document, users, groups, variables);
    out.put("sent", r.sent());
    out.put("emails", r.emails().size());
  }

  private static UUID idOrName(String value, java.util.function.Supplier<UUID> byName) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return UUID.fromString(value.strip());
    } catch (IllegalArgumentException e) {
      return byName.get();
    }
  }

  /** 담당자 지정: 작업과 같은 방식으로 찾아 대상 레코드의 담당자·그룹 필드에 저장한다 */
  private void assign(
      RecordContext ctx, JsonNode inputs, String table, UUID document, Step step, ObjectNode out) {
    if (table == null || document == null) {
      throw RecordErrors.badRequest("WORKFLOW_NO_RECORD", Msg.of("server.workflow.noRecord"));
    }
    WorkflowAssignment.Assigned a =
        tenantJdbc.inTenant(
            ctx.tenant(),
            jdbc ->
                assignment.task(step.system(), jdbc, inputs.path("assignee"), step.record(), null));
    String userField = WorkflowCompiler.text(inputs.path("user_field"));
    String groupField = WorkflowCompiler.text(inputs.path("group_field"));
    Map<String, Object> v = new LinkedHashMap<>();
    v.put(userField == null ? "assigned_to" : userField, a.user());
    v.put(groupField == null ? "assignment_group" : groupField, a.group());
    records.update(ctx, table, document, v, null, false);
    out.put("assigned_to", a.user() == null ? null : a.user().toString());
    out.put("assignment_group", a.group() == null ? null : a.group().toString());
  }

  private record Target(String table, UUID sysId) {}

  /**
   * 테이블·sys_id를 비우면 실행의 대상 레코드. 대상 레코드는 트리거 테이블의 하위 테이블일 수 있으므로, 테이블만 적었으면 대상 레코드의 실제 테이블이 그 테이블을
   * 상속하는지 본다.
   */
  private Target target(RecordContext ctx, JsonNode inputs, String table, UUID document) {
    String t = WorkflowCompiler.text(inputs.path("table"));
    String id = WorkflowCompiler.text(inputs.path("sys_id"));
    if (id == null) {
      if (document == null
          || table == null
          || (t != null && !records.table(ctx, table).hierarchy().contains(t))) {
        throw RecordErrors.badRequest("WORKFLOW_NO_RECORD", Msg.of("server.workflow.noRecord"));
      }
      return new Target(table, document);
    }
    try {
      return new Target(t == null ? table : t, UUID.fromString(id));
    } catch (IllegalArgumentException e) {
      throw RecordErrors.badRequest("WORKFLOW_NO_RECORD", Msg.of("server.workflow.noRecord"));
    }
  }

  private static EncodedQuery query(JsonNode inputs) {
    String q = WorkflowCompiler.text(inputs.path("query"));
    return q == null ? EncodedQuery.EMPTY : EncodedQuery.parse(q);
  }

  private static String required(JsonNode inputs, String name) {
    String v = WorkflowCompiler.text(inputs.path(name));
    if (v == null) {
      throw RecordErrors.badRequest(
          "WORKFLOW_INPUT", Msg.of("server.workflow.invalid.required", name));
    }
    return v;
  }

  /** JSON 값 → 레코드 엔진 입력 (타입 변환은 엔진이 딕셔너리로 한다) */
  static Map<String, Object> values(JsonNode inputs) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> e : inputs.path("values").properties()) {
      out.put(e.getKey(), plain(e.getValue()));
    }
    return out;
  }

  static Object plain(JsonNode v) {
    if (v == null || v.isNull() || v.isMissingNode()) {
      return null;
    }
    if (v.isBoolean()) {
      return v.asBoolean();
    }
    if (v.isNumber()) {
      return v.numberValue();
    }
    return v.isValueNode() ? v.asString() : v.toString();
  }
}
