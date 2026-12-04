package com.vulnops.platform.rest.outbound;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Outbound REST SSRF 예외 (P-10 §6.5). 운영자 설정이며 테넌트가 바꿀 수 없다. 운영은 둘 다 false.
 *
 * @param allowPrivateNetworks 사설·루프백·링크로컬 등 차단 대역 호출 허용 (local·테스트 전용)
 * @param allowHttp {@code http://} 허용 (local·테스트 전용)
 */
@ConfigurationProperties("vulnops.outbound")
public record OutboundProperties(
    @DefaultValue("false") boolean allowPrivateNetworks,
    @DefaultValue("false") boolean allowHttp) {}
