package com.vulnops.tenant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 테넌트 DB 롤과 스키마 (ADR-001, security.md 멀티테넌시).
 *
 * <ul>
 *   <li>롤 {@code t_{key}}: NOLOGIN. 테넌트 스키마와 그 안의 모든 객체를 소유한다.
 *   <li>앱 DB 사용자는 이 롤에 {@code SET} 권한만 받는다(INHERIT FALSE). 평소에는 테넌트 객체 권한이 없고, 테넌트 작업은 {@link
 *       TenantJdbc}가 트랜잭션 범위에서 {@code SET LOCAL ROLE}로 전환해 실행한다.
 *   <li>테넌트 롤은 platform 스키마와 다른 테넌트 스키마에 권한이 없다.
 * </ul>
 */
@Component
public class TenantDatabase {

  private final JdbcClient jdbc;

  public TenantDatabase(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** 롤·스키마를 만든다. 이미 있으면 건너뛴다(재시도 가능). 식별자는 {@link TenantKey}가 검증한 값이다. */
  public void ensureRoleAndSchema(TenantKey key) {
    String role = '"' + key.roleName() + '"';
    boolean roleExists =
        jdbc.sql("SELECT count(*) FROM pg_roles WHERE rolname = ?")
                .param(key.roleName())
                .query(Long.class)
                .single()
            > 0;
    if (!roleExists) {
      jdbc.sql("CREATE ROLE " + role + " NOLOGIN NOINHERIT").update();
    }
    jdbc.sql("GRANT " + role + " TO CURRENT_USER WITH INHERIT FALSE, SET TRUE").update();
    jdbc.sql("CREATE SCHEMA IF NOT EXISTS " + key.quotedSchema() + " AUTHORIZATION " + role)
        .update();
    jdbc.sql("REVOKE ALL ON SCHEMA " + key.quotedSchema() + " FROM PUBLIC").update();
  }
}
