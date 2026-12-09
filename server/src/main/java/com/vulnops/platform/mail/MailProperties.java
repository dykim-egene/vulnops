package com.vulnops.platform.mail;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 환경의 메일 설정 (P-12 §B.1·B.2). 운영자 설정이며 테넌트가 바꿀 수 없다.
 *
 * @param mode 환경 전체의 발송 방식. 실제 사용자에게 보내는 {@code on}은 PROD에만 쓴다
 * @param testAddress {@code test}에서 고객이 시험 주소를 정하지 않았을 때 보낼 주소
 * @param host 플랫폼 공통 서버. 비어 있으면 고객 서버로만 보낼 수 있다
 * @param from 공통 서버의 보내는 주소
 * @param hourlyLimit 공통 서버로 고객마다 한 시간에 보낼 수 있는 수
 * @param allowPrivateNetworks 고객 서버에 사설 IP와 모든 포트 허용 (local·테스트 전용)
 */
@ConfigurationProperties("vulnops.mail")
public record MailProperties(
    @DefaultValue("off") MailMode mode,
    @DefaultValue("") String testAddress,
    @DefaultValue("") String host,
    @DefaultValue("587") int port,
    @DefaultValue("starttls") MailServer.Security security,
    @DefaultValue("") String username,
    @DefaultValue("") String password,
    @DefaultValue("") String from,
    @DefaultValue("VulnOps") String fromName,
    @DefaultValue("1000") int hourlyLimit,
    @DefaultValue("false") boolean allowPrivateNetworks) {

  public MailProperties {
    if (!host.isBlank() && !MailAddresses.valid(from)) {
      throw new IllegalArgumentException("vulnops.mail.from must be an email address");
    }
    if (security == MailServer.Security.NONE && !username.isBlank()) {
      throw new IllegalArgumentException(
          "vulnops.mail.security must be starttls or tls when a user name is set");
    }
  }

  /** 비밀번호가 로그에 남지 않게 한다 */
  @Override
  public String toString() {
    return "MailProperties[mode=" + mode + "]";
  }
}
