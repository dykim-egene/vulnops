package com.vulnops.platform.mail;

/**
 * 메일을 보낼 서버.
 *
 * @param platform 플랫폼 공통 서버인지. false면 고객이 등록한 서버라 주소를 검사한다
 * @param username 비어 있으면 인증하지 않는다
 */
record MailServer(
    boolean platform,
    String host,
    int port,
    Security security,
    String username,
    String password,
    String from,
    String fromName,
    String replyTo) {

  enum Security {
    /** 로컬 시험용. 플랫폼 공통 서버에만 쓸 수 있다 */
    NONE,
    STARTTLS,
    TLS
  }

  String type() {
    return platform ? "platform" : "own";
  }

  /** 비밀번호가 로그에 남지 않게 한다 */
  @Override
  public String toString() {
    return "MailServer[" + type() + "]";
  }
}
