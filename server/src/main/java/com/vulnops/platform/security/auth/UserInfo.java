package com.vulnops.platform.security.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

/** 로그인 응답·/me의 사용자 정보. 비밀번호 해시 등 민감 필드는 넣지 않는다. */
public record UserInfo(
    @JsonProperty("sys_id") UUID sysId,
    @JsonProperty("user_name") String userName,
    String name,
    @JsonProperty("time_zone") String timeZone,
    String language) {

  UserInfo withLanguage(String value) {
    return new UserInfo(sysId, userName, name, timeZone, value);
  }
}
