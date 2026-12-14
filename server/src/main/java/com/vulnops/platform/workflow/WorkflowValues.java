package com.vulnops.platform.workflow;

import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordErrors;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 스텝 입력의 {@code {{…}}} 치환 (P-13 §3.2). 값만 넣고 식은 계산하지 않는다. 문자열 전체가 자리 하나면 값의 타입을 그대로 두고, 아니면 문자열로 이어
 * 붙인다. 없는 값은 null(이어 붙일 때는 빈 문자열)이다.
 *
 * @param context 실행 기록의 {@code context}: trigger, variables, steps, run
 * @param record 대상 레코드의 지금 값 (비밀 필드 제외). 대상이 없으면 빈 객체
 */
record WorkflowValues(ObjectNode context, ObjectNode record) {

  static final JsonMapper JSON = JsonMapper.builder().build();
  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  static ObjectNode emptyContext() {
    ObjectNode c = NODES.objectNode();
    c.set("trigger", NODES.objectNode());
    c.set("variables", NODES.objectNode());
    c.set("steps", NODES.objectNode());
    c.set("run", NODES.objectNode());
    return c;
  }

  JsonNode resolve(JsonNode node) {
    if (node == null || node.isMissingNode()) {
      return NODES.nullNode();
    }
    if (node.isString()) {
      return resolveText(node.asString());
    }
    if (node.isObject()) {
      ObjectNode out = NODES.objectNode();
      for (Map.Entry<String, JsonNode> e : node.properties()) {
        out.set(e.getKey(), resolve(e.getValue()));
      }
      return out;
    }
    if (node.isArray()) {
      ArrayNode out = NODES.arrayNode();
      node.forEach(n -> out.add(resolve(n)));
      return out;
    }
    return node;
  }

  /** 문자열 하나 (조건 값 등). 자리 하나뿐이면 그 값, 아니면 이어 붙인 문자열 */
  JsonNode resolveText(String text) {
    if (text == null) {
      return NODES.nullNode();
    }
    Matcher whole = WorkflowCompiler.PLACEHOLDER.matcher(text);
    if (whole.matches()) {
      return value(whole.group(1));
    }
    Matcher m = WorkflowCompiler.PLACEHOLDER.matcher(text);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String v = WorkflowCompiler.text(value(m.group(1)));
      m.appendReplacement(out, Matcher.quoteReplacement(v == null ? "" : v));
    }
    m.appendTail(out);
    return NODES.stringNode(out.toString());
  }

  /**
   * Encoded Query 안에 넣는 치환 (조회 query, if의 record_condition). 값이 조건을 바꾸지 못하게 {@code ^}는 {@code ^^}로
   * 바꾸고, {@code javascript:}가 든 값은 거부한다 (조건 검사기가 스크립트로 실행하므로). 자리가 있는데 결과가 비면 null.
   */
  String query(String template) {
    if (template == null) {
      return null;
    }
    Matcher m = WorkflowCompiler.PLACEHOLDER.matcher(template);
    boolean placeholders = false;
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      placeholders = true;
      String v = WorkflowCompiler.text(value(m.group(1)));
      if (v == null) {
        v = "";
      }
      if (v.toLowerCase(Locale.ROOT).contains("javascript:")) {
        throw RecordErrors.badRequest(
            "WORKFLOW_UNSAFE_VALUE", Msg.of("server.workflow.unsafeValue", m.group(1)));
      }
      m.appendReplacement(out, Matcher.quoteReplacement(v.replace("^", "^^")));
    }
    m.appendTail(out);
    String result = out.toString();
    return placeholders && result.isBlank() ? null : result;
  }

  JsonNode value(String expr) {
    String[] parts = expr.split("\\.", -1);
    // 사용자 정의 액션의 입력은 실행의 변수로 둔다 (M8.4d-4a)
    JsonNode node =
        "record".equals(parts[0])
            ? record
            : context.path("inputs".equals(parts[0]) ? "variables" : parts[0]);
    for (int i = 1; i < parts.length && node != null; i++) {
      node = node.path(parts[i]);
    }
    return node == null || node.isMissingNode() ? NODES.nullNode() : node;
  }
}
