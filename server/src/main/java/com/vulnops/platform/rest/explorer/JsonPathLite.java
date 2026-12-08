package com.vulnops.platform.rest.explorer;

import com.vulnops.common.InvalidValueException;
import com.vulnops.common.Msg;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * 테스트 단언·변수 추출용 JSONPath 부분집합 (P-10 §4.4): {@code $}, {@code .field}, {@code [n]}만. 필터·와일드카드·재귀는
 * 지원하지 않는다 (새 라이브러리 없이).
 */
public final class JsonPathLite {

  private static final Pattern STEP =
      Pattern.compile("\\.([A-Za-z_][A-Za-z0-9_\\-]*)|\\[(\\d{1,6})]");
  static final int MAX_LENGTH = 500;

  private JsonPathLite() {}

  /** 경로 문법이 맞는지. 틀리면 이유 */
  public static Optional<Msg> validate(String path) {
    try {
      steps(path);
      return Optional.empty();
    } catch (InvalidValueException e) {
      return Optional.of(e.msg());
    }
  }

  /** 노드가 없으면 빈 값 (JSON null 노드는 있음으로 본다) */
  public static Optional<JsonNode> read(JsonNode root, String path) {
    JsonNode node = root;
    for (Object step : steps(path)) {
      if (node == null) {
        return Optional.empty();
      }
      node =
          step instanceof Integer i
              ? (node.isArray() ? node.get(i) : null)
              : (node.isObject() ? node.get((String) step) : null);
    }
    return Optional.ofNullable(node);
  }

  private static List<Object> steps(String path) {
    if (path == null || path.length() > MAX_LENGTH || !path.startsWith("$")) {
      throw new InvalidValueException(Msg.of("server.rest.jsonPath.start", path));
    }
    List<Object> steps = new ArrayList<>();
    Matcher m = STEP.matcher(path);
    int pos = 1;
    while (pos < path.length()) {
      if (!m.find(pos) || m.start() != pos) {
        throw new InvalidValueException(Msg.of("server.rest.jsonPath.unsupported", path));
      }
      steps.add(m.group(1) != null ? m.group(1) : Integer.valueOf(m.group(2)));
      pos = m.end();
    }
    return steps;
  }
}
