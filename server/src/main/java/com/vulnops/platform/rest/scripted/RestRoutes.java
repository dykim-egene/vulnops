package com.vulnops.platform.rest.scripted;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

/** Scripted REST 라우팅 모델과 매칭 (P-10 §3.2). 상태 없는 순수 로직 — 캐시({@link ScriptedRestCache})가 테넌트별로 만든다. */
public final class RestRoutes {

  public static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
  public static final Pattern API_ID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,79}");
  public static final Pattern VERSION = Pattern.compile("v[0-9]{1,3}");
  private static final Pattern PARAM = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]{0,63})}");
  private static final Pattern LITERAL = Pattern.compile("[A-Za-z0-9._~-]{1,100}");

  private RestRoutes() {}

  /** 활성 API 하나 (definition + 활성 operation) */
  public record Api(
      UUID sysId,
      String scope,
      String apiId,
      String name,
      String defaultVersion,
      List<Operation> operations) {}

  /** 활성 operation 하나. segments의 {@code {name}}은 경로 변수 */
  public record Operation(
      UUID sysId,
      int modCount,
      String name,
      String method,
      String version,
      String relativePath,
      List<String> segments,
      String script,
      Set<String> roles) {}

  /** 매칭 결과 */
  public sealed interface Match permits Found, NotFound, MethodNotAllowed {}

  public record Found(Operation operation, Map<String, String> pathParams) implements Match {}

  public record NotFound() implements Match {}

  public record MethodNotAllowed(Set<String> allowed) implements Match {}

  /**
   * relative_path 검사: {@code /}로 시작, 세그먼트는 리터럴({@code [A-Za-z0-9._~-]}) 또는 {@code {param}}. 루트는
   * {@code /}.
   *
   * @return 세그먼트 목록. 형식이 틀리면 empty
   */
  public static Optional<List<String>> parsePath(String relativePath) {
    if (relativePath == null || !relativePath.startsWith("/") || relativePath.length() > 250) {
      return Optional.empty();
    }
    List<String> segments = new ArrayList<>();
    Set<String> params = new TreeSet<>();
    String rest = relativePath.substring(1);
    if (rest.isEmpty()) {
      return Optional.of(List.of());
    }
    for (String s : rest.split("/", -1)) {
      var m = PARAM.matcher(s);
      if (m.matches()) {
        if (!params.add(m.group(1))) {
          return Optional.empty();
        }
      } else if (!LITERAL.matcher(s).matches()) {
        return Optional.empty();
      }
      segments.add(s);
    }
    return Optional.of(List.copyOf(segments));
  }

  /** 요청 경로 세그먼트(디코딩됨)와 메서드로 operation을 찾는다. 같은 세그먼트 수 중 고정 세그먼트가 많은 것 → 앞쪽 고정 세그먼트가 있는 것 순으로 우선. */
  public static Match match(
      List<Operation> operations, String version, String method, List<String> path) {
    List<Operation> candidates =
        operations.stream()
            .filter(o -> o.version().equals(version) && o.segments().size() == path.size())
            .filter(o -> matches(o.segments(), path))
            .sorted(SPECIFICITY)
            .toList();
    if (candidates.isEmpty()) {
      return new NotFound();
    }
    // 가장 구체적인 경로 형태를 고르고, 그 형태 안에서 메서드를 찾는다
    List<String> best = candidates.getFirst().segments();
    List<Operation> sameShape =
        candidates.stream().filter(o -> shape(o.segments()).equals(shape(best))).toList();
    for (Operation o : sameShape) {
      if (o.method().equals(method)) {
        return new Found(o, params(o.segments(), path));
      }
    }
    // 다른 형태라도 메서드가 맞으면 사용 (예: GET /a/{id} 와 POST /a/b)
    for (Operation o : candidates) {
      if (o.method().equals(method)) {
        return new Found(o, params(o.segments(), path));
      }
    }
    Set<String> allowed = new TreeSet<>();
    candidates.forEach(o -> allowed.add(o.method()));
    return new MethodNotAllowed(allowed);
  }

  private static final Comparator<Operation> SPECIFICITY =
      Comparator.comparingInt((Operation o) -> -literalCount(o.segments()))
          .thenComparing(o -> shape(o.segments()), Comparator.reverseOrder());

  private static int literalCount(List<String> segments) {
    return (int) segments.stream().filter(s -> !isParam(s)).count();
  }

  /** 고정 세그먼트 위치를 1, 변수를 0으로 표시한 문자열 (사전순 역순 = 앞쪽 고정 우선) */
  private static String shape(List<String> segments) {
    StringBuilder sb = new StringBuilder();
    segments.forEach(s -> sb.append(isParam(s) ? '0' : '1'));
    return sb.toString();
  }

  private static boolean isParam(String segment) {
    return segment.startsWith("{");
  }

  private static boolean matches(List<String> template, List<String> path) {
    for (int i = 0; i < template.size(); i++) {
      String t = template.get(i);
      if (!isParam(t) && !t.equals(path.get(i))) {
        return false;
      }
    }
    return true;
  }

  private static Map<String, String> params(List<String> template, List<String> path) {
    Map<String, String> out = new LinkedHashMap<>();
    for (int i = 0; i < template.size(); i++) {
      String t = template.get(i);
      if (isParam(t)) {
        out.put(t.substring(1, t.length() - 1), path.get(i));
      }
    }
    return out;
  }
}
