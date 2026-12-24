package com.vulnops.common;

import java.util.List;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 오류 응답은 RFC 9457 ProblemDetail. 문구는 사용자 언어, {@code code}는 고정. 스택트레이스·SQL은 노출하지 않는다 (security.md).
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE - 100) // ServerErrorHandler(모든 예외)보다 먼저
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  private record FieldErrorBody(String field, String message) {}

  private final MessageResolver messages;

  public ApiExceptionHandler(MessageResolver messages) {
    this.messages = messages;
  }

  @ExceptionHandler(ApiException.class)
  ResponseEntity<ProblemDetail> handleApiException(ApiException e) {
    ProblemDetail body = ProblemDetail.forStatusAndDetail(e.status(), messages.resolve(e.msg()));
    body.setProperty("code", e.code());
    if (!e.errors().isEmpty()) {
      List<FieldErrorBody> errors =
          e.errors().stream()
              .map(f -> new FieldErrorBody(f.field(), messages.resolve(f.message())))
              .toList();
      body.setProperty("errors", errors);
    }
    return ResponseEntity.status(e.status()).body(body);
  }
}
