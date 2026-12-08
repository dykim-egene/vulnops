package com.vulnops.platform.security.auth;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.tenant.TenantKey;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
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

  /** 가장 대상으로 쓸 수 있는 사용자(활성·미잠금·human)의 정보 */
  public Optional<UserInfo> findUsableInfo(JdbcClient jdbc, UUID userId) {
    return jdbc.sql(
            """
            SELECT sys_id, user_name, name, time_zone, language FROM sys_user
             WHERE sys_id = ? AND active AND NOT locked_out AND user_type = ?
            """)
        .param(userId)
        .param(LoginUser.HUMAN)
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

  /**
   * @param language 새로 저장할 사용자 언어, 바꾸지 않으면 null (P-19 §2.1)
   */
  public void recordSuccess(TenantKey key, UUID userId, String language) {
    Map<String, Object> changes = new LinkedHashMap<>();
    changes.put("failed_attempts", 0);
    changes.put("last_login_time", OffsetDateTime.now(ZoneOffset.UTC));
    if (language != null) {
      changes.put("language", language);
    }
    records.update(RecordContext.system(key, AUTH_USER), USER_TABLE, userId, changes, null, false);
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

  /** 요청마다 확인하는 사용자·세션 상태. Impersonate 중이면 대상 사용자 상태도 함께 읽는다 (P-04 §8.3). */
  public Optional<PrincipalState> principalState(JdbcClient jdbc, UUID sessionId) {
    return jdbc.sql(
            """
            SELECT u.sys_id, u.user_name, u.active, u.locked_out, u.user_type, u.language,
                   u.time_zone,
                   s.revoked_on, s.expires_on, s.elevated_roles,
                   i.sys_id AS imp_id, i.user_name AS imp_name, i.active AS imp_active,
                   i.locked_out AS imp_locked_out, i.user_type AS imp_user_type,
                   coalesce(s.impersonation_language, i.language) AS imp_language,
                   i.time_zone AS imp_time_zone
              FROM sys_user_session s
              JOIN sys_user u ON u.sys_id = s."user"
              LEFT JOIN sys_user i ON i.sys_id = s.impersonated_user
             WHERE s.sys_id = ?
            """)
        .param(sessionId)
        .query((rs, i) -> {
          UUID impId = rs.getObject("imp_id", UUID.class);
          Impersonated imp =
              impId == null
                  ? null
                  : new Impersonated(
                      impId,
                      rs.getString("imp_name"),
                      usableUser(
                          rs.getBoolean("imp_active"),
                          rs.getBoolean("imp_locked_out"),
                          rs.getString("imp_user_type")),
                      rs.getString("imp_language"),
                      rs.getString("imp_time_zone"));
          return new PrincipalState(
              rs.getObject("sys_id", UUID.class),
              rs.getString("user_name"),
              usableUser(
                      rs.getBoolean("active"),
                      rs.getBoolean("locked_out"),
                      rs.getString("user_type"))
                  && rs.getObject("revoked_on", OffsetDateTime.class) == null,
              rs.getObject("expires_on", OffsetDateTime.class),
              splitRoles(rs.getString("elevated_roles")),
              imp,
              rs.getString("language"),
              rs.getString("time_zone"));
        })
        .optional();
  }

  /** 로그인·가장 대상으로 쓸 수 있는 사용자: 활성·미잠금·human */
  static boolean usableUser(boolean active, boolean lockedOut, String userType) {
    return active && !lockedOut && LoginUser.HUMAN.equals(userType);
  }

  /** sys_user_session.elevated_roles (쉼표 구분) */
  static Set<String> splitRoles(String value) {
    if (value == null || value.isBlank()) {
      return Set.of();
    }
    Set<String> roles = new TreeSet<>();
    for (String r : value.split(",")) {
      if (!r.isBlank()) {
        roles.add(r.trim());
      }
    }
    return Set.copyOf(roles);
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

    UserInfo info(String language) {
      return new UserInfo(sysId, userName, name, timeZone, language);
    }
  }

  /**
   * @param userId 세션의 실제 로그인 사용자
   * @param usable 사용자 활성·미잠금·human, 세션 미폐기
   * @param elevatedRoles 세션에서 활성화한 elevated Role
   * @param impersonated 가장 대상 (없으면 null)
   */
  public record PrincipalState(
      UUID userId,
      String userName,
      boolean usable,
      OffsetDateTime expiresOn,
      Set<String> elevatedRoles,
      Impersonated impersonated,
      String language,
      String timeZone) {}

  /**
   * @param usable 대상 사용자 활성·미잠금·human
   * @param language 가장 중에 고른 언어, 없으면 대상 사용자의 언어 (P-19 §2.1)
   */
  public record Impersonated(
      UUID userId, String userName, boolean usable, String language, String timeZone) {}
}
