package com.vulnops.platform.ui;

import com.vulnops.common.ApiResult;
import com.vulnops.tenant.TenantSite;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 로그인하지 않고 쓰는 읽기 전용 API (ADR-009). 여기에 경로를 추가하려면 ADR-009를 먼저 고친다. */
@RestController
@RequestMapping("/api/v1/public")
public class PublicPageController {

  private final TenantSite site;
  private final PublicPageService pages;
  private final PublicBrandingService branding;
  private final PublicRateLimit limit;

  public PublicPageController(
      TenantSite site,
      PublicPageService pages,
      PublicBrandingService branding,
      PublicRateLimit limit) {
    this.site = site;
    this.pages = pages;
    this.branding = branding;
    this.limit = limit;
  }

  @GetMapping("/page/{pageId}")
  ApiResult<UiPageService.Page> page(
      @PathVariable String pageId, HttpServletRequest request, HttpServletResponse response) {
    // 비공개로 바꾼 페이지가 브라우저나 중간 캐시에 남지 않게 한다
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    limit.acquire(request, response);
    // 환경 도메인이 없으면 테넌트를 알 수 없으므로 항상 404
    return ApiResult.of(
        pages.page(site.tenantOf(request).orElseThrow(UiPageService::notFound), pageId));
  }

  /** P-15 §A.4. 브랜딩이 없어도 같은 형식의 기본값 (200) */
  @GetMapping("/branding")
  ApiResult<PublicBrandingService.Branding> branding(
      @RequestParam(name = "lang", required = false) String lang,
      HttpServletRequest request,
      HttpServletResponse response) {
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    limit.acquire(request, response);
    return ApiResult.of(branding.branding(site.tenantOf(request), lang));
  }
}
