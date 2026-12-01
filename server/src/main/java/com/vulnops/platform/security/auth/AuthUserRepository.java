package com.vulnops.platform.security.auth;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.tenant.TenantKey;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 인증에 필요한 sys_user·Role·시스템 속성 접근. 호출자가 연 테넌트 트랜잭션의 JdbcClient를 받는다.
 *
 * <p>쓰기(로그인 기록: 실패 횟수·잠금·마지막 로그인)는 레코드 엔진(system, 작성자 {@value #AUTH_USER})으로 한다 (P-03 §9). 일반 쓰기와
 * 같이 sys_mod_count가 오른다. 읽기는 인증 내부 예외로 직접 SQL이다: 레코드 엔진은 비밀번호 해시를 읽지 않고 행 잠금(FOR UPDATE)을 제공하지 않는다.
 * 식별자는 고정, 값은 바인딩.
 */
@Repository
public class AuthUserRepository {

  static final String AUTH_USER = "system:auth";
  private static final String USER_TABLE = "sys_user";

  private final RecordService records;

  public AuthUserRepository(RecordService records) {
    this.records = records;
  }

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

  /** 실패 횟수 +1, {@code maxAttempts}에 도달하면 잠금. 호출자가 {@link #findForLogin}으로 행을 잠근 트랜잭션 안에서 호출한다. */
  public void recordFailure(TenantKey key, UUID userId, int maxAttempts) {
    RecordContext ctx = RecordContext.system(key, AUTH_USER);
    RecordData user = records.get(ctx, USER_TABLE, userId, DisplayMode.FALSE).orElseThrow();
    int failed = (user.get("failed_attempts") instanceof Integer n ? n : 0) + 1;
    boolean wasLocked = Boolean.TRUE.equals(user.get("locked_out"));
    Map<String, Object> changes = new LinkedHashMap<>();
    changes.put("failed_attempts", failed);
    if (!wasLocked && failed >= maxAttempts) {
      changes.put("locked_out", true);
      changes.put("locked_on", OffsetDateTime.now(ZoneOffset.UTC));
    }
    records.update(ctx, USER_TABLE, userId, changes, null, false);
  }

  public void unlock(TenantKey key, UUID userId) {
    Map<String, Object> changes = new LinkedHashMap<>();
    changes.put("failed_attempts", 0);
    changes.put("locked_out", false);
    changes.put("locked_on", null);
    records.update(RecordContext.system(key, AUTH_USER), USER_TABLE, userId, changes, null, false);
  }

  public void recordSuccess(TenantKey key, UUID userId) {
    Map<String, Object> changes = new LinkedHashMap<>();
    changes.put("failed_attempts", 0);
    changes.put("last_login_time", OffsetDateTime.now(ZoneOffset.UTC));
    records.update(RecordContext.system(key, AUTH_USER), USER_TABLE, userId, changes, null, false);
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
