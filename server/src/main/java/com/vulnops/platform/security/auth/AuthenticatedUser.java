package com.vulnops.platform.security.auth;

import com.vulnops.platform.security.oauth.IpAllowList;
import com.vulnops.tenant.TenantKey;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 테넌트 사용자 요청의 주체 (P-04 §5). 테넌트는 JWT의 {@code tenant} 클레임에서만 온다.
 *
 * @param userSysId 유효 사용자. Impersonate 중이면 대상 사용자 (P-04 §8.3)
 * @param roles 유효 Role 이름 (P-04 §8.1). 토큰이 아니라 DB에서 로드한 값 (권한 회수 즉시 반영)
 * @param elevatedRoles 이 세션에서 활성화한 elevated Role
 * @param impersonator Impersonate 중이면 실제 로그인 사용자, 아니면 null
 * @param sessionId 로그인 세션. OAuth 연계 주체는 null (P-10 §5.4)
 * @param oauthClient OAuth Client Credentials 토큰 주체면 그 클라이언트, 아니면 null (P-10 §5.4)
 * @param language 유효 사용자의 {@code sys_user.language}, 정하지 않았으면 null (P-19 §2)
 * @param timeZone 유효 사용자의 {@code sys_user.time_zone}, 정하지 않았으면 null (P-19 §4.1)
 */
public record AuthenticatedUser(
    TenantKey tenant,
    UUID userSysId,
    String userName,
    UUID sessionId,
    Set<String> roles,
    Set<String> elevatedRoles,
    Impersonator impersonator,
    OAuthClientRef oauthClient,
    String language,
    String timeZone) {

  /** Impersonate를 시작한 실제 사용자 */
  public record Impersonator(UUID userSysId, String userName) {}

  /**
   * 토큰을 발급받은 OAuth 클라이언트 (P-10 §5.4).
   *
   * @param rateLimitPerMinute 클라이언트 값. null이면 시스템 속성 기본값
   */
  public record OAuthClientRef(
      UUID sysId, String clientId, IpAllowList allowedIps, Integer rateLimitPerMinute) {}

  /** OAuth 연계 토큰 주체 여부 */
  public boolean integration() {
    return oauthClient != null;
  }

  public boolean impersonating() {
    return impersonator != null;
  }

  public boolean hasRole(String role) {
    return roles.contains(role);
  }

  /** 현재 요청의 테넌트 사용자. 운영자 요청·미인증이면 비어 있다. */
  public static Optional<AuthenticatedUser> current() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null && auth.getPrincipal() instanceof AuthenticatedUser user) {
      return Optional.of(user);
    }
    return Optional.empty();
  }
}
