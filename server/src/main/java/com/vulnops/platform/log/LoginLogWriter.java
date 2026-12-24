package com.vulnops.platform.log;

import com.vulnops.common.RequestId;
import com.vulnops.common.SysIds;
import com.vulnops.platform.security.auth.ClientInfo;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 로그인 기록 (P-17 §A.4). 로그 테이블 자체 기록이라 레코드 엔진을 거치지 않는다 (server/CLAUDE.md 예외). 로그인 트랜잭션이 끝난 뒤에 부른다. 기록
 * 실패는 로그인을 막지 않는다.
 *
 * <p>없는 사용자로 실패했을 때 입력한 이름은 받지 않는다. 이름 칸에 비밀번호를 잘못 입력하는 일이 있다.
 */
@Component
public class LoginLogWriter {

  public static final String TABLE = "sys_login_log";

  private static final int MAX_IP = 45;
  private static final String WRITER = "system:auth";
  private static final Logger log = LoggerFactory.getLogger(LoginLogWriter.class);

  private final TenantJdbc tenantJdbc;

  public LoginLogWriter(TenantJdbc tenantJdbc) {
    this.tenantJdbc = tenantJdbc;
  }

  public enum Event {
    LOGIN("login", null),
    UNKNOWN_USER("login_failed", "unknown_user"),
    BAD_PASSWORD("login_failed", "bad_password"),
    LOCKED("login_failed", "locked"),
    INACTIVE("login_failed", "inactive"),
    LOGOUT("logout", null),
    TOKEN_REUSE("token_reuse", null);

    private final String event;
    private final String reason;

    Event(String event, String reason) {
      this.event = event;
      this.reason = reason;
    }
  }

  /**
   * @param user 없는 사용자면 null
   */
  public void write(TenantKey tenant, Event event, UUID user, ClientInfo client) {
    try {
      String ip = client.ip();
      tenantJdbc.inNewTenantTransaction(
          tenant,
          jdbc ->
              jdbc.sql(
                      """
                      INSERT INTO "sys_login_log" ("sys_id", "sys_created_by", "sys_updated_by",
                             "user", "event", "reason", "client_ip", "user_agent", "request_id")
                      VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                      """)
                  .params(
                      SysIds.newId(),
                      WRITER,
                      WRITER,
                      user,
                      event.event,
                      event.reason,
                      ip != null && ip.length() > MAX_IP ? ip.substring(0, MAX_IP) : ip,
                      client.userAgent(),
                      RequestId.current())
                  .update());
    } catch (RuntimeException e) {
      log.warn("Failed to write the login log of {}: {}", tenant, e.getClass().getSimpleName());
    }
  }
}
