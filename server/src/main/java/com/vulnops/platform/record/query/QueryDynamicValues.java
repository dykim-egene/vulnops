package com.vulnops.platform.record.query;

import com.vulnops.platform.record.RecordErrors;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * 요청 쿼리(Table API {@code query})의 동적 값 (P-03 결정 로그 2026-12-04). 스크립트를 실행하지 않고 허용 토큰만 값으로 바꾼다: 사용자가
 * 보낸 쿼리로 서버 스크립트를 실행할 수 없게 하기 위해서다 (스크립트 실행은 admin·script_admin 한정).
 *
 * <ul>
 *   <li>{@code javascript:gs.getUserID()} → 실행 사용자 sys_id (사용자가 없으면 어떤 참조와도 같지 않은 값)
 *   <li>{@code javascript:gs.nowDateTime()} → 현재 UTC 시각 (ISO-8601, 초 단위)
 * </ul>
 *
 * 그 밖의 {@code javascript:}가 남으면 400 {@code INVALID_QUERY}.
 */
public final class QueryDynamicValues {

  public static final String USER_ID = "javascript:gs.getUserID()";
  public static final String NOW_DATE_TIME = "javascript:gs.nowDateTime()";
  private static final String JAVASCRIPT = "javascript:";
  private static final UUID NO_USER = new UUID(0L, 0L);

  private QueryDynamicValues() {}

  public static String resolve(String query, UUID userSysId, Instant now) {
    if (query == null || !query.contains(JAVASCRIPT)) {
      return query;
    }
    String resolved =
        query
            .replace(USER_ID, (userSysId == null ? NO_USER : userSysId).toString())
            .replace(NOW_DATE_TIME, now.truncatedTo(ChronoUnit.SECONDS).toString());
    if (resolved.contains(JAVASCRIPT)) {
      throw RecordErrors.invalidQuery(
          "쿼리의 javascript: 값은 gs.getUserID(), gs.nowDateTime()만 사용할 수 있습니다");
    }
    return resolved;
  }
}
