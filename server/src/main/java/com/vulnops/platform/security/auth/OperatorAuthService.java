package com.vulnops.platform.security.auth;

import com.vulnops.common.ApiException;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 플랫폼 운영자 로그인 (P-04 §4). platform 스키마의 {@code platform_operator}를 쓰며 테넌트 데이터가 아니므로 레코드 엔진 대상이 아니다.
 * refresh token 없이 짧은 access token만 발급한다. 실패 5회 시 잠금, 해제는 DB 운영 작업.
 */
@Service
public class OperatorAuthService {

  static final int MAX_FAILED = 5;
  private static final Logger log = LoggerFactory.getLogger(OperatorAuthService.class);

  private final JdbcClient jdbc;
  private final PasswordEncoder passwordEncoder;
  private final TokenService tokens;
  private final LoginRateLimiter rateLimiter;
  private final String dummyHash;

  public OperatorAuthService(
      JdbcClient jdbc,
      PasswordEncoder passwordEncoder,
      TokenService tokens,
      LoginRateLimiter rateLimiter) {
    this.jdbc = jdbc;
    this.passwordEncoder = passwordEncoder;
    this.tokens = tokens;
    this.rateLimiter = rateLimiter;
    this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
  }

  /** 실패 기록이 커밋되도록 예외 대신 빈 값을 돌려주고, 호출자(컨트롤러)가 401로 바꾼다. */
  @Transactional
  public Optional<OperatorToken> login(String userName, String password, ClientInfo client) {
    rateLimiter.check("platform|" + client.ip());
    Optional<Operator> found =
        jdbc.sql(
                """
                SELECT sys_id, user_name, password_hash, active, locked_out
                  FROM platform.platform_operator WHERE user_name = ? FOR UPDATE
                """)
            .param(userName)
            .query((rs, i) ->
                new Operator(
                    rs.getObject("sys_id", UUID.class),
                    rs.getString("user_name"),
                    rs.getString("password_hash"),
                    rs.getBoolean("active"),
                    rs.getBoolean("locked_out")))
            .optional();
    if (found.isEmpty() || found.get().passwordHash() == null) {
      passwordEncoder.matches(password, dummyHash);
      log.info("operator login failed ip={}", client.ip());
      return Optional.empty();
    }
    Operator op = found.get();
    boolean ok = passwordEncoder.matches(password, op.passwordHash());
    if (!ok && !op.lockedOut()) {
      jdbc.sql(
              """
              UPDATE platform.platform_operator
                 SET failed_attempts = failed_attempts + 1,
                     locked_out = failed_attempts + 1 >= ?
               WHERE sys_id = ?
              """)
          .param(MAX_FAILED)
          .param(op.sysId())
          .update();
    }
    if (!ok || !op.active() || op.lockedOut()) {
      log.info("operator login failed user={} ip={}", userName, client.ip());
      return Optional.empty();
    }
    jdbc.sql(
            """
            UPDATE platform.platform_operator SET failed_attempts = 0, last_login_time = now()
             WHERE sys_id = ?
            """)
        .param(op.sysId())
        .update();
    log.info("operator login succeeded user={} ip={}", userName, client.ip());
    return Optional.of(
        new OperatorToken(
            tokens.operatorAccessToken(op.sysId(), op.userName()),
            tokens.operatorAccessTtlSeconds()));
  }

  /** 요청마다 운영자가 여전히 활성인지 확인한다 (요청량이 적어 캐시하지 않음). */
  public boolean isUsable(UUID operatorId) {
    return jdbc.sql(
            "SELECT active AND NOT locked_out FROM platform.platform_operator WHERE sys_id = ?")
        .param(operatorId)
        .query(Boolean.class)
        .optional()
        .orElse(false);
  }

  public static ApiException invalidCredentials() {
    return LoginService.invalidCredentials();
  }

  record Operator(
      UUID sysId, String userName, String passwordHash, boolean active, boolean lockedOut) {}

  public record OperatorToken(String accessToken, long expiresIn) {}
}
