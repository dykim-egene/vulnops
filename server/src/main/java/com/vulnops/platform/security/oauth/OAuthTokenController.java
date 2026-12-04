package com.vulnops.platform.security.oauth;

import com.vulnops.platform.security.auth.AuthProperties;
import com.vulnops.platform.security.auth.ClientInfo;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /oauth/token} — OAuth 2.0 Client Credentials (P-10 §5.3, RFC 6749 §4.4). 응답은 RFC 6749
 * 형식이라 {@code {result}} 래퍼·RFC 9457을 쓰지 않는다 (P-10 결정 로그). 요청 본문·secret은 로그에 남기지 않는다.
 */
@RestController
public class OAuthTokenController {

  static final String GRANT_TYPE = "client_credentials";
  private static final String BASIC = "Basic ";

  private final OAuthTokenService tokens;
  private final ApiRateLimiter limiter;
  private final ApiLogWriter apiLog;
  private final int rateLimit;
  private final int ipRateLimit;

  public OAuthTokenController(
      OAuthTokenService tokens, ApiRateLimiter limiter, ApiLogWriter apiLog, AuthProperties props) {
    this.tokens = tokens;
    this.limiter = limiter;
    this.apiLog = apiLog;
    this.rateLimit = props.oauthTokenRateLimitPerMinute();
    this.ipRateLimit = props.oauthTokenIpRateLimitPerMinute();
  }

  private record Credentials(String clientId, String secret) {}

  @PostMapping("/oauth/token")
  public ResponseEntity<Map<String, Object>> token(HttpServletRequest request) {
    long start = System.nanoTime();
    String ip = ClientInfo.from(request).ip();
    String query = request.getQueryString();
    if (query != null && (query.contains("client_secret") || query.contains("client_id"))) {
      // 자격증명을 URL에 담지 않는다 (RFC 6749 §2.3.1)
      return error(HttpStatus.BAD_REQUEST, "invalid_request");
    }
    String grantType = request.getParameter("grant_type");
    if (grantType == null || grantType.isEmpty()) {
      return error(HttpStatus.BAD_REQUEST, "invalid_request");
    }
    if (!GRANT_TYPE.equals(grantType)) {
      return error(HttpStatus.BAD_REQUEST, "unsupported_grant_type");
    }
    String scope = request.getParameter("scope");
    if (scope != null && !scope.isBlank()) {
      // scopes 미도입: 권한은 연계 사용자 Role + ACL (P-10 §5.1)
      return error(HttpStatus.BAD_REQUEST, "invalid_scope");
    }
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    String bodyId = request.getParameter("client_id");
    String bodySecret = request.getParameter("client_secret");
    boolean basic = header != null && header.regionMatches(true, 0, BASIC, 0, BASIC.length());
    if (basic && (bodyId != null || bodySecret != null)) {
      return error(HttpStatus.BAD_REQUEST, "invalid_request");
    }
    Credentials c = basic ? basic(header) : new Credentials(bodyId, bodySecret);
    if (c == null || isBlank(c.clientId()) || isBlank(c.secret())) {
      return invalidClient();
    }

    // IP 단위 제한을 먼저 — client_id를 바꿔 가며 (IP, client_id) 창을 새로 여는 요청도 막는다
    ApiRateLimiter.Decision byIp = limiter.acquire("oauth-token-ip:" + ip, ipRateLimit);
    ApiRateLimiter.Decision d =
        byIp.allowed()
            ? limiter.acquire("oauth-token:" + ip + ":" + truncate(c.clientId()), rateLimit)
            : byIp;
    if (!d.allowed()) {
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
          .header(HttpHeaders.RETRY_AFTER, Long.toString(d.retryAfterSeconds()))
          .cacheControl(CacheControl.noStore())
          .body(Map.of("error", "too_many_requests"));
    }

    OAuthTokenService.Outcome o = tokens.issue(c.clientId(), c.secret(), ip);
    ResponseEntity<Map<String, Object>> response =
        o.success()
            ? ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("Pragma", "no-cache")
                .body(OAuthTokenService.tokenResponse(o))
            : invalidClient();
    if (o.tenant() != null) {
      apiLog.submit(
          new ApiLogWriter.Entry(
              o.tenant(),
              o.clientSysId(),
              c.clientId(),
              o.userId(),
              "token",
              request.getMethod(),
              request.getRequestURI(),
              response.getStatusCode().value(),
              (System.nanoTime() - start) / 1_000_000,
              ip,
              UUID.randomUUID().toString()));
    }
    return response;
  }

  /** {@code Basic base64(urlencode(id):urlencode(secret))} (RFC 6749 §2.3.1). 형식이 틀리면 null. */
  private static Credentials basic(String header) {
    try {
      String decoded =
          new String(
              Base64.getDecoder().decode(header.substring(BASIC.length()).trim()),
              StandardCharsets.UTF_8);
      int colon = decoded.indexOf(':');
      if (colon < 0) {
        return null;
      }
      return new Credentials(
          URLDecoder.decode(decoded.substring(0, colon), StandardCharsets.UTF_8),
          URLDecoder.decode(decoded.substring(colon + 1), StandardCharsets.UTF_8));
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static ResponseEntity<Map<String, Object>> invalidClient() {
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        .header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"vulnops\"")
        .cacheControl(CacheControl.noStore())
        .body(Map.of("error", "invalid_client"));
  }

  private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code) {
    return ResponseEntity.status(status)
        .cacheControl(CacheControl.noStore())
        .body(Map.of("error", code));
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }

  /** 제한 키 길이 상한 (client_id는 최대 128자) */
  private static String truncate(String clientId) {
    return clientId.length() > 128 ? clientId.substring(0, 128) : clientId;
  }
}
