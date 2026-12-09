package com.vulnops.platform.mail;

/** 발송 방식 (P-12 §B.2). 순서가 제한적인 정도다: 환경과 고객 설정 중 앞의 것을 따른다. */
public enum MailMode {
  /** 보내지 않고 기록만 남긴다 */
  OFF,
  /** 모든 메일을 시험 주소 하나로 보낸다 */
  TEST,
  ON;

  static MailMode stricter(MailMode a, MailMode b) {
    return a.compareTo(b) <= 0 ? a : b;
  }
}
