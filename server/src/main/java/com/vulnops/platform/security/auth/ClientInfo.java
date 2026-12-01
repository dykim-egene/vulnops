package com.vulnops.platform.security.auth;

import jakarta.servlet.http.HttpServletRequest;

/** 세션에 남기는 클라이언트 정보. M2는 프록시 헤더(X-Forwarded-For)를 신뢰하지 않는다 (M10 배포 시 결정). */
public record ClientInfo(String ip, String userAgent) {

  static final int MAX_USER_AGENT = 255;

  public static ClientInfo from(HttpServletRequest request) {
    String ua = request.getHeader("User-Agent");
    if (ua != null && ua.length() > MAX_USER_AGENT) {
      ua = ua.substring(0, MAX_USER_AGENT);
    }
    return new ClientInfo(request.getRemoteAddr(), ua);
  }
}
