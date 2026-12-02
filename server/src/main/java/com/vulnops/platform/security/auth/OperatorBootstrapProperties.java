package com.vulnops.platform.security.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 기동 시 플랫폼 운영자 계정 부트스트랩 (local 프로필 전용, P-04 결정 로그 2026-12-02).
 *
 * @param enabled 켜져 있고 비밀번호가 있으면 같은 이름의 운영자가 없을 때만 1건 생성
 * @param userName 운영자 로그인 이름
 * @param password 환경변수 {@code VULNOPS_BOOTSTRAP_OPERATOR_PASSWORD}. 비어 있으면 생성하지 않는다
 */
@ConfigurationProperties("vulnops.platform.bootstrap-operator")
public record OperatorBootstrapProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("operator") String userName,
    String password) {

  /** 비밀번호가 로그·예외 메시지에 찍히지 않도록 가린다. */
  @Override
  public String toString() {
    return "OperatorBootstrapProperties[enabled=" + enabled + ", userName=" + userName + "]";
  }
}
