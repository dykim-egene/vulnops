package com.vulnops.platform.script.api;

/** 스크립트 API를 잘못 쓴 경우 (없는 필드, 잘못된 값 등). 스크립트 런타임 오류로 처리된다. */
public class ScriptApiException extends RuntimeException {

  public ScriptApiException(String message) {
    super(message);
  }
}
