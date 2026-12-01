package com.vulnops.platform.security.acl;

import java.util.Optional;
import java.util.UUID;

/**
 * ACL condition의 동적 값 (P-05 §4). M3에서는 {@code javascript:gs.getUserID()} 한 가지만 문자열 토큰으로 인식해 현재 사용자
 * sys_id로 바꾼다 (스크립트 실행 아님). 나머지 {@code javascript:}는 P-06 이후.
 */
public final class AclConditions {

  public static final String USER_ID_TOKEN = "javascript:gs.getUserID()";

  /** 사용자가 없을 때 대신 쓰는 값: 어떤 레코드의 참조와도 같지 않다 (빈 값으로 바꾸면 ISEMPTY 의미가 된다) */
  static final UUID NO_USER = new UUID(0L, 0L);

  private static final String JAVASCRIPT = "javascript:";

  private AclConditions() {}

  /** {@code javascript:gs.getUserID()} 토큰만 치환 (나머지 {@code javascript:}는 그대로) */
  public static String replaceUserToken(String condition, UUID userSysId) {
    return condition.replace(USER_ID_TOKEN, (userSysId == null ? NO_USER : userSysId).toString());
  }

  /** 동적 값을 치환한 condition. 지원하지 않는 {@code javascript:}가 남으면 empty. */
  public static Optional<String> resolve(String condition, UUID userSysId) {
    String resolved =
        condition.replace(USER_ID_TOKEN, (userSysId == null ? NO_USER : userSysId).toString());
    return resolved.contains(JAVASCRIPT) ? Optional.empty() : Optional.of(resolved);
  }
}
