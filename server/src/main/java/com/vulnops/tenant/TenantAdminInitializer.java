package com.vulnops.tenant;

import com.vulnops.common.SysIds;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 새 테넌트의 초기 admin 사용자. 테넌트마다 비밀번호가 다르므로 baseline 패키지가 아니라 프로비저닝 단계에서 만든다.
 *
 * <p>부트스트랩 예외(server/CLAUDE.md): RecordService(M2) 이전 단계라 직접 기록한다.
 */
@Component
public class TenantAdminInitializer {

  static final String ADMIN_USER = "admin";
  static final String CREATED_BY = "system:provisioner";

  private final TenantJdbc tenantJdbc;
  private final PasswordEncoder passwordEncoder;

  public TenantAdminInitializer(TenantJdbc tenantJdbc, PasswordEncoder passwordEncoder) {
    this.tenantJdbc = tenantJdbc;
    this.passwordEncoder = passwordEncoder;
  }

  /** admin이 없을 때만 만든다. 있으면 비밀번호를 바꾸지 않는다. */
  public boolean ensureAdmin(TenantKey key, String rawPassword) {
    return Boolean.TRUE.equals(
        tenantJdbc.inTenant(
            key,
            jdbc -> {
              if (jdbc.sql("SELECT count(*) FROM sys_user WHERE user_name = ?")
                      .param(ADMIN_USER)
                      .query(Long.class)
                      .single()
                  > 0) {
                return false;
              }
              if (rawPassword == null || rawPassword.isBlank()) {
                throw new IllegalArgumentException("admin password is required");
              }
              UUID userId = SysIds.newId();
              jdbc.sql(
                      """
                      INSERT INTO sys_user
                        (sys_id, sys_created_by, sys_updated_by, user_name, name, password_hash)
                      VALUES (?, ?, ?, ?, ?, ?)
                      """)
                  .param(userId)
                  .param(CREATED_BY)
                  .param(CREATED_BY)
                  .param(ADMIN_USER)
                  .param("System Administrator")
                  .param(passwordEncoder.encode(rawPassword))
                  .update();
              UUID roleId = roleId(jdbc, "admin");
              jdbc.sql(
                      """
                      INSERT INTO sys_user_has_role (sys_id, sys_created_by, sys_updated_by, "user", "role")
                      VALUES (?, ?, ?, ?, ?)
                      """)
                  .param(SysIds.newId())
                  .param(CREATED_BY)
                  .param(CREATED_BY)
                  .param(userId)
                  .param(roleId)
                  .update();
              return true;
            }));
  }

  private static UUID roleId(JdbcClient jdbc, String name) {
    return jdbc.sql("SELECT sys_id FROM sys_user_role WHERE name = ?")
        .param(name)
        .query(UUID.class)
        .optional()
        .orElseThrow(() -> new IllegalStateException("baseline role missing: " + name));
  }
}
