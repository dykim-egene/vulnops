package com.vulnops.platform.security.role;

import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 사용자의 유효 Role 계산 (P-04 §8.1). 직접 부여 + 활성 그룹(상위 그룹은 inherits=true만) Role을 포함 관계로 재귀 전개한다. 순환은 깊이
 * 제한(10)으로 끊는다.
 *
 * <p>elevated Role은 세션에서 활성화한 것만 포함하며, 비활성 elevated Role이 포함하는 Role도 전개하지 않는다. 고정 식별자의 코어 테이블 읽기라
 * 직접 SQL이다 (인증 내부 예외, P-03 §9). 호출자가 연 테넌트 트랜잭션의 JdbcClient를 받는다.
 */
@Component
public class RoleResolver {

  static final int MAX_DEPTH = 10;

  private static final String SQL =
      """
      WITH RECURSIVE
        grp(g, depth) AS (
          SELECT m."group", 0
            FROM sys_user_grmember m
            JOIN sys_user_group ug ON ug.sys_id = m."group" AND ug.active
           WHERE m."user" = :user
          UNION
          SELECT p.sys_id, grp.depth + 1
            FROM grp
            JOIN sys_user_group c ON c.sys_id = grp.g
            JOIN sys_user_group p ON p.sys_id = c.parent AND p.active
           WHERE grp.depth < :maxDepth
        ),
        base(r) AS (
          SELECT h."role" FROM sys_user_has_role h WHERE h."user" = :user
          UNION
          SELECT gr."role" FROM grp JOIN sys_group_has_role gr ON gr."group" = grp.g
           WHERE grp.depth = 0 OR gr.inherits
        ),
        closure(r, depth) AS (
          SELECT ro.sys_id, 0
            FROM base JOIN sys_user_role ro ON ro.sys_id = base.r
           WHERE NOT ro.elevated_privilege OR :allElevated
                 OR ro.name = ANY(string_to_array(:activated, ','))
          UNION
          SELECT ro.sys_id, closure.depth + 1
            FROM closure
            JOIN sys_user_role_contains c ON c."role" = closure.r
            JOIN sys_user_role ro ON ro.sys_id = c.contains
           WHERE closure.depth < :maxDepth
             AND (NOT ro.elevated_privilege OR :allElevated
                  OR ro.name = ANY(string_to_array(:activated, ',')))
        )
      SELECT DISTINCT ro.name, ro.elevated_privilege
        FROM closure JOIN sys_user_role ro ON ro.sys_id = closure.r
      """;

  /** 유효 Role 이름. {@code activatedElevated}에 없는 elevated Role은 제외한다. */
  public Set<String> effectiveRoles(
      JdbcClient jdbc, UUID userId, Collection<String> activatedElevated) {
    return load(jdbc, userId, false, activatedElevated).all();
  }

  /** 사용자가 보유한(활성화할 수 있는) elevated Role 이름 */
  public Set<String> grantedElevatedRoles(JdbcClient jdbc, UUID userId) {
    return load(jdbc, userId, true, Set.of()).elevated();
  }

  private Resolved load(
      JdbcClient jdbc, UUID userId, boolean allElevated, Collection<String> activated) {
    Set<String> all = new TreeSet<>();
    Set<String> elevated = new TreeSet<>();
    jdbc.sql(SQL)
        .param("user", userId)
        .param("maxDepth", MAX_DEPTH)
        .param("allElevated", allElevated)
        .param("activated", String.join(",", activated))
        .query((rs, i) -> {
          String name = rs.getString("name");
          all.add(name);
          if (rs.getBoolean("elevated_privilege")) {
            elevated.add(name);
          }
          return name;
        })
        .list();
    return new Resolved(all, elevated);
  }

  private record Resolved(Set<String> all, Set<String> elevated) {}
}
