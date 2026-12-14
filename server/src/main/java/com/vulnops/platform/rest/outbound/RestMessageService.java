package com.vulnops.platform.rest.outbound;

import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.platform.security.oauth.ApiLogWriter;
import com.vulnops.tenant.TenantKey;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Outbound REST 메시지 실행 (P-10 §6.4~6.6): {@code scope.Name} + 함수 이름 → 템플릿 치환 → 자격증명 → {@link
 * OutboundHttpService}. 결과는 예외 대신 {@link Result}로 돌려준다 (스크립트의 {@code haveError()}). 호출마다 {@code
 * sys_api_log}에 {@code outbound}로 남긴다 (본문·헤더·쿼리스트링 없음).
 */
@Service
public class RestMessageService {

  public static final String PROP_ALLOWLIST = "vulnops.rest.outbound.allowlist";
  public static final String PROP_TIMEOUT = "vulnops.rest.outbound.timeout_ms";
  public static final String PROP_MAX_CALLS = "vulnops.rest.outbound.max_calls_per_execution";
  static final int DEFAULT_TIMEOUT_MS = 30_000;
  public static final int DEFAULT_MAX_CALLS = 10;

  private static final Pattern TEMPLATE = Pattern.compile("\\$\\{([A-Za-z0-9_.-]+)}");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ObjectProvider<RecordService> records;
  private final SystemPropertyService properties;
  private final CredentialResolver credentials;
  private final OutboundHttpService http;
  private final ApiLogWriter apiLog;
  private final SyslogWriter syslog;

  public RestMessageService(
      ObjectProvider<RecordService> records,
      SystemPropertyService properties,
      CredentialResolver credentials,
      OutboundHttpService http,
      ApiLogWriter apiLog,
      SyslogWriter syslog) {
    this.records = records;
    this.properties = properties;
    this.credentials = credentials;
    this.http = http;
    this.apiLog = apiLog;
    this.syslog = syslog;
  }

  /** 스크립트가 쌓은 요청 값 */
  public record Call(
      String api,
      String function,
      Map<String, String> params,
      Map<String, String> query,
      Map<String, String> headers,
      String body) {}

  /**
   * @param errorCode 실패 시 {@link OutboundException#code()} (성공이면 null, HTTP 4xx·5xx도 성공으로 본다)
   */
  public record Result(
      int status,
      String body,
      Map<String, List<String>> headers,
      String errorCode,
      String errorMessage) {

    public static Result error(String code, String message) {
      return new Result(0, "", Map.of(), code, message);
    }
  }

  private record Message(UUID sysId, String endpoint, String credentialAlias) {}

  private record Function(
      String method, String path, String query, String headers, String body, Integer timeoutMs) {}

  /**
   * @param maxTimeoutMs 호출 측 남은 시간 (스크립트 실행 시간 제한) — 함수·속성 값보다 작으면 이 값
   */
  public Result execute(RecordContext ctx, Call call, long maxTimeoutMs) {
    TenantKey tenant = ctx.tenant();
    long start = System.nanoTime();
    String method = "GET";
    String logPath = call.api();
    int status = 0;
    UUID messageId = null;
    try {
      Message message = message(tenant, call.api());
      messageId = message.sysId();
      Function fn = function(tenant, message, call.function());
      method = fn.method();
      Map<String, String> params = call.params();
      String path = expand(fn.path(), params, true);
      String endpoint = stripTrailingSlash(message.endpoint());
      if (!path.isEmpty() && !path.startsWith("/")) {
        path = "/" + path;
      }
      Map<String, String> query = new LinkedHashMap<>(templates(fn.query(), params, "query"));
      query.putAll(call.query());
      Map<String, String> headers = new LinkedHashMap<>(templates(fn.headers(), params, "headers"));
      headers.putAll(call.headers());
      String body = call.body() != null ? call.body() : expand(fn.body(), params, false);
      URI uri = uri(endpoint + path, query);
      logPath = (uri.getHost() == null ? "" : uri.getHost()) + nz(uri.getRawPath());
      // DNS 확인·토큰 발급·본 요청이 한 기한을 나눠 쓴다 (스크립트 남은 시간을 넘지 않도록)
      long deadline =
          System.nanoTime() + timeout(tenant, fn.timeoutMs(), maxTimeoutMs) * 1_000_000L;
      String allowlist = property(tenant, PROP_ALLOWLIST).orElse("");
      // 자격증명보다 먼저 대상 호스트를 검사한다 (차단될 호출에 토큰을 받거나 secret을 복호화하지 않도록)
      http.check(uri.toString(), allowlist);
      Optional<Map.Entry<String, String>> auth =
          credentials.header(tenant, message.credentialAlias(), uri.getHost(), allowlist, deadline);
      OutboundHttpService.Response res =
          http.execute(
              new OutboundHttpService.Request(
                  method,
                  uri,
                  headers,
                  body,
                  auth.orElse(null),
                  CredentialResolver.remainingMs(deadline),
                  allowlist));
      status = res.status();
      return new Result(res.status(), res.body(), res.headers(), null, null);
    } catch (OutboundException e) {
      syslog.write(
          tenant,
          ctx.actor(),
          List.of(
              new SyslogWriter.Entry(
                  SyslogWriter.Level.WARN,
                  "outbound:" + call.api(),
                  messageId == null ? null : "sys_rest_message",
                  messageId,
                  e.code() + ": " + e.getMessage())));
      return Result.error(e.code(), e.getMessage());
    } finally {
      apiLog.submit(
          new ApiLogWriter.Entry(
              tenant,
              null,
              null,
              ctx.userSysId(),
              "outbound",
              method,
              logPath,
              status,
              (System.nanoTime() - start) / 1_000_000,
              null,
              UUID.randomUUID().toString()));
    }
  }

