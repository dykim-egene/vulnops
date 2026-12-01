package com.vulnops.common;

import java.util.List;
import org.springframework.http.HttpStatus;

/** 클라이언트에 그대로 보여줘도 되는 오류. message에는 내부 정보(SQL, 스택)를 넣지 않는다. 그 밖의 예외는 일반 500으로 응답한다. */
public class ApiException extends RuntimeException {

  private final HttpStatus status;
  private final String code;
  private final List<FieldError> errors;

  public ApiException(HttpStatus status, String code, String message) {
    this(status, code, message, List.of());
  }

  public ApiException(HttpStatus status, String code, String message, List<FieldError> errors) {
    super(message);
    this.status = status;
    this.code = code;
    this.errors = List.copyOf(errors);
  }

  /** 필드 단위 오류 (api-contract.md {@code errors[]}) */
  public record FieldError(String field, String message) {}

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
