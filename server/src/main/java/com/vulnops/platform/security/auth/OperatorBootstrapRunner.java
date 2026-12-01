package com.vulnops.platform.security.auth;

import com.vulnops.common.SysIds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * local 프로필에서 운영자 계정이 없으면 만든다. 이미 있으면 비밀번호를 덮어쓰지 않는다. platform 스키마 데이터라 레코드 엔진 대상이 아니다 ({@link
 * OperatorAuthService}와 같은 경로).
 */
@Component
public class OperatorBootstrapRunner implements ApplicationRunner {

  static final int MIN_PASSWORD_LENGTH = 12;
  private static final Logger log = LoggerFactory.getLogger(OperatorBootstrapRunner.class);

  private final OperatorBootstrapProperties properties;
  private final JdbcClient jdbc;
  private final PasswordEncoder passwordEncoder;

  public OperatorBootstrapRunner(
      OperatorBootstrapProperties properties, JdbcClient jdbc, PasswordEncoder passwordEncoder) {
    this.properties = properties;
    this.jdbc = jdbc;
    this.passwordEncoder = passwordEncoder;
  }

  @Override
  public void run(ApplicationArguments args) {
    bootstrap();
  }

  /**
   * @return 새로 만들었으면 true
   */
  boolean bootstrap() {
    if (!properties.enabled()) {
      return false;
    }
    String password = properties.password();
    if (password == null || password.isBlank()) {
      log.info("Operator bootstrap skipped: VULNOPS_BOOTSTRAP_OPERATOR_PASSWORD is not set");
      return false;
    }
    if (password.length() < MIN_PASSWORD_LENGTH) {
      throw new IllegalStateException(
          "VULNOPS_BOOTSTRAP_OPERATOR_PASSWORD must be at least "
              + MIN_PASSWORD_LENGTH
              + " characters");
    }
    int inserted =
        jdbc.sql(
                """
                INSERT INTO platform.platform_operator (sys_id, user_name, name, password_hash)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (user_name) DO NOTHING
                """)
            .param(SysIds.newId())
            .param(properties.userName())
            .param("Bootstrap operator")
            .param(passwordEncoder.encode(password))
            .update();
    if (inserted > 0) {
      log.info("Bootstrap operator created: {}", properties.userName());
    }
    return inserted > 0;
  }
}
