package com.vulnops.tenant;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 고객 주소 {@code {고객}.{환경 도메인}} 해석과 검사 (P-04 §11, ADR-008). DB를 조회하지 않는다.
 *
 * <p>주소는 요청을 거부하는 데만 쓴다. 데이터 테넌트는 JWT로만 정한다.
 */
@Component
public class TenantSite {

  private final String baseDomain;
  private final String publicUrl;

  public TenantSite(SiteProperties props) {
    this.baseDomain = props.baseDomain();
    this.publicUrl = props.publicUrl();
  }

  /** 환경 도메인이 있어 주소를 검사하는지 */
  public boolean enabled() {
    return !baseDomain.isEmpty();
  }

  /** 요청 주소의 고객 이름. 고객 주소가 아니거나 환경 도메인이 없으면 빈 값 */
  public Optional<String> tenantOf(HttpServletRequest request) {
    return tenantOf(request.getServerName());
  }

  Optional<String> tenantOf(String host) {
    if (!enabled() || host == null) {
      return Optional.empty();
    }
    String lower = host.toLowerCase(Locale.ROOT);
    String suffix = "." + baseDomain;
    if (!lower.endsWith(suffix)) {
      return Optional.empty();
    }
    return Optional.of(lower.substring(0, lower.length() - suffix.length()))
        .filter(TenantKey::usableInAddress);
  }

  /** 현재 요청의 주소에서 이 테넌트를 쓸 수 있는지. 환경 도메인이 없으면 항상 true, 요청을 알 수 없으면 false */
  public boolean allowsCurrentRequest(String tenant) {
    if (!enabled()) {
      return true;
    }
    return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
        && tenantOf(a.getRequest()).filter(t -> t.equals(tenant)).isPresent();
  }

  /** 테넌트의 고객 주소 (호스트 이름). 환경 도메인이 없으면 빈 값 */
  public Optional<String> hostOf(TenantKey tenant) {
    return enabled() ? Optional.of(tenant.value() + "." + baseDomain) : Optional.empty();
  }

  /**
   * 메일 등 화면 밖에서 쓸 테넌트 주소 ({@code https://고객.환경 도메인}). 환경 도메인이 없으면 {@code public-url}, 그것도 없으면 빈 값
   */
  public Optional<String> baseUrlOf(TenantKey tenant) {
    if (enabled()) {
      return hostOf(tenant).map(h -> "https://" + h);
    }
    return publicUrl.isEmpty() ? Optional.empty() : Optional.of(publicUrl);
  }
}
