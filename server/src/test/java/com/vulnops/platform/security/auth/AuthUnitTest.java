package com.vulnops.platform.security.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.common.ApiException;
import com.vulnops.tenant.TenantKey;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class AuthUnitTest {

  @Test
  void rateLimiterAllowsLimitPerMinuteThenRejects() {
    LoginRateLimiter limiter =
        new LoginRateLimiter(3, Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC));
    for (int i = 0; i < 3; i++) {
      limiter.check("k");
    }
    assertThatThrownBy(() -> limiter.check("k"))
        .isInstanceOfSatisfying(
            ApiException.class, e -> assertThat(e.code()).isEqualTo("TOO_MANY_REQUESTS"));
    limiter.check("other");
  }

  @Test
  void refreshTokenTenantParsing() {
    assertThat(TokenService.tenantOf("demo.abc")).isEqualTo(TenantKey.of("demo"));
    assertThat(TokenService.tenantOf("Demo.abc")).isNull();
    assertThat(TokenService.tenantOf(".abc")).isNull();
    assertThat(TokenService.tenantOf("demo.")).isNull();
    assertThat(TokenService.tenantOf("x;drop.abc")).isNull();
    assertThat(TokenService.tenantOf(null)).isNull();
    assertThat(TokenService.hash("a")).hasSize(64);
  }

  @Test
  void parsesPkcs8PemWithLiteralNewlines() throws Exception {
    KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
    gen.initialize(2048);
    var pair = gen.generateKeyPair();
    String b64 =
        Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded());
    String pem =
        "-----BEGIN PRIVATE KEY-----\\n"
            + b64.replace("\n", "\\n")
            + "\\n-----END PRIVATE KEY-----";
    assertThat(JwtKeyConfig.parsePkcs8(pem).getPublic()).isEqualTo(pair.getPublic());
    assertThatThrownBy(() -> JwtKeyConfig.parsePkcs8("garbage"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("garbage");
  }
}
