package com.vulnops.common;

import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** 오류 응답은 RFC 9457 ProblemDetail. 스택트레이스·SQL은 노출하지 않는다 (security.md). */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

  @ExceptionHandler(ApiException.class)
  ResponseEntity<ProblemDetail> handleApiException(ApiException e) {
    ProblemDetail body = ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
    body.setProperty("code", e.code());
    if (!e.errors().isEmpty()) {
      body.setProperty("errors", e.errors());
    }
    return ResponseEntity.status(e.status()).body(body);
  }
}
