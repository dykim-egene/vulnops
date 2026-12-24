package com.vulnops.config;

import com.vulnops.common.RequestId;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * API 요청마다 ID를 만들어 응답 헤더와 로그에 넣는다 (P-17 §A.1). 클라이언트가 보낸 {@code X-Request-Id}는 쓰지 않는다 (로그 위조 방지).
 * 인증에서 거부된 요청에도 붙도록 보안 필터보다 먼저 실행한다.
 */
class RequestIdFilter extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String id = UUID.randomUUID().toString();
    response.setHeader(RequestId.HEADER, id);
    try (RequestId.Scope scope = RequestId.open(id)) {
      chain.doFilter(request, response);
    }
  }

  @Configuration
  static class Registration {

    @Bean
    FilterRegistrationBean<RequestIdFilter> requestIdFilter() {
      FilterRegistrationBean<RequestIdFilter> bean =
          new FilterRegistrationBean<>(new RequestIdFilter());
      bean.addUrlPatterns("/api/*", "/oauth/*");
      bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
      return bean;
    }
  }
}
