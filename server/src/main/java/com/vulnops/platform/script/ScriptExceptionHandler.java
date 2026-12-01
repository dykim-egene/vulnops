package com.vulnops.platform.script;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 스크립트 실행 오류 응답 (P-06 §4): 사용자에게는 일반 메시지와 코드만, 상세(스크립트 오류 메시지·위치)는 syslog에만 남긴다. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ScriptExceptionHandler {

  @ExceptionHandler(ScriptException.class)
  ResponseEntity<ProblemDetail> handle(ScriptException e) {
    HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
    ProblemDetail body = ProblemDetail.forStatusAndDetail(status, ScriptRunner.GENERIC_ERROR);
    body.setProperty(
        "code", e.kind() == ScriptException.Kind.TIMEOUT ? "SCRIPT_TIMEOUT" : "SCRIPT_ERROR");
    return ResponseEntity.status(status).body(body);
  }
}
