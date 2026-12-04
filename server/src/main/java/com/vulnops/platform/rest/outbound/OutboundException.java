package com.vulnops.platform.rest.outbound;

/**
 * Outbound 호출 실패. {@code code}: {@code INVALID_REQUEST}, {@code BLOCKED_HOST}(allowlist 밖), {@code
 * BLOCKED_ADDRESS}(차단 IP 대역), {@code TIMEOUT}, {@code CONNECTION}, {@code RESPONSE_TOO_LARGE},
 * {@code CREDENTIAL}. 메시지에 자격증명·본문을 넣지 않는다.
 */
public class OutboundException extends RuntimeException {

  private final String code;

  public OutboundException(String code, String message) {
    super(message);
    this.code = code;
  }

  public String code() {
    return code;
  }
}
