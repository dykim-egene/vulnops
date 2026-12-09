package com.vulnops.platform.mail;

/** 메일 한 통의 발송 실패. 메일 서버의 응답 문장에는 주소나 내용이 있을 수 있어 종류와 응답 코드만 남긴다. */
class SmtpException extends Exception {

  enum Kind {
    CONNECT("connect", true),
    TLS("tls", true),
    TEMPORARY("temporary", true),
    AUTH("auth", false),
    REJECTED("rejected", false),
    BLOCKED("blocked_address", false),
    BAD_ADDRESS("bad_address", false),
    /** 본문을 보낸 뒤 결과를 받지 못했다. 이미 갔을 수 있다 */
    NO_RESPONSE("no_response", false);

    /** {@code sys_email.reason} */
    final String reason;

    final boolean retry;

    Kind(String reason, boolean retry) {
      this.reason = reason;
      this.retry = retry;
    }
  }

  private final Kind kind;
  private final Integer code;

  SmtpException(Kind kind, Integer code) {
    super(kind.reason);
    this.kind = kind;
    this.code = code;
  }

  Kind kind() {
    return kind;
  }

  /** SMTP 응답 코드. 받지 못했으면 null */
  Integer code() {
    return code;
  }
}
