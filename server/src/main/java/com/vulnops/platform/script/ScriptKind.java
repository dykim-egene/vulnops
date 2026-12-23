package com.vulnops.platform.script;

/** 스크립트 종류별 감싸기. 감싼 앞부분은 첫 줄에만 붙이므로 오류 줄 번호는 원본과 같고, 첫 줄의 열만 {@link #prefixLength()}만큼 밀린다. */
public enum ScriptKind {
  /** BR: 함수 본문. {@code return}으로 조기 종료 가능 */
  BUSINESS_RULE("(function (current, previous, action, g_scratchpad) {", "\n})"),
  /** Script Include: 블록 문장. 마지막 표현식(완료 값)이 내보내는 값이고 class·let·const는 블록 안에 갇힌다 */
  SCRIPT_INCLUDE("{", "\n}"),
  /** ACL script: {@code answer} 변수 또는 return 값 */
  ACL(
      "(function (current) { var answer; var __r = (function () {",
      "\n})(); return __r !== undefined ? __r : answer; })"),
  /** 백그라운드 스크립트: 전역 스크립트, 완료 값이 결과 */
  BACKGROUND("", ""),
  /** condition의 {@code javascript:} 동적 값: 표현식 하나 */
  EXPRESSION("(", "\n)"),
  /**
   * Client Script·UI Script (P-08 §8): 브라우저 Worker에서 실행되므로 서버는 구문 검사만 한다. 함수 선언(async 포함)을 담는 함수 본문
   */
  CLIENT("(function () {", "\n})"),
  /** Scripted REST operation (P-10 §3.3): 함수 본문, 인자 request·response */
  REST_OPERATION("(function (request, response) {", "\n})"),
  /** 예약 작업 (P-12 §A.5): 인자 없는 함수 본문 */
  SCHEDULED_JOB("(function () {", "\n})"),
  /** 이벤트 스크립트 액션 (P-12 §A.7): 함수 본문, 인자 event·current */
  SCRIPT_ACTION("(function (event, current) {", "\n})"),
  /** 워크플로우 스크립트 스텝 (P-13 §7.1): 함수 본문, 인자 inputs(읽기 전용)·outputs */
  WORKFLOW_SCRIPT("(function (inputs, outputs) {", "\n})"),
  /** 변환 맵의 저장 전 스크립트 (P-14 §6): 함수 본문, 인자 row(읽기 전용)·target·action·transform */
  IMPORT_BEFORE("(function (row, target, action, transform) {", "\n})"),
  /** 필드 매핑 스크립트 (P-14 §6): 함수 본문, 인자 row(읽기 전용). 값을 return한다 */
  IMPORT_VALUE("(function (row) {", "\n})"),
  /** 요청 양식 제출 스크립트 (P-15 §C.6): 함수 본문, 인자 current(저장 전 레코드)·answers(읽기 전용)·form */
  REQUEST_FORM("(function (current, answers, form) {", "\n})"),
  /** UI 페이지 스크립트 (P-20 §5): 브라우저의 격리 프레임이 전역 범위에서 실행한다. 서버는 구문 검사만 한다 */
  UI_PAGE("", "");

  private final String prefix;
  private final String suffix;

  ScriptKind(String prefix, String suffix) {
    this.prefix = prefix;
    this.suffix = suffix;
  }

  public String wrap(String source) {
    return prefix + (source == null ? "" : source) + suffix;
  }

  public int prefixLength() {
    return prefix.length();
  }

  /** 스크립트 필드가 있는 테이블의 스크립트 종류 */
  public static ScriptKind forTable(String table) {
    return switch (table) {
      case "sys_script_include" -> SCRIPT_INCLUDE;
      case "sys_security_acl" -> ACL;
      case "sys_client_script", "sys_ui_script" -> CLIENT;
      case "sys_ws_operation" -> REST_OPERATION;
      case "sysauto_script" -> SCHEDULED_JOB;
      case "sys_ui_page" -> UI_PAGE;
      case "sys_transform_map" -> IMPORT_BEFORE;
      case "sys_transform_entry" -> IMPORT_VALUE;
      case "sysevent_script_action" -> SCRIPT_ACTION;
      case "sys_request_form" -> REQUEST_FORM;
      default -> BUSINESS_RULE;
    };
  }
}
