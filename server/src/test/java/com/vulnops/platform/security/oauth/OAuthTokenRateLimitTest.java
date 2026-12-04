package com.vulnops.platform.security.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vulnops.platform.security.auth.AuthProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

/** P-10 §5.3: client_id를 바꿔 가며 보내도 IP 단위 제한에 걸리고, 거부된 요청은 secret 검증(해시)을 하지 않는다. */
class OAuthTokenRateLimitTest {

  @Test
  void rotatingClientIdsIsLimitedPerIpBeforeSecretVerification() {
    OAuthTokenService tokens = mock(OAuthTokenService.class);
    when(tokens.issue(any(), any(), any()))
        .thenReturn(new OAuthTokenService.Outcome(null, null, null, null, 0));
    AuthProperties props =
        new AuthProperties(
            null,
            true,
            Duration.ofMinutes(15),
            Duration.ofHours(8),
            Duration.ofMinutes(15),
            true,
            20,
            Duration.ofSeconds(30),
            30,
            3);
    OAuthTokenController controller =
        new OAuthTokenController(tokens, new ApiRateLimiter(), mock(ApiLogWriter.class), props);

    int limited = 0;
    for (int i = 0; i < 6; i++) {
      MockHttpServletRequest req = new MockHttpServletRequest("POST", "/oauth/token");
      req.setRemoteAddr("203.0.113.9");
      req.setContentType("application/x-www-form-urlencoded");
      req.addParameter("grant_type", "client_credentials");
      req.addParameter("client_id", "demo.random" + i);
      req.addParameter("client_secret", "x");
      if (controller.token(req).getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
        limited++;
      }
    }
    assertThat(limited).isEqualTo(3);
    verify(tokens, times(3)).issue(any(), any(), any());
  }
}
