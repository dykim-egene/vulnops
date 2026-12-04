package com.vulnops.platform.security.crypto;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 암호화 필드({@code password2}) 마스터 키 설정 (P-10 §6.2). 비밀값은 환경변수로만 받고 로그에 남기지 않는다 (security.md).
 *
 * @param masterKey 활성 키. 환경변수 {@code VULNOPS_CREDENTIAL_MASTER_KEY}. 32자 이상의 무작위 값 (예: {@code
 *     openssl rand -base64 48})
 * @param activeKeyVersion 활성 키 버전 (새로 암호화하는 값에 붙는다)
 * @param previousKeys 이전 키 {@code 버전:값} 쉼표 구분 (교체 중 복호화용). 환경변수 {@code
 *     VULNOPS_CREDENTIAL_PREVIOUS_KEYS}
 */
@ConfigurationProperties("vulnops.crypto")
public record CryptoProperties(
    String masterKey, @DefaultValue("1") int activeKeyVersion, String previousKeys) {

  @Override
  public String toString() {
    return "CryptoProperties[activeKeyVersion=" + activeKeyVersion + "]";
  }
}