  /** REST 메시지 함수의 HTTP 메서드 (워크플로우 REST 스텝의 재시도 판단, P-13 §7.3). 메시지·함수가 없으면 비어 있다. */
  public Optional<String> method(TenantKey tenant, String api, String function) {
    try {
      return Optional.ofNullable(function(tenant, message(tenant, api), function).method());
    } catch (OutboundException e) {
      return Optional.empty();
    }
  }

  private Message message(TenantKey tenant, String api) {
    int dot = api == null ? -1 : api.indexOf('.');
    if (dot <= 0 || dot == api.length() - 1) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.outbound.messageName"));
    }
    String scope = api.substring(0, dot);
    String name = api.substring(dot + 1);
    RecordContext system = RecordContext.system(tenant);
    UUID scopeId =
        rows(system, "sys_scope", "").stream()
            .filter(r -> scope.equals(r.get("scope")))
            .map(RecordData::sysId)
            .findFirst()
            .orElseThrow(() -> notFound(api));
    return rows(system, "sys_rest_message", "sys_scope=" + scopeId + "^active=true").stream()
        .filter(r -> name.equals(r.get("name")))
        .findFirst()
        .map(r ->
            new Message(r.sysId(), (String) r.get("endpoint"), (String) r.get("credential_alias")))
        .orElseThrow(() -> notFound(api));
  }

  private Function function(TenantKey tenant, Message message, String name) {
    return rows(
            RecordContext.system(tenant), "sys_rest_message_fn", "rest_message=" + message.sysId())
        .stream()
        .filter(r -> name != null && name.equals(r.get("name")))
        .findFirst()
        .map(r ->
            new Function(
                (String) r.get("http_method"),
                (String) r.get("path"),
                (String) r.get("query"),
                (String) r.get("headers"),
                (String) r.get("body"),
                r.get("timeout_ms") instanceof Number n ? n.intValue() : null))
        .orElseThrow(() ->
            new OutboundException(
                "INVALID_REQUEST", Msg.of("server.outbound.functionMissing", name)));
  }

  private List<RecordData> rows(RecordContext system, String table, String query) {
    EncodedQuery q =
        EncodedQuery.parse(query.isEmpty() ? "ORDERBYsys_id" : query + "^ORDERBYsys_id");
    return records
        .getObject()
        .query(system, table, q, RecordService.MAX_LIMIT, 0, DisplayMode.FALSE)
        .rows();
  }

  private int timeout(TenantKey tenant, Integer fnTimeout, long maxTimeoutMs) {
    long t =
        fnTimeout != null && fnTimeout > 0
            ? fnTimeout
            : property(tenant, PROP_TIMEOUT)
                .map(RestMessageService::parseInt)
                .orElse(DEFAULT_TIMEOUT_MS);
    t = Math.min(t, OutboundHttpService.MAX_TIMEOUT_MS);
    t = Math.min(t, maxTimeoutMs);
    if (t <= 0) {
      throw new OutboundException("TIMEOUT", Msg.of("server.outbound.scriptDeadline"));
    }
    return (int) t;
  }

  public int maxCalls(TenantKey tenant) {
    return property(tenant, PROP_MAX_CALLS)
        .map(RestMessageService::parseInt)
        .filter(n -> n > 0)
        .orElse(DEFAULT_MAX_CALLS);
  }

  private Optional<String> property(TenantKey tenant, String name) {
    return properties.get(tenant, name).map(SystemPropertyService.Property::value);
  }

  private static int parseInt(String s) {
    try {
      return Integer.parseInt(s.trim());
    } catch (RuntimeException e) {
      return -1;
    }
  }

  /** {@code ${name}} 치환. URL 부분(path·query)은 값을 인코딩한다. 없는 파라미터는 빈 문자열 */
  static String expand(String template, Map<String, String> params, boolean urlEncode) {
    if (template == null || template.isEmpty()) {
      return "";
    }
    Matcher m = TEMPLATE.matcher(template);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String v = params.getOrDefault(m.group(1), "");
      m.appendReplacement(out, Matcher.quoteReplacement(urlEncode ? encode(v) : v));
    }
    m.appendTail(out);
    return out.toString();
  }

  private static Map<String, String> templates(
      String json, Map<String, String> params, String what) {
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    JsonNode node;
    try {
      node = JSON.readTree(json);
    } catch (RuntimeException e) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.rest.jsonObjectNamed", what));
    }
    if (!node.isObject()) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.rest.jsonObjectNamed", what));
    }
    Map<String, String> out = new LinkedHashMap<>();
    for (Map.Entry<String, JsonNode> e : node.properties()) {
      out.put(e.getKey(), expand(e.getValue().asString(""), params, false));
    }
    return out;
  }

  static URI uri(String base, Map<String, String> query) {
    StringBuilder sb = new StringBuilder(base);
    boolean first = !base.contains("?");
    for (Map.Entry<String, String> e : query.entrySet()) {
      sb.append(first ? '?' : '&')
          .append(encode(e.getKey()))
          .append('=')
          .append(encode(nz(e.getValue())));
      first = false;
    }
    try {
      return URI.create(sb.toString());
    } catch (IllegalArgumentException e) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.url.format"));
    }
  }

  private static String encode(String v) {
    return URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static String stripTrailingSlash(String s) {
    String v = nz(s).trim();
    while (v.endsWith("/")) {
      v = v.substring(0, v.length() - 1);
    }
    return v;
  }

  private static String nz(String s) {
    return s == null ? "" : s;
  }

  private static OutboundException notFound(String api) {
    return new OutboundException("INVALID_REQUEST", Msg.of("server.outbound.messageMissing", api));
  }
}
