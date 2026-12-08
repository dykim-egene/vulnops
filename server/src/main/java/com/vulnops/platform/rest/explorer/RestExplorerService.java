package com.vulnops.platform.rest.explorer;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.security.acl.AclEngine;
import com.vulnops.platform.security.oauth.OAuthTokenService;
import com.vulnops.tenant.TenantSite;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.classic.RequestFailedException;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.net.URIAuthority;
import org.apache.hc.core5.util.Timeout;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * REST API Explorer 실행기 (P-10 §4.3). 서버가 자기 자신({@code http://127.0.0.1:{port}}, 사용자가 바꿀 수 없음)으로
 * HTTP 요청을 보내 보안 필터·ACL·rate limit·호출 로그가 실제 호출과 같게 적용되게 한다. 대상은 Table API와 Scripted REST만이고, 인증은
 * runAs로만 정한다 (Authorization·Cookie·Host·Forwarded 계열 헤더 금지). 환경 도메인이 있으면 Host는 호출자 테넌트의 고객 주소다
 * (P-04 §11.4).
 */
@Service
public class RestExplorerService {

  public static final String ROLE = "rest_api_explorer";
  static final String SECURITY_ADMIN = "security_admin";
  static final String RUN_AS_CLIENT = "oauth_client:";
  static final int MAX_REQUEST_BODY = 1024 * 1024;
  static final int MAX_RESPONSE_BODY = 1024 * 1024;
  static final Duration TIMEOUT = Duration.ofSeconds(30);
  static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
  static final List<String> TARGETS = List.of("/api/v1/table/", "/api/v1/x/");
  private static final Pattern PATH = Pattern.compile("^/[A-Za-z0-9_\\-./{}%~]{1,1023}$");
  private static final Pattern HEADER_NAME = Pattern.compile("^[A-Za-z0-9!#$&'*+.^_`|~-]{1,100}$");
  private static final Set<String> FORBIDDEN_HEADERS =
      Set.of(
          "authorization",
          "cookie",
          "host",
          "content-length",
          "transfer-encoding",
          "connection",
          "forwarded",
          "expect",
          "upgrade",
          "te",
          "proxy-authorization");
  private static final Set<String> HIDDEN_RESPONSE_HEADERS = Set.of("set-cookie");

  /** 실행 요청. query·headers 값은 문자열 */
  public record Request(
      String method,
      String path,
      Map<String, String> query,
      Map<String, String> headers,
      String body,
      String runAs) {}

  /** 실행 결과. body는 {@link #MAX_RESPONSE_BODY}까지 */
  public record Result(
      int status,
      Map<String, String> headers,
      String body,
      boolean truncated,
      long durationMs,
      String runAs) {}

  private final OAuthTokenService oauth;
  private final SyslogWriter syslog;
  private final TenantSite site;
  private final CloseableHttpClient http =
      HttpClients.custom()
          .setConnectionManager(
              PoolingHttpClientConnectionManagerBuilder.create()
                  .setDefaultConnectionConfig(
                      ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(5)).build())
                  .setMaxConnTotal(100)
                  .setMaxConnPerRoute(100)
                  .build())
          .setDefaultRequestConfig(
              RequestConfig.custom().setResponseTimeout(Timeout.of(TIMEOUT)).build())
          .setConnectionReuseStrategy((request, response, context) -> false)
          .disableRedirectHandling()
          .disableCookieManagement()
          .disableAutomaticRetries()
          .disableContentCompression()
          .disableAuthCaching()
          .build();
  private volatile int port = -1;

  public RestExplorerService(OAuthTokenService oauth, SyslogWriter syslog, TenantSite site) {
    this.oauth = oauth;
    this.syslog = syslog;
    this.site = site;
  }

  @PreDestroy
  void close() throws IOException {
    http.close();
  }

  @EventListener
  void onWebServer(WebServerInitializedEvent event) {
    // 관리 포트 등 별도 컨텍스트가 아닌 주 웹 서버만
    if (event.getApplicationContext().getParent() == null || port < 0) {
      port = event.getWebServer().getPort();
    }
  }

  public static void requireExplorer(RecordContext ctx) {
    if (!ctx.hasRole(AclEngine.ADMIN) && !ctx.hasRole(ROLE)) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "FORBIDDEN", Msg.of("server.rest.explorer.role"));
    }
  }

  /**
   * @param callerAuthorization 현재 요청의 Authorization 헤더 (runAs가 비었을 때 그대로 전달)
   */
  public Result execute(RecordContext ctx, Request req, String callerAuthorization) {
    requireExplorer(ctx);
    String method = req.method() == null ? "" : req.method().toUpperCase(Locale.ROOT);
    if (!METHODS.contains(method)) {
      throw bad("INVALID_METHOD", Msg.of("server.rest.method.unsupported"));
    }
    String path = checkPath(req.path());
    String body = req.body() == null || req.body().isEmpty() ? null : req.body();
    if (body != null && body.getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST_BODY) {
      throw bad("BODY_TOO_LARGE", Msg.of("server.rest.explorer.bodyTooLarge"));
    }
    Auth auth = authorization(ctx, req.runAs(), callerAuthorization);
    if (port <= 0) {
      throw new ApiException(
          HttpStatus.SERVICE_UNAVAILABLE,
          "EXPLORER_UNAVAILABLE",
          Msg.of("server.rest.explorer.noPort"));
    }

    HttpHost self = new HttpHost("http", "127.0.0.1", port);
    HttpUriRequestBase request =
        new HttpUriRequestBase(method, URI.create(self.toURI() + path + queryString(req.query())));
    site.hostOf(ctx.tenant()).ifPresent(host -> request.setAuthority(new URIAuthority(host)));
    request.setHeader("Authorization", auth.header());
    request.setHeader("Accept", "application/json");
    if (req.headers() != null) {
      req.headers().forEach((k, v) -> checkHeader(k, v).ifPresent(h -> request.setHeader(h, v)));
    }
    if (body != null) {
      if (!request.containsHeader("Content-Type")) {
        request.setHeader("Content-Type", "application/json");
      }
      request.setEntity(new ByteArrayEntity(body.getBytes(StandardCharsets.UTF_8), null));
    }

    long start = System.nanoTime();
    try {
      return http.execute(
          self,
          request,
          response -> {
            byte[] bytes = read(response.getEntity());
            Map<String, String> headers = new TreeMap<>();
            for (Header h : response.getHeaders()) {
              String name = h.getName().toLowerCase(Locale.ROOT);
              if (!HIDDEN_RESPONSE_HEADERS.contains(name)) {
                headers.merge(name, h.getValue(), (a, b) -> a + ", " + b);
              }
            }
            return new Result(
                response.getCode(),
                headers,
                new String(
                    bytes, 0, Math.min(bytes.length, MAX_RESPONSE_BODY), StandardCharsets.UTF_8),
                bytes.length > MAX_RESPONSE_BODY,
                elapsed(start),
                auth.label());
          });
    } catch (RequestFailedException e) {
      throw new ApiException(
          HttpStatus.BAD_GATEWAY,
          "EXPLORER_CONNECTION",
          Msg.of("server.rest.explorer.interrupted"));
    } catch (IOException e) {
      throw new ApiException(
          HttpStatus.BAD_GATEWAY, "EXPLORER_CONNECTION", Msg.of("server.rest.explorer.failed"));
    }
  }

  /** 잘렸는지 알 수 있게 상한보다 1바이트 더 읽는다 */
  private static byte[] read(HttpEntity entity) throws IOException {
    if (entity == null) {
      return new byte[0];
    }
    try (InputStream in = entity.getContent()) {
      return in == null ? new byte[0] : in.readNBytes(MAX_RESPONSE_BODY + 1);
    }
  }

  private record Auth(String header, String label) {}

  private Auth authorization(RecordContext ctx, String runAs, String callerAuthorization) {
    if (runAs == null || runAs.isBlank()) {
      if (callerAuthorization == null || !callerAuthorization.startsWith("Bearer ")) {
        throw new ApiException(
            HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", Msg.of("server.auth.unauthorized"));
      }
      return new Auth(callerAuthorization, ctx.actor());
    }
    if (!runAs.startsWith(RUN_AS_CLIENT)) {
      throw bad("INVALID_RUN_AS", Msg.of("server.rest.explorer.runAs"));
    }
    // 다른 주체로 실행 = 권한 위임: admin + 활성화된 security_admin만 (P-10 §4.3)
    if (!ctx.hasRole(AclEngine.ADMIN) || !ctx.hasRole(SECURITY_ADMIN)) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "FORBIDDEN", Msg.of("server.rest.explorer.runAsRole"));
    }
    UUID sysId;
    try {
      sysId = UUID.fromString(runAs.substring(RUN_AS_CLIENT.length()));
    } catch (IllegalArgumentException e) {
      throw bad("INVALID_RUN_AS", Msg.of("server.rest.explorer.clientId"));
    }
    OAuthTokenService.RunAs token =
        oauth
            .runAsToken(ctx.tenant(), sysId)
            .orElseThrow(
                () -> bad("INVALID_RUN_AS", Msg.of("server.rest.explorer.clientUnusable")));
    syslog.write(
        ctx.tenant(),
        ctx.actor(),
        List.of(
            new SyslogWriter.Entry(
                SyslogWriter.Level.INFO,
                "rest_explorer",
                "sys_oauth_client",
                sysId,
                "REST API Explorer run as OAuth client " + token.clientId())));
    return new Auth(
        "Bearer " + token.accessToken(), token.userName() + " (" + token.clientId() + ")");
  }

  static String checkPath(String path) {
    if (path == null
        || !PATH.matcher(path).matches()
        || TARGETS.stream().noneMatch(path::startsWith)) {
      throw bad("INVALID_PATH", Msg.of("server.rest.explorer.path"));
    }
    String lower = path.toLowerCase(Locale.ROOT);
    if (path.contains("//")
        || path.contains("/./")
        || path.contains("/../")
        || path.endsWith("/.")
        || path.endsWith("/..")
        || lower.contains("%2e")
        || lower.contains("%2f")
        || lower.contains("%5c")
        || path.contains("{")
        || path.contains("}")) {
      throw bad("INVALID_PATH", Msg.of("server.rest.explorer.pathChars"));
    }
    return path;
  }

  static java.util.Optional<String> checkHeader(String name, String value) {
    if (name == null || !HEADER_NAME.matcher(name).matches()) {
      throw bad("INVALID_HEADER", Msg.of("server.rest.header.name"));
    }
    String lower = name.toLowerCase(Locale.ROOT);
    if (FORBIDDEN_HEADERS.contains(lower) || lower.startsWith("x-forwarded-")) {
      throw bad("FORBIDDEN_HEADER", Msg.of("server.rest.explorer.headerForbidden", name));
    }
    if (value == null
        || value.length() > 4000
        || value.indexOf('\r') >= 0
        || value.indexOf('\n') >= 0) {
      throw bad("INVALID_HEADER", Msg.of("server.rest.explorer.headerValue", name));
    }
    return java.util.Optional.of(name);
  }

  static String queryString(Map<String, String> query) {
    if (query == null || query.isEmpty()) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    for (Map.Entry<String, String> e : new LinkedHashMap<>(query).entrySet()) {
      if (e.getKey() == null || e.getKey().isBlank()) {
        continue;
      }
      sb.append(sb.isEmpty() ? '?' : '&')
          .append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
          .append('=')
          .append(
              URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), StandardCharsets.UTF_8));
    }
    return sb.toString();
  }

  private static long elapsed(long start) {
    return Duration.ofNanos(System.nanoTime() - start).toMillis();
  }

  static ApiException bad(String code, Msg message) {
    return new ApiException(HttpStatus.BAD_REQUEST, code, message);
  }
}
