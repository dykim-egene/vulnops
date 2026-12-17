package com.vulnops.platform.importset;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * XML 경로 (P-14 §4.2). XPath가 아니라 {@code 이름}, {@code 이름/이름}, {@code @속성}, {@code ../}, {@code
 * 이름[@속성=값]}만 받는다. 이름에 네임스페이스 접두사를 쓰지 않는다.
 *
 * @param ups 앞에 붙은 {@code ../}의 수
 * @param steps 내려가는 요소
 * @param attribute 마지막 {@code @속성}, 없으면 null (요소의 텍스트)
 */
record RowPath(int ups, List<Step> steps, String attribute) {

  private static final String NAME = "[\\p{L}_][\\p{L}\\p{N}_.-]*";
  private static final Pattern STEP =
      Pattern.compile("(" + NAME + ")(?:\\[@(" + NAME + ")=([^\\[\\]'\"]+)])?");
  private static final Pattern ATTRIBUTE = Pattern.compile("@(" + NAME + ")");

  /**
   * @param attribute 조건의 속성 이름, 조건이 없으면 null
   */
  record Step(String name, String attribute, String value) {}

  /** 행 요소의 절대 경로: {@code /A/B/C} */
  static Optional<List<Step>> parseRow(String path) {
    String p = path.startsWith("/") ? path.substring(1) : path;
    return parse(p)
        .filter(r -> r.ups() == 0 && r.attribute() == null && !r.steps().isEmpty())
        .map(RowPath::steps);
  }

  /** 행 요소에서 출발하는 컬럼 경로 */
  static Optional<RowPath> parse(String path) {
    int ups = 0;
    String p = path;
    while (p.startsWith("../")) {
      ups++;
      p = p.substring(3);
    }
    List<Step> steps = new ArrayList<>();
    int pos = 0;
    while (pos < p.length()) {
      Matcher a = ATTRIBUTE.matcher(p).region(pos, p.length());
      if (a.matches()) {
        return Optional.of(new RowPath(ups, List.copyOf(steps), a.group(1)));
      }
      Matcher m = STEP.matcher(p).region(pos, p.length());
      if (!m.lookingAt()) {
        return Optional.empty();
      }
      steps.add(new Step(m.group(1), m.group(2), m.group(3)));
      pos = m.end();
      if (pos == p.length()) {
        return Optional.of(new RowPath(ups, List.copyOf(steps), null));
      }
      if (p.charAt(pos++) != '/') {
        return Optional.empty();
      }
    }
    return Optional.empty();
  }
}
