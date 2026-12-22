package com.vulnops.platform.ui;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.security.oauth.ApiRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 공개 API(ADR-009)의 IP별 속도 제한. 공개 페이지(P-20 §7)와 브랜딩(P-15 §A.4)이 한도를 함께 쓴다.
 *
 * <p>IP는 {@code remoteAddr}다. 프록시 뒤에서는 방문자가 한도를 함께 쓴다 (신뢰 프록시 처리는 M10, P-04 §4).
 */
@Component
class PublicRateLimit {

  static final int PER_MINUTE = 120;

  private final ApiRateLimiter limiter;

  PublicRateLimit(ApiRateLimiter limiter) {
    this.limiter = limiter;
  }

  /** 넘으면 429와 {@code Retry-After} */
  void acquire(HttpServletRequest request, HttpServletResponse response) {
    ApiRateLimiter.Decision d = limiter.acquire("public:" + request.getRemoteAddr(), PER_MINUTE);
    if (!d.allowed()) {
      response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(d.retryAfterSeconds()));
      throw new ApiException(
          HttpStatus.TOO_MANY_REQUESTS,
          "TOO_MANY_REQUESTS",
          Msg.of("server.ui.page.tooManyRequests"));
    }
  }
}
