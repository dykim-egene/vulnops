package com.vulnops.tenant;

import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 고객 주소 설정 (P-04 §11.1).
 *
 * @param baseDomain 환경 도메인 (예: {@code dev.vulnops.example}). 비어 있으면 주소를 검사하지 않는다
 * @param publicUrl 환경 도메인이 없을 때 메일 링크에 쓸 주소 (예: {@code http://localhost:5173}). 비어 있으면 링크를 넣지 않는다
 */
@ConfigurationProperties("vulnops.site")
public record SiteProperties(String baseDomain, String publicUrl) {

  private static final Pattern URL = Pattern.compile("^https?://[A-Za-z0-9.-]+(:[0-9]{1,5})?$");

  /** 테넌트 키(최대 30자)와 점을 붙여도 호스트 이름 최대 길이(253자)를 넘지 않는 길이 */
  private static final int MAX_LENGTH = 222;

  private static final String LABEL = "[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?";

  /** 마지막 부분은 영문자로 시작한다 (IP 주소 제외) */
  private static final Pattern DOMAIN = Pattern.compile("(" + LABEL + "\\.)*(?=[a-z])" + LABEL);

  public SiteProperties {
    baseDomain = baseDomain == null ? "" : baseDomain.trim();
    publicUrl = publicUrl == null ? "" : publicUrl.trim();
    if (!publicUrl.isEmpty() && !URL.matcher(publicUrl).matches()) {
      throw new IllegalArgumentException(
          "vulnops.site.public-url must be a scheme and host name without a path");
    }
    if (!baseDomain.isEmpty()
        && (baseDomain.length() > MAX_LENGTH || !DOMAIN.matcher(baseDomain).matches())) {
      throw new IllegalArgumentException(
          "vulnops.site.base-domain must be a lowercase host name without scheme, port or path");
    }
  }
}
