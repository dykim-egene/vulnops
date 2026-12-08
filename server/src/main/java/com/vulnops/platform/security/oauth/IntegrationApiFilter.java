package com.vulnops.platform.security.oauth;

import com.vulnops.common.MessageResolver;
import com.vulnops.common.Msg;
import com.vulnops.platform.rest.WsAccessService;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import com.vulnops.platform.security.auth.ClientInfo;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * OAuth 연계 토큰 요청 처리 (P-10 §5.4~§5.6): 허용 경로({@code /api/v1/table/**}, {@code /api/v1/x/**}) 검사,
 * allowed_ips 검사, 클라이언트별 rate limit, {@code sys_api_log} 기록. 세션 토큰(UI) 요청은 그대로 통과한다.
 *
 * <p>SecurityConfig가 Bearer 인증 필터 뒤에 직접 등록한다 (Bean으로 두면 서블릿 필터로도 등록되어 인증 전에 실행된다).
 */
public class IntegrationApiFilter extends OncePerRequestFilter {

  static final List<String> ALLOWED_PREFIXES =
      List.of("/api/v1/table/", "/api/v1/x/", "/api/v1/updateset/source/", "/api/v1/openapi/");

  /** ws_access 검사 대상: 경로의 다음 세그먼트가 테이블 이름 (P-10 §4.1) */
  static final List<String> TABLE_PREFIXES = List.of("/api/v1/table/", "/api/v1/openapi/table/");

  static final String PROP_DEFAULT_RATE = "vulnops.rest.rate_limit.default_per_minute";
  static final int FALLBACK_RATE = 600;
  public static final String REQUEST_ID = "X-Request-Id";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ApiRateLimiter limiter;
  private final ApiLogWriter apiLog;
  private final SystemPropertyService properties;
  private final WsAccessService wsAccess;
  private final MessageResolver messages;

  public IntegrationApiFilter(
      ApiRateLimiter limiter,
      ApiLogWriter apiLog,
      SystemPropertyService properties,
      WsAccessService wsAccess,
      MessageResolver messages) {
    this.limiter = limiter;
    this.apiLog = apiLog;
    this.properties = properties;
    this.wsAccess = wsAccess;
    this.messages = messages;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Optional<AuthenticatedUser> current = AuthenticatedUser.current();
    if (current.isEmpty() || !current.get().integration()) {
      chain.doFilter(request, response);
      return;
    }
    AuthenticatedUser user = current.get();
    AuthenticatedUser.OAuthClientRef client = user.oauthClient();
    long start = System.nanoTime();
    String requestId = UUID.randomUUID().toString();
    String path = request.getRequestURI();
    String ip = ClientInfo.from(request).ip();
    response.setHeader(REQUEST_ID, requestId);
    try {
      if (!allowedPath(path)) {
        problem(response, HttpStatus.FORBIDDEN, "FORBIDDEN", Msg.of("server.oauth.apiUnavailable"));
        return;
      }
      String table = tableOf(path);
      if (table != null && !wsAccess.allowed(user.tenant(), table)) {
        problem(
            response, HttpStatus.FORBIDDEN, "WS_ACCESS_DENIED", Msg.of("server.oauth.wsAccess"));
        return;
      }
      if (!client.allowedIps().allows(ip)) {
        problem(response, HttpStatus.FORBIDDEN, "FORBIDDEN", Msg.of("server.oauth.ipDenied"));
        return;
      }
      int limit =
          client.rateLimitPerMinute() != null ? client.rateLimitPerMinute() : defaultRate(user);
      ApiRateLimiter.Decision d =
          limiter.acquire("client:" + user.tenant().value() + ":" + client.sysId(), limit);
      response.setHeader("X-RateLimit-Limit", Integer.toString(d.limit()));
      response.setHeader("X-RateLimit-Remaining", Integer.toString(d.remaining()));
      response.setHeader("X-RateLimit-Reset", Long.toString(d.resetEpochSeconds()));
      if (!d.allowed()) {
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(d.retryAfterSeconds()));
        problem(
            response,
            HttpStatus.TOO_MANY_REQUESTS,
            "RATE_LIMITED",
            Msg.of("server.oauth.rateLimited"));
        return;
      }
      chain.doFilter(request, response);
    } finally {
      apiLog.submit(
          new ApiLogWriter.Entry(
              user.tenant(),
              client.sysId(),
              client.clientId(),
              user.userSysId(),
              apiType(path),
              request.getMethod(),
              path,
              response.getStatus(),
              (System.nanoTime() - start) / 1_000_000,
              ip,
              requestId));
    }
  }

  static boolean allowedPath(String path) {
    return path != null && ALLOWED_PREFIXES.stream().anyMatch(path::startsWith);
  }

  /** Table API·OpenAPI 경로의 테이블 이름 (그 밖은 null) */
  static String tableOf(String path) {
    for (String prefix : TABLE_PREFIXES) {
      if (path.startsWith(prefix)) {
        String rest = path.substring(prefix.length());
        int slash = rest.indexOf('/');
        String name = slash < 0 ? rest : rest.substring(0, slash);
        return name.isEmpty() ? null : name.toLowerCase(java.util.Locale.ROOT);
      }
    }
    return null;
  }

  static String apiType(String path) {
    if (path.startsWith("/api/v1/table/")) {
      return "table";
    }
    if (path.startsWith("/api/v1/x/")) {
      return "scripted";
    }
    return "other";
  }

  private int defaultRate(AuthenticatedUser user) {
    return properties
        .get(user.tenant(), PROP_DEFAULT_RATE)
        .map(SystemPropertyService.Property::value)
        .flatMap(v -> {
          try {
            int n = Integer.parseInt(v.trim());
            return n > 0 ? Optional.of(n) : Optional.empty();
          } catch (NumberFormatException e) {
            return Optional.empty();
          }
        })
        .orElse(FALLBACK_RATE);
  }

  private void problem(HttpServletResponse response, HttpStatus status, String code, Msg detail)
      throws IOException {
    // ApiExceptionHandler의 ProblemDetail과 같은 모양 (RFC 9457)
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("type", "about:blank");
    body.put("title", status.getReasonPhrase());
    body.put("status", status.value());
    body.put("detail", messages.resolve(detail));
    body.put("code", code);
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response.getWriter().write(JSON.writeValueAsString(body));
  }
}
