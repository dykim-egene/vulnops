package com.vulnops.platform.security.auth;

import java.util.Collection;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** 검증된 JWT로 만든 인증 객체. principal은 {@link AuthenticatedUser} 또는 {@link OperatorPrincipal}. */
final class PrincipalAuthentication extends AbstractAuthenticationToken {

  private final Object principal;
  private final Jwt jwt;

  PrincipalAuthentication(
      Object principal, Jwt jwt, Collection<? extends GrantedAuthority> authorities) {
    super(authorities);
    this.principal = principal;
    this.jwt = jwt;
    setAuthenticated(true);
  }

  @Override
  public Object getPrincipal() {
    return principal;
  }

  @Override
  public Object getCredentials() {
    return jwt;
  }

  @Override
  public String getName() {
    return principal instanceof AuthenticatedUser u
        ? u.userName()
        : ((OperatorPrincipal) principal).userName();
  }
}
