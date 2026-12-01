package com.vulnops.platform.security.auth;

import com.vulnops.tenant.TenantKey;
import java.util.List;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * 검증된 JWT → 인증 주체 (P-04 §5). aud로 테넌트 사용자와 운영자를 구분하고, 세션·사용자 상태를 DB로 다시 확인한다. 실패하면 401.
 *
 * <p>권한: 테넌트 사용자 {@code ROLE_TENANT_USER}, 운영자 {@code ROLE_PLATFORM_OPERATOR}. 테넌트 Role(admin 등)은
 * {@link AuthenticatedUser#roles()}로만 다루고 Spring 권한으로 섞지 않는다 (ACL 엔진이 판단).
 */
@Component
public class JwtPrincipalConverter implements Converter<Jwt, AbstractAuthenticationToken> {

  public static final String ROLE_TENANT_USER = "ROLE_TENANT_USER";
  public static final String ROLE_PLATFORM_OPERATOR = "ROLE_PLATFORM_OPERATOR";

  private final PrincipalService principals;
  private final OperatorAuthService operators;

  public JwtPrincipalConverter(PrincipalService principals, OperatorAuthService operators) {
    this.principals = principals;
    this.operators = operators;
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt jwt) {
    List<String> aud = jwt.getAudience() == null ? List.of() : jwt.getAudience();
    try {
      if (aud.equals(List.of(TokenService.AUD_TENANT))) {
        TenantKey tenant = TenantKey.of(jwt.getClaimAsString(TokenService.CLAIM_TENANT));
        UUID userId = UUID.fromString(jwt.getSubject());
        UUID sessionId = UUID.fromString(jwt.getClaimAsString(TokenService.CLAIM_SESSION));
        AuthenticatedUser user =
            principals
                .resolve(tenant, userId, sessionId)
                .orElseThrow(() -> new BadCredentialsException("session unusable"));
        return new PrincipalAuthentication(
            user, jwt, List.of(new SimpleGrantedAuthority(ROLE_TENANT_USER)));
      }
      if (aud.equals(List.of(TokenService.AUD_PLATFORM))) {
        UUID operatorId = UUID.fromString(jwt.getSubject());
        if (!operators.isUsable(operatorId)) {
          throw new BadCredentialsException("operator unusable");
        }
        return new PrincipalAuthentication(
            new OperatorPrincipal(operatorId, jwt.getClaimAsString(TokenService.CLAIM_USER_NAME)),
            jwt,
            List.of(new SimpleGrantedAuthority(ROLE_PLATFORM_OPERATOR)));
      }
    } catch (IllegalArgumentException | NullPointerException e) {
      throw new BadCredentialsException("invalid token claims");
    }
    throw new BadCredentialsException("invalid audience");
  }
}
