package com.vulnops.platform.ui;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiResult;
import com.vulnops.common.Msg;
import com.vulnops.platform.security.oauth.ApiRateLimiter;
import com.vulnops.tenant.TenantSite;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인하지 않고 쓰는 읽기 전용 API (ADR-009). 여기에 경로를 추가하려면 ADR-009를 먼저 고친다.
 *
 * <p>IP는 {@code remoteAddr}다. 프록시 뒤에서는 방문자가 한도를 함께 쓴다 (신뢰 프록시 처리는 M10, P-04 §4).
 */
@RestController
@RequestMapping("/api/v1/public")
public class PublicPageController {

  static final int PER_MINUTE = 120;

  private final TenantSite site;
  private final PublicPageService pages;
  private final ApiRateLimiter limiter;

  public PublicPageController(TenantSite site, PublicPageService pages, ApiRateLimiter limiter) {
    this.site = site;
    this.pages = pages;
    this.limiter = limiter;
  }

  @GetMapping("/page/{pageId}")
  ApiResult<UiPageService.Page> page(
      @PathVariable String pageId, HttpServletRequest request, HttpServletResponse response) {
    // 비공개로 바꾼 페이지가 브라우저나 중간 캐시에 남지 않게 한다
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    ApiRateLimiter.Decision d =
        limiter.acquire("public-page:" + request.getRemoteAddr(), PER_MINUTE);
    if (!d.allowed()) {
      response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(d.retryAfterSeconds()));
      throw new ApiException(
          HttpStatus.TOO_MANY_REQUESTS,
          "TOO_MANY_REQUESTS",
          Msg.of("server.ui.page.tooManyRequests"));
    }
    // 환경 도메인이 없으면 테넌트를 알 수 없으므로 항상 404
    return ApiResult.of(
        pages.page(site.tenantOf(request).orElseThrow(UiPageService::notFound), pageId));
  }
}
