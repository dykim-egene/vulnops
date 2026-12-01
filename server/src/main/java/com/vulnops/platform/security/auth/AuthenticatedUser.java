package com.vulnops.platform.security.auth;

import com.vulnops.tenant.TenantKey;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 테넌트 사용자 요청의 주체 (P-04 §5). 테넌트는 JWT의 {@code tenant} 클레임에서만 온다.
 *
 * @param roles Role 이름. 토큰이 아니라 DB에서 로드한 값 (권한 회수 즉시 반영)
 */
public record AuthenticatedUser(
    TenantKey tenant, UUID userSysId, String userName, UUID sessionId, Set<String> roles) {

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
