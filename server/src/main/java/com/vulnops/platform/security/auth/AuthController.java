package com.vulnops.platform.security.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 테넌트 사용자 인증 API (P-04 §4). login·refresh·logout은 공개 경로, me는 access token 필요. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

  public static final String REFRESH_COOKIE = "vulnops_refresh";
  static final String COOKIE_PATH = "/api/v1/auth";

  private final LoginService loginService;
  private final AuthProperties props;
  private final List<String> allowedOrigins;

  public AuthController(
      LoginService loginService,
      AuthProperties props,
      @Value("${vulnops.cors.allowed-origins:}") List<String> allowedOrigins) {
    this.loginService = loginService;
    this.props = props;
    this.allowedOrigins = allowedOrigins.stream().map(String::trim).toList();
  }

  @PostMapping("/login")
  ResponseEntity<ApiResult<TokenResponse>> login(
      @Valid @RequestBody LoginRequest body, HttpServletRequest request) {
    AuthTokens tokens =
        loginService.login(
            body.tenant(), body.userName(), body.password(), ClientInfo.from(request));
    return withRefreshCookie(tokens);
  }

  @PostMapping("/refresh")
  ResponseEntity<ApiResult<TokenResponse>> refresh(
      @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
      HttpServletRequest request) {
    checkOrigin(request);
    if (refreshToken == null) {
      throw LoginService.invalidCredentials();
    }
    return withRefreshCookie(loginService.refresh(refreshToken, ClientInfo.from(request)));
  }

  @PostMapping("/logout")
  ResponseEntity<Void> logout(
      @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
      HttpServletRequest request) {
    checkOrigin(request);
    if (refreshToken != null) {
      loginService.logout(refreshToken);
    }
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString())
        .build();
  }

  @GetMapping("/me")
  ApiResult<MeResponse> me() {
    AuthenticatedUser user =
        AuthenticatedUser.current().orElseThrow(LoginService::invalidCredentials);
    UserInfo info =
        loginService
            .userInfo(user.tenant(), user.userSysId())
            .orElseThrow(LoginService::invalidCredentials);
    return ApiResult.of(new MeResponse(info, user.tenant().value(), new TreeSet<>(user.roles())));
  }

  /** 쿠키 기반 요청의 CSRF 방어: Origin이 있으면 CORS 허용 목록에 있어야 한다 (P-04 §4). */
  private void checkOrigin(HttpServletRequest request) {
    String origin = request.getHeader(HttpHeaders.ORIGIN);
    if (origin != null && !allowedOrigins.contains(origin)) {
      throw new ApiException(HttpStatus.FORBIDDEN, "ORIGIN_NOT_ALLOWED", "Origin not allowed");
    }
  }

  private ResponseEntity<ApiResult<TokenResponse>> withRefreshCookie(AuthTokens tokens) {
    return ResponseEntity.ok()
        .header(
            HttpHeaders.SET_COOKIE, cookie(tokens.refreshToken(), props.refreshTtl()).toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            ApiResult.of(
                new TokenResponse(
                    tokens.accessToken(), "Bearer", tokens.expiresIn(), tokens.user())));
  }

  private ResponseCookie cookie(String value, Duration maxAge) {
    return ResponseCookie.from(REFRESH_COOKIE, value)
        .httpOnly(true)
        .secure(props.cookieSecure())
        .sameSite("Strict")
        .path(COOKIE_PATH)
        .maxAge(maxAge)
        .build();
  }

  /** 길이 제한: 지나치게 긴 비밀번호로 해시 비용을 키우는 요청 방지. */
  record LoginRequest(
      @NotBlank @Size(max = 30) String tenant,
      @JsonProperty("user_name") @NotBlank @Size(max = 100) String userName,
      @NotBlank @Size(max = 256) String password) {}

  record TokenResponse(
      @JsonProperty("access_token") String accessToken,
      @JsonProperty("token_type") String tokenType,
      @JsonProperty("expires_in") long expiresIn,
      UserInfo user) {}

  record MeResponse(UserInfo user, String tenant, Set<String> roles) {}
}
