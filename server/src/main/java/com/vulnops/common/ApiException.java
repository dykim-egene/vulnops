package com.vulnops.common;

import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * 클라이언트에 그대로 보여줘도 되는 오류. 문구에는 내부 정보(SQL, 스택)를 넣지 않는다. 그 밖의 예외는 일반 500으로 응답한다.
 *
 * <p>응답의 문구는 사용자 언어로 바뀌고, {@link #getMessage()}는 로그용 영어 문구다.
 */
public class ApiException extends RuntimeException {

  private final HttpStatus status;
  private final String code;
  private final Msg msg;
  private final List<FieldError> errors;

  public ApiException(HttpStatus status, String code, Msg message) {
    this(status, code, message, List.of());
  }

  public ApiException(HttpStatus status, String code, Msg message, List<FieldError> errors) {
    super(message.english());
    this.status = status;
    this.code = code;
    this.msg = message;
    this.errors = List.copyOf(errors);
  }

  /** 필드 단위 오류 (api-contract.md {@code errors[]}) */
  public record FieldError(String field, Msg message) {}

  public Msg msg() {
    return msg;
  }

  public List<FieldError> errors() {
    return errors;
  }

  public HttpStatus status() {
    return status;
  }

  public String code() {
    return code;
  }
}
