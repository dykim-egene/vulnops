package com.vulnops.platform.security.auth;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * sys_user_session 접근 (운영 데이터, 캡처 안 함). refresh token은 해시로만 다룬다.
 *
 * <p>임시 직접 SQL (P-03 §9). 호출자가 연 테넌트 트랜잭션의 JdbcClient를 받는다.
 */
@Repository
public class UserSessionRepository {

  static final String CREATED_BY = "system:auth";

  public void insert(
      JdbcClient jdbc,
      UUID sessionId,
      UUID userId,
      String refreshHash,
      OffsetDateTime expiresOn,
      ClientInfo client) {
    jdbc.sql(
            """
            INSERT INTO sys_user_session
              (sys_id, sys_created_by, sys_updated_by, "user", refresh_hash, issued_on, expires_on,
               last_used_on, client_ip, user_agent)
            VALUES (?, ?, ?, ?, ?, now(), ?, now(), ?, ?)
            """)
        .param(sessionId)
        .param(CREATED_BY)
        .param(CREATED_BY)
        .param(userId)
        .param(refreshHash)
        .param(expiresOn)
        .param(client.ip())
        .param(client.userAgent())
        .update();
  }

  public Optional<SessionRow> findByRefreshHashForUpdate(JdbcClient jdbc, String refreshHash) {
    return jdbc.sql(
            """
            SELECT sys_id, "user", expires_on, revoked_on
              FROM sys_user_session WHERE refresh_hash = ? FOR UPDATE
            """)
        .param(refreshHash)
        .query((rs, i) ->
            new SessionRow(
                rs.getObject("sys_id", UUID.class),
                rs.getObject("user", UUID.class),
                rs.getObject("expires_on", OffsetDateTime.class),
                rs.getObject("revoked_on", OffsetDateTime.class)))
        .optional();
  }

  /** 회전 직전 토큰으로 찾는다 (재사용 감지). */
  public Optional<UUID> findByPreviousHash(JdbcClient jdbc, String refreshHash) {
    return jdbc.sql("SELECT sys_id FROM sys_user_session WHERE previous_hash = ?")
        .param(refreshHash)
        .query(UUID.class)
        .optional();
  }

  public void rotate(JdbcClient jdbc, UUID sessionId, String newRefreshHash) {
    jdbc.sql(
            """
            UPDATE sys_user_session
               SET previous_hash = refresh_hash, refresh_hash = ?, last_used_on = now()
             WHERE sys_id = ?
            """)
        .param(newRefreshHash)
        .param(sessionId)
        .update();
  }

  public void revoke(JdbcClient jdbc, UUID sessionId, String reason) {
    jdbc.sql(
            """
            UPDATE sys_user_session SET revoked_on = now(), revoked_reason = ?
             WHERE sys_id = ? AND revoked_on IS NULL
            """)
        .param(reason)
        .param(sessionId)
        .update();
  }

  public record SessionRow(
      UUID sysId, UUID userId, OffsetDateTime expiresOn, OffsetDateTime revokedOn) {}
}
