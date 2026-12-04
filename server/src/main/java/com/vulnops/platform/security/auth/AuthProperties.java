package com.vulnops.platform.security.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 인증 설정 (P-04 §3). 서명 키 같은 비밀값은 환경변수로만 받는다 (security.md).
 *
 * @param jwtPrivateKey RS256 개인키 PEM(PKCS#8). 환경변수 {@code VULNOPS_JWT_PRIVATE_KEY}
 * @param allowEphemeralKey 키가 없을 때 기동 시 임시 키를 만들지 여부 (local·테스트 전용)
 * @param oauthTokenRateLimitPerMinute {@code POST /oauth/token} (IP, client_id)별 분당 허용 횟수 (P-10
 *     §5.3)
 * @param cookieSecure refresh 쿠키 Secure 속성. localhost는 http여도 브라우저가 허용한다
 */
@ConfigurationProperties("vulnops.auth")
public record AuthProperties(
    String jwtPrivateKey,
    @DefaultValue("false") boolean allowEphemeralKey,
    @DefaultValue("15m") Duration accessTtl,
    @DefaultValue("8h") Duration refreshTtl,
    @DefaultValue("15m") Duration operatorAccessTtl,
    @DefaultValue("true") boolean cookieSecure,
    @DefaultValue("20") int loginRateLimitPerMinute,
    @DefaultValue("30s") Duration principalCacheTtl,
    @DefaultValue("30") int oauthTokenRateLimitPerMinute) {}
