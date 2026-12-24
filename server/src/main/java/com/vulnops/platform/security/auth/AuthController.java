package com.vulnops.platform.security.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiResult;
import com.vulnops.common.Msg;
import com.vulnops.platform.security.role.RoleResolver;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantSite;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 테넌트 사용자 인증 API (P-04 §4, §8). login·refresh·logout은 공개 경로, 나머지는 access token 필요. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

  public static final String REFRESH_COOKIE = "vulnops_refresh";
  static final String COOKIE_PATH = "/api/v1/auth";

  private final LoginService loginService;
  private final SessionPrivilegeService privileges;
  private final RoleResolver roleResolver;
  private final TenantJdbc tenantJdbc;
  private final AuthProperties props;
  private final TenantSite site;
  private final List<String> allowedOrigins;

  public AuthController(
      LoginService loginService,
      SessionPrivilegeService privileges,
      RoleResolver roleResolver,
      TenantJdbc tenantJdbc,
      AuthProperties props,
      TenantSite site,
      @Value("${vulnops.cors.allowed-origins:}") List<String> allowedOrigins) {
    this.loginService = loginService;
    this.privileges = privileges;
    this.roleResolver = roleResolver;
    this.tenantJdbc = tenantJdbc;
    this.props = props;
    this.site = site;
    this.allowedOrigins = allowedOrigins.stream().map(String::trim).toList();
  }

  /** 이 주소의 고객 (P-04 §11.6). 주소만 해석하므로 그 테넌트가 있는지는 드러나지 않는다 */
  @GetMapping("/site")
  ApiResult<SiteResponse> site(HttpServletRequest request) {
    return ApiResult.of(new SiteResponse(site.tenantOf(request).orElse(null)));
  }

  @PostMapping("/login")
  ResponseEntity<ApiResult<TokenResponse>> login(
      @Valid @RequestBody LoginRequest body, HttpServletRequest request) {
    AuthTokens tokens =
        loginService.login(
            body.tenant(),
            body.userName(),
            body.password(),
            body.language(),
            ClientInfo.from(request));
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
      loginService.logout(refreshToken, ClientInfo.from(request));
    }
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString())
        .build();
  }

  @GetMapping("/me")
  ApiResult<MeResponse> me() {
    AuthenticatedUser user = currentUser();
    UserInfo info =
        loginService
            .userInfo(user.tenant(), user.userSysId())
            .orElseThrow(LoginService::invalidCredentials);
    // 가장 중에는 elevate할 수 없으므로 활성화 가능 목록을 비운다 (P-04 §8.3)
    Set<String> grantable =
        user.impersonating()
            ? Set.of()
            : tenantJdbc.inTenant(
                user.tenant(), jdbc -> roleResolver.grantedElevatedRoles(jdbc, user.userSysId()));
    List<ElevatedRole> elevated =
        grantable.stream()
            .sorted()
            .map(r -> new ElevatedRole(r, user.elevatedRoles().contains(r)))
            .toList();
    ImpersonatorInfo impersonator =
        user.impersonating()
            ? new ImpersonatorInfo(
                user.impersonator().userSysId().toString(), user.impersonator().userName())
            : null;
    return ApiResult.of(
        new MeResponse(
            user.impersonating() ? info.withLanguage(user.language()) : info,
            user.tenant().value(),
            new TreeSet<>(user.roles()),
            elevated,
            impersonator));
  }

  /** 본인 프로필 변경. 지금은 언어만. 가장 중에는 이 세션에만 적용한다 (P-19 §2.1) */
  @PatchMapping("/me")
  ApiResult<UserInfo> updateMe(@Valid @RequestBody UpdateMeRequest body) {
    return ApiResult.of(loginService.changeLanguage(currentUser(), body.language()));
  }

  /** 보유한 elevated Role을 이 세션에서 활성화 (P-04 §8.2) */
  @PostMapping("/elevate")
  ResponseEntity<Void> elevate(@Valid @RequestBody ElevateRequest body) {
    privileges.elevate(currentUser(), Set.copyOf(body.roles()));
    return ResponseEntity.noContent().build();
  }

  @DeleteMapping("/elevate")
  ResponseEntity<Void> dropElevation() {
    privileges.dropElevation(currentUser());
    return ResponseEntity.noContent().build();
  }

  /** admin이 다른 사용자로 가장 (P-04 §8.3). refresh 쿠키는 바꾸지 않는다 (같은 세션). */
  @PostMapping("/impersonate")
  ResponseEntity<ApiResult<TokenResponse>> impersonate(
      @Valid @RequestBody ImpersonateRequest body) {
    return accessOnly(privileges.impersonate(currentUser(), body.user()));
  }

  @PostMapping("/impersonate/end")
  ResponseEntity<ApiResult<TokenResponse>> endImpersonation() {
    return accessOnly(privileges.endImpersonation(currentUser()));
  }

  private static AuthenticatedUser currentUser() {
    return AuthenticatedUser.current().orElseThrow(LoginService::invalidCredentials);
  }

  private static ResponseEntity<ApiResult<TokenResponse>> accessOnly(
      SessionPrivilegeService.IssuedToken token) {
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            ApiResult.of(
                new TokenResponse(token.accessToken(), "Bearer", token.expiresIn(), token.user())));
  }

  /** 쿠키 기반 요청의 CSRF 방어: Origin이 있으면 CORS 허용 목록에 있어야 한다 (P-04 §4). */
  private void checkOrigin(HttpServletRequest request) {
    String origin = request.getHeader(HttpHeaders.ORIGIN);
    if (origin != null && !allowedOrigins.contains(origin)) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "ORIGIN_NOT_ALLOWED", Msg.of("server.auth.origin"));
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

  /**
   * @param tenant 환경 도메인이 없으면 null (로그인 화면에서 입력)
   */
  record SiteResponse(String tenant) {}

  /** 길이 제한: 지나치게 긴 비밀번호로 해시 비용을 키우는 요청 방지. */
  record LoginRequest(
      @NotBlank @Size(max = 30) String tenant,
      @JsonProperty("user_name") @NotBlank @Size(max = 100) String userName,
      @NotBlank @Size(max = 256) String password,
      @Size(max = 10) String language) {}

  /**
   * @param language null이면 테넌트 기본 언어, 가장 중이면 가장한 사용자의 언어
   */
  record UpdateMeRequest(@Size(max = 10) String language) {}

  record TokenResponse(
      @JsonProperty("access_token") String accessToken,
      @JsonProperty("token_type") String tokenType,
      @JsonProperty("expires_in") long expiresIn,
      UserInfo user) {}

  record ElevateRequest(@NotEmpty @Size(max = 20) List<@NotBlank @Size(max = 100) String> roles) {}

  record ImpersonateRequest(@NotNull UUID user) {}

  /**
   * @param elevatedRoles 활성화할 수 있는 elevated Role과 활성 여부
   * @param impersonator 가장 중이면 실제 사용자, 아니면 null
   */
  record MeResponse(
      UserInfo user,
      String tenant,
      Set<String> roles,
      @JsonProperty("elevated_roles") List<ElevatedRole> elevatedRoles,
      ImpersonatorInfo impersonator) {}

  record ElevatedRole(String name, boolean active) {}

  record ImpersonatorInfo(
      @JsonProperty("sys_id") String sysId, @JsonProperty("user_name") String userName) {}
}
