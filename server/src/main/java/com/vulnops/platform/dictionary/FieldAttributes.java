package com.vulnops.platform.dictionary;

import com.vulnops.common.Msg;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code sys_dictionary.attributes} (P-08 §4): {@code key=value} 쉼표 구분. 허용 키·값만 저장한다. 화면 동작은 이
 * 속성으로만 결정한다 (테이블 이름 분기 금지).
 */
public final class FieldAttributes {

  public static final String DEPENDENT = "dependent";
  public static final String WIDGET = "widget";
  public static final String SCRIPT_API = "script_api";

  /** script 타입 필드의 내용 종류 (P-20 §2). 없으면 javascript */
  public static final String LANGUAGE = "language";

  private static final Pattern ELEMENT = Pattern.compile("^[a-z][a-z0-9_]{0,79}$");
  private static final Set<String> WIDGETS = Set.of("table_name", "field_name");
  private static final Set<String> SCRIPT_APIS =
      Set.of("server", "client", "rest", "event", "page");
  private static final Set<String> LANGUAGES = Set.of("html", "css", "javascript");

  private FieldAttributes() {}

  /** 저장된 값 파싱. 형식이 틀린 항목은 건너뛴다 (저장 시 이미 검사됨). */
  public static Map<String, String> parse(String raw) {
    if (raw == null || raw.isBlank()) {
      return Map.of();
    }
    Map<String, String> out = new LinkedHashMap<>();
    for (String part : raw.split(",")) {
      int eq = part.indexOf('=');
      if (eq <= 0) {
        continue;
      }
      out.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
    }
    return Collections.unmodifiableMap(out);
  }

  /** 저장 전 검사. 오류 메시지 또는 empty. */
  public static Optional<Msg> validate(String raw) {
    if (raw == null || raw.isBlank()) {
      return Optional.empty();
    }
    Set<String> seen = new java.util.HashSet<>();
    for (String part : raw.split(",")) {
      int eq = part.indexOf('=');
      if (eq <= 0) {
        return Optional.of(Msg.of("server.dict.attributes.format", part.trim()));
      }
      String key = part.substring(0, eq).trim();
      String value = part.substring(eq + 1).trim();
      if (!seen.add(key)) {
        return Optional.of(Msg.of("server.dict.attributes.duplicate", key));
      }
      boolean ok =
          switch (key) {
            case DEPENDENT -> ELEMENT.matcher(value).matches();
            case WIDGET -> WIDGETS.contains(value);
            case SCRIPT_API -> SCRIPT_APIS.contains(value);
            case LANGUAGE -> LANGUAGES.contains(value);
            default -> false;
          };
      if (!ok) {
        return Optional.of(Msg.of("server.dict.attributes.notAllowed", key, value));
      }
    }
    return Optional.empty();
  }
}
