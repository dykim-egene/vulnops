package com.vulnops.platform.sla;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 측정을 시작할 때 고정하는 조건 (P-16 §5). 정의·시간표·휴일을 고쳐도 진행 중인 측정은 이 값을 쓴다.
 *
 * @param byField 날짜 필드가 곧 기한
 * @param seconds 목표 시간 (byField면 0)
 * @param thresholds 정의에 적은 기준점(%), 작은 것부터
 */
record SlaTerms(
    String name,
    String kind,
    boolean byField,
    long seconds,
    List<Integer> thresholds,
    WorkCalendar calendar) {

  static final JsonMapper JSON = JsonMapper.builder().build();
  static final int BREACH = 100;

  private static final int MAX_THRESHOLDS = 10;
  private static final int MAX_PERCENT = 200;

  /** "50, 75, 100". 잘못됐으면 null */
  static List<Integer> parseThresholds(String text) {
    if (text == null || text.isBlank()) {
      return List.of();
    }
    List<Integer> out = new ArrayList<>();
    for (String part : text.split(",", -1)) {
      String p = part.trim();
      if (!p.matches("\\d{1,3}")) {
        return null;
      }
      int v = Integer.parseInt(p);
      if (v < 1 || v > MAX_PERCENT) {
        return null;
      }
      out.add(v);
    }
    List<Integer> sorted = out.stream().distinct().sorted().toList();
    return sorted.size() > MAX_THRESHOLDS ? null : sorted;
  }

  /** 확인할 기준점. 초과(100)는 정의에 없어도 본다 */
  List<Integer> checkpoints() {
    List<Integer> out = new ArrayList<>(thresholds);
    if (!out.contains(BREACH)) {
      out.add(BREACH);
      out.sort(null);
    }
    return out;
  }

  String toJson() {
    ObjectNode n = JSON.createObjectNode();
    n.put("name", name);
    n.put("kind", kind);
    n.put("by_field", byField);
    n.put("seconds", seconds);
    ArrayNode t = n.putArray("thresholds");
    thresholds.forEach(t::add);
    if (calendar.hours() != null) {
      n.set("calendar", calendar.toJson());
    }
    return JSON.writeValueAsString(n);
  }

  static SlaTerms fromJson(String json) {
    JsonNode n = JSON.readTree(json);
    List<Integer> t = new ArrayList<>();
    n.path("thresholds").forEach(v -> t.add(v.asInt()));
    return new SlaTerms(
        n.path("name").asString(""),
        n.path("kind").asString(""),
        n.path("by_field").asBoolean(),
        n.path("seconds").asLong(),
        List.copyOf(t),
        WorkCalendar.fromJson(n.get("calendar")));
  }
}
