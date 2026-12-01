package com.vulnops.platform.script;

/** 스크립트 실행 실패. message는 사용자에게 보여도 되는 요약이고, {@link #detail()}은 syslog 전용 상세 (스크립트 오류 메시지·위치)다. */
public class ScriptException extends RuntimeException {

  public enum Kind {
    SYNTAX,
    RUNTIME,
    TIMEOUT,
    /** include 대상 없음·접근 거부·순환, 중첩 깊이 초과 */
    INCLUDE,
    DEPTH
  }

  private final Kind kind;
  private final String detail;
  private final Integer line;
  private final Integer column;

  public ScriptException(Kind kind, String message, String detail, Integer line, Integer column) {
    super(message);
    this.kind = kind;
    this.detail = detail;
    this.line = line;
    this.column = column;
  }

  public ScriptException(Kind kind, String message) {
    this(kind, message, message, null, null);
  }

  public Kind kind() {
    return kind;
  }

  public String detail() {
    return detail;
  }

  public Integer line() {
    return line;
  }

  public Integer column() {
    return column;
  }
}
