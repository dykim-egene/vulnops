package com.vulnops.platform.security.auth;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.tenant.TenantKey;
import java.sql.ResultSet;
import java.sql.SQLException;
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
 * sys_user_session 접근 (운영 데이터, 캡처 안 함). refresh token은 해시로만 다룬다.
 *
 * <p>임시 직접 SQL (P-03 §9). 호출자가 연 테넌트 트랜잭션의 JdbcClient를 받는다.
 */
@Repository
public class UserSessionRepository {

  static final String CREATED_BY = "system:auth";
  private static final String TABLE = "sys_user_session";

  private final RecordService records;

  public UserSessionRepository(RecordService records) {
    this.records = records;
  }

  public void insert(
      TenantKey key,
      UUID sessionId,
      UUID userId,
      String refreshHash,
      OffsetDateTime expiresOn,
      ClientInfo client) {
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("sys_id", sessionId);
    v.put("user", userId);
    v.put("refresh_hash", refreshHash);
    v.put("issued_on", now);
    v.put("expires_on", expiresOn);
    v.put("last_used_on", now);
    v.put("client_ip", client.ip());
    v.put("user_agent", client.userAgent());
    records.insert(ctx(key), TABLE, v);
  }

  public Optional<SessionRow> findByRefreshHashForUpdate(JdbcClient jdbc, String refreshHash) {
    return jdbc.sql(
            """
            SELECT sys_id, "user", expires_on, revoked_on
              FROM sys_user_session WHERE refresh_hash = ? FOR UPDATE
            """)
        .param(refreshHash)
        .query(UserSessionRepository::row)
        .optional();
  }

  private static SessionRow row(ResultSet rs, int i) throws SQLException {
    return new SessionRow(
        rs.getObject("sys_id", UUID.class),
        rs.getObject("user", UUID.class),
        rs.getObject("expires_on", OffsetDateTime.class),
        rs.getObject("revoked_on", OffsetDateTime.class));
  }

  /** 회전 직전 토큰으로 찾는다 (재사용 감지). */
  public Optional<SessionRow> findByPreviousHash(JdbcClient jdbc, String refreshHash) {
    return jdbc.sql(
            """
            SELECT sys_id, "user", expires_on, revoked_on
              FROM sys_user_session WHERE previous_hash = ?
            """)
        .param(refreshHash)
        .query(UserSessionRepository::row)
        .optional();
  }

  /** 호출자가 {@link #findByRefreshHashForUpdate}로 행을 잠근 트랜잭션 안에서 호출한다. */
  public void rotate(TenantKey key, UUID sessionId, String newRefreshHash) {
    RecordContext ctx = ctx(key);
    RecordData current = records.get(ctx, TABLE, sessionId, DisplayMode.FALSE).orElseThrow();
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("previous_hash", current.get("refresh_hash"));
    v.put("refresh_hash", newRefreshHash);
    v.put("last_used_on", OffsetDateTime.now(ZoneOffset.UTC));
    records.update(ctx, TABLE, sessionId, v, null, false);
  }

  /** 이미 폐기된 세션은 그대로 둔다. */
  public void revoke(TenantKey key, UUID sessionId, String reason) {
    RecordContext ctx = ctx(key);
    records
        .get(ctx, TABLE, sessionId, DisplayMode.FALSE)
        .filter(s -> s.get("revoked_on") == null)
        .ifPresent(s -> {
          Map<String, Object> v = new LinkedHashMap<>();
          v.put("revoked_on", OffsetDateTime.now(ZoneOffset.UTC));
          v.put("revoked_reason", reason);
          records.update(ctx, TABLE, sessionId, v, null, false);
        });
  }

  /** 활성화한 elevated Role (빈 집합이면 null) — P-04 §8.2 */
  public void setElevatedRoles(TenantKey key, UUID sessionId, Set<String> roles) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("elevated_roles", roles.isEmpty() ? null : String.join(",", new TreeSet<>(roles)));
    records.update(ctx(key), TABLE, sessionId, v, null, false);
  }

  /** 가장 시작(대상)·종료(null). 시작·종료 모두 elevated Role과 가장 중 언어를 해제한다 — P-04 §8.3 */
  public void setImpersonatedUser(TenantKey key, UUID sessionId, UUID target) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("impersonated_user", target);
    v.put("elevated_roles", null);
    v.put("impersonation_language", null);
    records.update(ctx(key), TABLE, sessionId, v, null, false);
  }

  /** 가장 중에 고른 언어 (null이면 가장한 사용자의 언어). 사용자 레코드는 바꾸지 않는다 — P-19 §2.1 */
  public void setImpersonationLanguage(TenantKey key, UUID sessionId, String language) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("impersonation_language", language);
    records.update(ctx(key), TABLE, sessionId, v, null, false);
  }

  private static RecordContext ctx(TenantKey key) {
    return RecordContext.system(key, CREATED_BY);
  }

  public record SessionRow(
      UUID sysId, UUID userId, OffsetDateTime expiresOn, OffsetDateTime revokedOn) {}
}
