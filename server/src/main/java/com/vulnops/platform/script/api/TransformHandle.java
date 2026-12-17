package com.vulnops.platform.script.api;

import org.graalvm.polyglot.HostAccess;

/**
 * 데이터 가져오기 스크립트의 {@code transform} (P-14 §6). 스크립트는 결정을 적기만 하고, 건너뛰기와 되돌리기는 변환 엔진이 스크립트가 끝난 뒤에 한다.
 */
public final class TransformHandle {

  public enum Decision {
    NONE,
    /** 이 맵만 건너뛴다 */
    SKIP,
    /** 행 전체를 건너뛰고 앞 맵의 변경도 되돌린다 */
    SKIP_ROW,
    /** 행 오류 */
    ERROR
  }

  private Decision decision = Decision.NONE;
  private String reason;

  @HostAccess.Export
  public void skip(String reason) {
    decide(Decision.SKIP, reason);
  }

  @HostAccess.Export
  public void skipRow(String reason) {
    decide(Decision.SKIP_ROW, reason);
  }

  @HostAccess.Export
  public void error(String reason) {
    decide(Decision.ERROR, reason);
  }

  public Decision decision() {
    return decision;
  }

  public String reason() {
    return reason;
  }

  /** 더 강한 결정만 남긴다: 오류 > 행 건너뛰기 > 맵 건너뛰기 */
  private void decide(Decision d, String why) {
    if (d.ordinal() > decision.ordinal()) {
      decision = d;
      reason = why == null ? null : why.length() > 500 ? why.substring(0, 500) : why;
    }
  }
}
