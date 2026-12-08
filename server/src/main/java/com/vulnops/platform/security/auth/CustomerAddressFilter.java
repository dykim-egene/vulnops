package com.vulnops.platform.security.auth;

import com.vulnops.common.MessageResolver;
import com.vulnops.common.Msg;
import com.vulnops.common.ProblemWriter;
import com.vulnops.tenant.TenantSite;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 고객 주소가 아닌 곳으로 들어온 테넌트 API 요청을 404로 거부한다 (P-04 §11.3). 주소와 테넌트의 비교는 로그인·토큰 검증이 한다.
 *
 * <p>SecurityConfig가 인증 필터 앞에 직접 등록한다 (Bean으로 두면 서블릿 필터로도 등록된다).
 */
public class CustomerAddressFilter extends OncePerRequestFilter {

  /** 컨트롤러와 같은 방식(디코딩된 경로)으로 비교해 {@code /%61pi/…} 같은 우회를 막는다 */
  private static final RequestMatcher TENANT_API =
      new OrRequestMatcher(
          PathPatternRequestMatcher.withDefaults().matcher("/api/v1/**"),
          PathPatternRequestMatcher.withDefaults().matcher("/oauth/**"));

  private final TenantSite site;
  private final MessageResolver messages;

  public CustomerAddressFilter(TenantSite site, MessageResolver messages) {
    this.site = site;
    this.messages = messages;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (site.enabled() && TENANT_API.matches(request) && site.tenantOf(request).isEmpty()) {
      ProblemWriter.write(
          response,
          HttpStatus.NOT_FOUND,
          "UNKNOWN_HOST",
          messages.resolve(Msg.of("server.site.unknownHost")));
      return;
    }
    chain.doFilter(request, response);
  }
}
