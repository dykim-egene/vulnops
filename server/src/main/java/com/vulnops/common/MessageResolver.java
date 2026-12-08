package com.vulnops.common;

/** 현재 요청 사용자의 언어로 문구를 만든다. 로그인 전이거나 번역을 읽을 수 없으면 영어 */
public interface MessageResolver {

  String resolve(Msg message);
}
