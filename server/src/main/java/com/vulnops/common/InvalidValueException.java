package com.vulnops.common;

/** 값 형식 오류. 이유를 필드 오류로 보여 줄 수 있다. {@link #getMessage()}는 로그용 영어 문구 */
public class InvalidValueException extends IllegalArgumentException {

  private final Msg msg;

  public InvalidValueException(Msg message) {
    super(message.english());
    this.msg = message;
  }

  public Msg msg() {
    return msg;
  }
}
