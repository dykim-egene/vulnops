package com.vulnops.platform.security.auth;

import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantSite;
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
  private final TenantSite site;

  public JwtPrincipalConverter(
      PrincipalService principals, OperatorAuthService operators, TenantSite site) {
    this.principals = principals;
    this.operators = operators;
    this.site = site;
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt jwt) {
    List<String> aud = jwt.getAudience() == null ? List.of() : jwt.getAudience();
    try {
      if (aud.equals(List.of(TokenService.AUD_TENANT))) {
        TenantKey tenant = TenantKey.of(jwt.getClaimAsString(TokenService.CLAIM_TENANT));
        // 다른 고객의 주소로 보낸 토큰 (P-04 §11.3)
        if (!site.allowsCurrentRequest(tenant.value())) {
          throw new BadCredentialsException("tenant does not match the address");
        }
        UUID userId = UUID.fromString(jwt.getSubject());
        String sid = jwt.getClaimAsString(TokenService.CLAIM_SESSION);
        String cid = jwt.getClaimAsString(TokenService.CLAIM_CLIENT);
        // 세션 토큰(sid)과 OAuth 클라이언트 토큰(cid)은 정확히 하나만 (P-10 §5.4)
        if ((sid == null) == (cid == null)) {
          throw new BadCredentialsException("invalid token claims");
        }
        AuthenticatedUser user =
            (sid != null
                    ? principals.resolve(tenant, userId, UUID.fromString(sid))
                    : principals.resolveClient(tenant, userId, UUID.fromString(cid)))
                .orElseThrow(() -> new BadCredentialsException("principal unusable"));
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
