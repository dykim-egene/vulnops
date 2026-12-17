package com.vulnops.platform.importset;

import com.vulnops.common.Msg;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/** 해석기가 읽은 행을 모은다: 공백 제거, 행 나누기, 저장할 수 없는 문자와 상한 검사 (P-14 §4). 상한을 넘으면 파일 전체를 거부한다. */
final class RowCollector {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ImportProperties limits;
  private final String splitColumn;
  private final List<ParsedRow> rows = new ArrayList<>();
  private long totalBytes;
  private int number;

  RowCollector(ImportProperties limits, String splitColumn) {
    this.limits = limits;
    this.splitColumn = splitColumn;
  }

  /** 다음 원본 행. 값이 없는 컬럼은 null이나 빈 문자열로 넘긴다 */
  void add(Map<String, String> values, Msg error) {
    number++;
    Map<String, String> clean = new LinkedHashMap<>();
    values.forEach((k, v) -> clean.put(k, check(v == null ? "" : v.strip())));
    List<String> parts = error == null && splitColumn != null ? split(clean) : List.of();
    if (parts.size() < 2) {
      if (parts.size() == 1) {
        clean.put(splitColumn, parts.getFirst());
      }
      store(clean, error);
      return;
    }
    for (String part : parts) {
      clean.put(splitColumn, part);
      store(clean, null);
    }
  }

  List<ParsedRow> rows() {
    return rows;
  }

  /** 값 하나가 상한을 넘었는지. 해석기가 값을 모으는 중에도 부른다 */
  void checkLength(long chars) {
    if (chars > limits.maxValueKb() * 1024L) {
      throw ImportErrors.limit(
          Msg.of("server.import.valueTooLong", number + 1, limits.maxValueKb()));
    }
  }

  private List<String> split(Map<String, String> values) {
    Set<String> parts = new LinkedHashSet<>();
    for (String p : values.getOrDefault(splitColumn, "").split("[\\r\\n,;]+")) {
      if (!p.isBlank()) {
        parts.add(p.strip());
      }
    }
    return List.copyOf(parts);
  }

  private void store(Map<String, String> values, Msg error) {
    if (rows.size() >= limits.maxRows()) {
      throw ImportErrors.limit(Msg.of("server.import.rowsTooMany", limits.maxRows()));
    }
    byte[] json = JSON.writeValueAsBytes(values);
    totalBytes += json.length;
    if (totalBytes > limits.maxTotalMb() * 1024L * 1024) {
      throw ImportErrors.limit(Msg.of("server.import.totalTooLarge", limits.maxTotalMb()));
    }
    rows.add(new ParsedRow(number, json, error));
  }

  /** 크기와, jsonb에 넣을 수 없는 문자(NUL, 짝이 없는 서로게이트) */
  private String check(String value) {
    long bytes = 0;
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      if (Character.isHighSurrogate(c)
          && i + 1 < value.length()
          && Character.isLowSurrogate(value.charAt(i + 1))) {
        bytes += 4;
        i++;
      } else if (c == 0 || Character.isSurrogate(c)) {
        throw ImportErrors.parse(Msg.of("server.import.character", number));
      } else {
        bytes += c < 0x80 ? 1 : c < 0x800 ? 2 : 3;
      }
    }
    if (bytes > limits.maxValueKb() * 1024L) {
      throw ImportErrors.limit(Msg.of("server.import.valueTooLong", number, limits.maxValueKb()));
    }
    return value;
  }
}
