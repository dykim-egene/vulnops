package com.vulnops.platform.ui;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantStatus;
import org.springframework.stereotype.Service;

/**
 * 로그인 전에 보는 공개 페이지 (P-20 §4.2·§7). 테넌트를 JWT가 아니라 고객 주소로 정하는 예외(ADR-009)이므로 공개로 지정한 활성 페이지와 그 문구만
 * 읽는다. 쓰기와 스크립트 실행은 없다.
 */
@Service
public class PublicPageService {

  private final PlatformTenantRepository tenants;
  private final UiPageService pages;
  private final PublicPageCache cache;

  public PublicPageService(
      PlatformTenantRepository tenants, UiPageService pages, PublicPageCache cache) {
    this.tenants = tenants;
    this.pages = pages;
    this.cache = cache;
  }

  /**
   * 없는 테넌트, 중지된 테넌트, 없는 페이지, 로그인 필요 페이지는 모두 같은 404
   *
   * @param tenant 고객 주소의 이름 ({@code TenantSite}가 형식을 확인한 값)
   */
  public UiPageService.Page page(String tenant, String pageId) {
    TenantKey key = TenantKey.of(tenant);
    if (tenants.find(key).filter(t -> t.status() == TenantStatus.ACTIVE).isEmpty()) {
      throw UiPageService.notFound();
    }
    RecordData page =
        cache
            .get(key, pageId, () -> pages.find(key, pageId).filter(UiPageService::isPublic))
            .orElseThrow(UiPageService::notFound);
    // 사용자 언어가 없으므로 테넌트 기본 언어를 쓴다
    return pages.render(RecordContext.system(key), page);
  }
}
