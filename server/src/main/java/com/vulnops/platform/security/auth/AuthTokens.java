package com.vulnops.platform.security.auth;

/** 로그인·refresh 결과. refreshToken은 쿠키로만 내보내고 응답 본문에 넣지 않는다. */
public record AuthTokens(String accessToken, long expiresIn, String refreshToken, UserInfo user) {}
