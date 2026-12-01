package com.vulnops.platform.security.auth;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 인증에 필요한 sys_user·Role·시스템 속성 접근. 호출자가 연 테넌트 트랜잭션의 JdbcClient를 받는다.
 *
 * <p>임시 직접 SQL (P-03 §9): RecordService가 생기면 로그인 기록 쓰기를 그 경로로 옮긴다. 식별자는 고정, 값은 바인딩. 로그인 기록(실패
 * 횟수·잠금·마지막 로그인)은 표준 컬럼(sys_updated_*, sys_mod_count)을 바꾸지 않는다.
 */
@Repository
public class AuthUserRepository {

  /** 잠금 확인과 실패 횟수 증가가 경합하지 않도록 행을 잠근다. */
  public Optional<LoginUser> findForLogin(JdbcClient jdbc, String userName) {
    return jdbc.sql(
            """
            SELECT sys_id, user_name, name, password_hash, active, locked_out, locked_on,
                   user_type, time_zone, language
              FROM sys_user WHERE user_name = ? FOR UPDATE
            """)
        .param(userName)
        .query((rs, i) ->
            new LoginUser(
                rs.getObject("sys_id", UUID.class),
                rs.getString("user_name"),
                rs.getString("name"),
                rs.getString("password_hash"),
                rs.getBoolean("active"),
                rs.getBoolean("locked_out"),
                rs.getObject("locked_on", OffsetDateTime.class),
                rs.getString("user_type"),
                rs.getString("time_zone"),
                rs.getString("language")))
        .optional();
  }

  public Optional<UserInfo> findInfo(JdbcClient jdbc, UUID userId) {
    return jdbc.sql(
            "SELECT sys_id, user_name, name, time_zone, language FROM sys_user WHERE sys_id = ?")
        .param(userId)
        .query((rs, i) ->
            new UserInfo(
                rs.getObject("sys_id", UUID.class),
                rs.getString("user_name"),
                rs.getString("name"),
                rs.getString("time_zone"),
                rs.getString("language")))
        .optional();
  }

  /** 실패 횟수 +1, {@code maxAttempts}에 도달하면 잠금. */
  public void recordFailure(JdbcClient jdbc, UUID userId, int maxAttempts) {
    jdbc.sql(
            """
            UPDATE sys_user
               SET failed_attempts = failed_attempts + 1,
                   locked_out = locked_out OR failed_attempts + 1 >= ?,
                   locked_on = CASE WHEN NOT locked_out AND failed_attempts + 1 >= ? THEN now()
                                    ELSE locked_on END
             WHERE sys_id = ?
            """)
        .param(maxAttempts)
        .param(maxAttempts)
        .param(userId)
        .update();
  }

  public void unlock(JdbcClient jdbc, UUID userId) {
    jdbc.sql(
            "UPDATE sys_user SET failed_attempts = 0, locked_out = false, locked_on = NULL WHERE sys_id = ?")
        .param(userId)
        .update();
  }

  public void recordSuccess(JdbcClient jdbc, UUID userId) {
    jdbc.sql("UPDATE sys_user SET failed_attempts = 0, last_login_time = now() WHERE sys_id = ?")
        .param(userId)
        .update();
  }

  /** M2: 직접 부여된 Role만. 포함 관계·그룹 Role 전개는 M3 (P-04 §8). */
  public Set<String> roles(JdbcClient jdbc, UUID userId) {
    return new HashSet<>(
        jdbc.sql(
                """
                SELECT r.name FROM sys_user_has_role h
                  JOIN sys_user_role r ON r.sys_id = h."role"
                 WHERE h."user" = ?
                """)
            .param(userId)
            .query(String.class)
            .list());
  }

  public int intProperty(JdbcClient jdbc, String name, int defaultValue) {
    return jdbc.sql("SELECT value FROM sys_properties WHERE name = ?")
        .param(name)
        .query(String.class)
        .optional()
        .map(v -> {
          try {
            return Integer.parseInt(v.trim());
          } catch (NumberFormatException e) {
            return defaultValue;
          }
        })
        .orElse(defaultValue);
  }

  /** 요청마다 확인하는 사용자·세션 상태. */
  public Optional<PrincipalState> principalState(JdbcClient jdbc, UUID sessionId) {
    return jdbc.sql(
            """
            SELECT u.sys_id, u.user_name, u.active, u.locked_out, u.user_type,
                   s.revoked_on, s.expires_on
              FROM sys_user_session s JOIN sys_user u ON u.sys_id = s."user"
             WHERE s.sys_id = ?
            """)
        .param(sessionId)
        .query((rs, i) ->
            new PrincipalState(
                rs.getObject("sys_id", UUID.class),
                rs.getString("user_name"),
                rs.getBoolean("active")
                    && !rs.getBoolean("locked_out")
                    && LoginUser.HUMAN.equals(rs.getString("user_type"))
                    && rs.getObject("revoked_on", OffsetDateTime.class) == null,
                rs.getObject("expires_on", OffsetDateTime.class)))
        .optional();
  }

  public record LoginUser(
      UUID sysId,
      String userName,
      String name,
      String passwordHash,
      boolean active,
      boolean lockedOut,
      OffsetDateTime lockedOn,
      String userType,
      String timeZone,
      String language) {

    static final String HUMAN = "human";

    UserInfo info() {
      return new UserInfo(sysId, userName, name, timeZone, language);
    }
  }

  /**
   * @param usable 사용자 활성·미잠금·human, 세션 미폐기
   */
  public record PrincipalState(
      UUID userId, String userName, boolean usable, OffsetDateTime expiresOn) {}
}
