package com.vulnops.platform.script.api;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.graalvm.polyglot.HostAccess;

/**
 * Scripted REST {@code response}의 호스트 쪽 (P-10 §3.3). prelude가 JS 객체로 감싸 스크립트에 넘기고, 스크립트가 끝나면 디스패처가
 * 값을 읽어 HTTP 응답을 만든다. 스크립트에 공개하는 것은 {@link HostAccess.Export} 메서드뿐이다.
 */
public final class RestResponseHandle {

  /** 응답 본문(JSON 문자열) 상한 */
  public static final int MAX_BODY_CHARS = 1024 * 1024;

  private static final Pattern HEADER_NAME = Pattern.compile("[A-Za-z0-9-]{1,100}");
  private static final Set<String> ALLOWED_HEADERS = Set.of("location", "cache-control");

  private Integer status;
  private String bodyJson;
  private boolean bodySet;
  private Integer errorStatus;
  private String errorDetail;
  private final Map<String, String> headers = new LinkedHashMap<>();

  @HostAccess.Export
  public void setStatus(int code) {
    if (code < 200 || code > 599) {
      throw new ScriptApiException("response.setStatus: only 200 to 599 is allowed (" + code + ")");
    }
    status = code;
  }

  @HostAccess.Export
  public void setHeader(String name, String value) {
    if (name == null || !HEADER_NAME.matcher(name).matches()) {
      throw new ScriptApiException("response.setHeader: invalid header name");
    }
    String lower = name.toLowerCase(Locale.ROOT);
    if (!lower.startsWith("x-") && !ALLOWED_HEADERS.contains(lower)) {
      throw new ScriptApiException(
          "response.setHeader: only X-*, Location and Cache-Control can be set (" + name + ")");
    }
    if (value == null
        || value.length() > 2000
        || value.chars().anyMatch(c -> c < 0x20 || c == 0x7f)) {
      throw new ScriptApiException("response.setHeader: invalid header value");
    }
    headers.put(name, value);
  }

  /** prelude가 JSON.stringify한 값 (undefined·null → null) */
  @HostAccess.Export
  public void setBodyJson(String json) {
    if (json != null && json.length() > MAX_BODY_CHARS) {
      throw new ScriptApiException("response.setBody: response body exceeds 1 MiB");
    }
    bodyJson = json;
    bodySet = json != null;
  }

  @HostAccess.Export
  public void setError(int code, String detail) {
    if (code < 400 || code > 599) {
      throw new ScriptApiException("response.setError: only 400 to 599 is allowed (" + code + ")");
    }
    errorStatus = code;
    errorDetail = detail == null ? "" : detail.length() > 2000 ? detail.substring(0, 2000) : detail;
  }

  // ---------------------------------------------------------------- 디스패처용 (스크립트에 비공개)

  public Integer status() {
    return status;
  }

  public String bodyJson() {
    return bodyJson;
  }

  public boolean bodySet() {
    return bodySet;
  }

  public Integer errorStatus() {
    return errorStatus;
  }

  public String errorDetail() {
    return errorDetail;
  }

  public Map<String, String> headers() {
    return Map.copyOf(headers);
  }
}
