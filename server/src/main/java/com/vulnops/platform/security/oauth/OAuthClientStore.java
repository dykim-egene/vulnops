package com.vulnops.platform.security.oauth;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 토큰 발급·검증용 {@code sys_oauth_client} 조회 (P-10 §5.3·§5.4). secret 해시는 레코드 엔진 조회에 나오지 않으므로(password
 * 타입) 인증 경로 전용으로 직접 읽는다 (AuthUserRepository의 password_hash 조회와 같음). 쓰기는 모두 RecordService로 한다.
 */
@Repository
public class OAuthClientStore {

  public static final String TABLE = "sys_oauth_client";
  public static final String INTEGRATION = "integration";

  /**
   * @param usable client active + 사용자 활성·미잠금·integration
   */
  public record ClientState(
      UUID sysId,
      String clientId,
      String secretHash,
      boolean usable,
      UUID userId,
      String userName,
      int tokenTtl,
      String allowedIps,
      Integer rateLimitPerMinute,
      String language,
      String timeZone) {}

  public Optional<ClientState> findByClientId(JdbcClient jdbc, String clientId) {
    return find(jdbc, "c.client_id = ?", clientId);
  }

  public Optional<ClientState> findBySysId(JdbcClient jdbc, UUID sysId) {
    return find(jdbc, "c.sys_id = ?", sysId);
  }

  private static Optional<ClientState> find(JdbcClient jdbc, String where, Object param) {
    return jdbc.sql(
            """
            SELECT c.sys_id, c.client_id, c.secret_hash, c.active, c.token_ttl, c.allowed_ips,
                   c.rate_limit_per_minute,
                   u.sys_id AS user_id, u.user_name, u.active AS user_active, u.locked_out,
                   u.user_type, u.language, u.time_zone
              FROM sys_oauth_client c
              JOIN sys_user u ON u.sys_id = c."user"
             WHERE\s\
            """
                + where)
        .param(param)
        .query((rs, i) ->
            new ClientState(
                rs.getObject("sys_id", UUID.class),
                rs.getString("client_id"),
                rs.getString("secret_hash"),
                rs.getBoolean("active")
                    && rs.getBoolean("user_active")
                    && !rs.getBoolean("locked_out")
                    && INTEGRATION.equals(rs.getString("user_type")),
                rs.getObject("user_id", UUID.class),
                rs.getString("user_name"),
                rs.getInt("token_ttl"),
                rs.getString("allowed_ips"),
                rs.getObject("rate_limit_per_minute", Integer.class),
                rs.getString("language"),
                rs.getString("time_zone")))
        .optional();
  }
}
