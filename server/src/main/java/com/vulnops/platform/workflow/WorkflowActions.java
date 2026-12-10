package com.vulnops.platform.workflow;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.QueryResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordSnapshots;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 레코드 액션 (P-13 §7.1, M8.4a). 모두 레코드 엔진을 거치므로 실행 사용자의 ACL·BR·감사가 그대로 적용된다. */
@Component
class WorkflowActions {

  private final RecordService records;

  WorkflowActions(RecordService records) {
    this.records = records;
  }

  /**
   * @param inputs 치환한 입력
   * @param table 실행의 대상 테이블 (없으면 null)
   * @param document 실행의 대상 레코드 (없으면 null)
   * @return 출력
   */
  ObjectNode run(RecordContext ctx, String action, JsonNode inputs, String table, UUID document) {
    ObjectNode out = WorkflowValues.JSON.createObjectNode();
    switch (action) {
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
