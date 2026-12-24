package com.vulnops.platform.security.auth;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.common.SysIds;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.log.LoginLogWriter;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.security.auth.AuthUserRepository.LoginUser;
import com.vulnops.platform.security.auth.UserSessionRepository.SessionRow;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantRecord;
import com.vulnops.tenant.TenantSite;
import com.vulnops.tenant.TenantStatus;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 테넌트 사용자 로그인·refresh·로그아웃 (P-04 §4).
 *
 * <p>실패 응답은 원인과 무관하게 하나({@link #invalidCredentials()})다. 실패 기록(실패 횟수·잠금·세션 폐기)이 커밋되도록 트랜잭션 안에서는 예외를
 * 던지지 않고 결과를 돌려준 뒤 밖에서 401을 던진다. 로그에는 tenant·user_name·IP만 남긴다 (없는 사용자면 입력한 이름도 남기지 않는다, P-17
 * §A.4).
 */
@Service
public class LoginService {

  static final String PROP_MAX_FAILED = "vulnops.security.login.max_failed_attempts";
  static final String PROP_LOCKOUT_MINUTES = "vulnops.security.login.lockout_minutes";
  private static final Logger log = LoggerFactory.getLogger(LoginService.class);

  private final TenantJdbc tenantJdbc;
  private final PlatformTenantRepository tenants;
  private final AuthUserRepository users;
  private final UserSessionRepository sessions;
  private final TokenService tokens;
  private final PrincipalService principals;
  private final PasswordEncoder passwordEncoder;
  private final LoginRateLimiter rateLimiter;
  private final TranslationService translations;
  private final RecordService records;
  private final TenantSite site;
  private final LoginLogWriter loginLog;

  /** 사용자가 없을 때도 같은 비용의 검증을 해서 응답 시간으로 존재 여부가 드러나지 않게 한다. */
  private final String dummyHash;

  public LoginService(
      TenantJdbc tenantJdbc,
      PlatformTenantRepository tenants,
      AuthUserRepository users,
      UserSessionRepository sessions,
      TokenService tokens,
      PrincipalService principals,
      PasswordEncoder passwordEncoder,
      LoginRateLimiter rateLimiter,
      TranslationService translations,
      RecordService records,
      TenantSite site,
      LoginLogWriter loginLog) {
    this.tenantJdbc = tenantJdbc;
    this.tenants = tenants;
    this.users = users;
    this.sessions = sessions;
    this.tokens = tokens;
    this.principals = principals;
    this.passwordEncoder = passwordEncoder;
    this.rateLimiter = rateLimiter;
    this.translations = translations;
    this.records = records;
    this.site = site;
    this.loginLog = loginLog;
    this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
  }

  /**
   * @param language 로그인 화면에서 고른 언어 (없으면 null). 이 테넌트의 활성 언어일 때만 저장한다 (P-19 §2.1)
   */
  public AuthTokens login(
      String tenant, String userName, String password, String language, ClientInfo client) {
    rateLimiter.check("tenant|" + client.ip() + "|" + tenant);
    if (!site.allowsCurrentRequest(tenant)) {
      log.info("login failed: tenant does not match the address ip={}", client.ip());
      throw invalidCredentials();
    }
    TenantKey key = activeTenant(tenant).orElse(null);
    if (key == null) {
      dummyVerify(password);
      log.info("login failed: unknown tenant ip={}", client.ip());
      throw invalidCredentials();
    }
    LoginAttempt result =
        tenantJdbc.inTenant(
            key, jdbc -> attemptLogin(jdbc, key, userName, password, language, client));
    // 트랜잭션이 끝난 뒤에 남긴다 (안에서 남기면 연결을 두 개 쓴다)
    loginLog.write(key, result.event(), result.user(), client);
    if (result.tokens() == null) {
      throw invalidCredentials();
    }
    log.info("login succeeded tenant={} user={} ip={}", key, userName, client.ip());
    return result.tokens();
  }

  /**
   * @param user 없는 사용자면 null
   * @param tokens 실패면 null
   */
  private record LoginAttempt(LoginLogWriter.Event event, UUID user, AuthTokens tokens) {}

  private LoginAttempt attemptLogin(
      JdbcClient jdbc,
      TenantKey key,
      String userName,
      String password,
      String language,
      ClientInfo client) {
    LoginUser user = users.findForLogin(jdbc, userName).orElse(null);
    if (user == null || user.passwordHash() == null) {
      dummyVerify(password);
      if (user == null) {
        log.info("login failed: unknown user tenant={} ip={}", key, client.ip());
        return new LoginAttempt(LoginLogWriter.Event.UNKNOWN_USER, null, null);
      }
      log.info("login failed: no password tenant={} user={} ip={}", key, userName, client.ip());
      return new LoginAttempt(LoginLogWriter.Event.INACTIVE, user.sysId(), null);
    }
    boolean locked = user.lockedOut();
    int lockoutMinutes = users.intProperty(jdbc, PROP_LOCKOUT_MINUTES, 15);
    if (locked
        && lockoutMinutes > 0
        && user.lockedOn() != null
        && user.lockedOn().plusMinutes(lockoutMinutes).isBefore(OffsetDateTime.now())) {
      users.unlock(key, user.sysId());
      locked = false;
    }
    boolean passwordOk = passwordEncoder.matches(password, user.passwordHash());
    if (locked) {
      log.info("login failed: locked tenant={} user={} ip={}", key, userName, client.ip());
      return new LoginAttempt(LoginLogWriter.Event.LOCKED, user.sysId(), null);
    }
    if (!passwordOk) {
      users.recordFailure(key, user.sysId(), users.intProperty(jdbc, PROP_MAX_FAILED, 5));
      log.info("login failed: bad password tenant={} user={} ip={}", key, userName, client.ip());
      return new LoginAttempt(LoginLogWriter.Event.BAD_PASSWORD, user.sysId(), null);
    }
    if (!user.active() || !LoginUser.HUMAN.equals(user.userType())) {
      log.info(
          "login failed: inactive or non-human tenant={} user={} ip={}",
          key,
          userName,
          client.ip());
      return new LoginAttempt(LoginLogWriter.Event.INACTIVE, user.sysId(), null);
    }
    boolean changeLanguage =
        language != null
            && !language.equals(user.language())
            && translations.isActive(key, language);
    users.recordSuccess(key, user.sysId(), changeLanguage ? language : null);
    UUID sessionId = SysIds.newId();
    String refresh = tokens.newRefreshToken(key);
    sessions.insert(
        key,
        sessionId,
        user.sysId(),
        TokenService.hash(refresh),
        OffsetDateTime.now().plus(tokens.refreshTtl()),
        client);
    AuthTokens issued =
        issue(
            key, user.info(changeLanguage ? language : user.language()), sessionId, refresh, null);
    return new LoginAttempt(LoginLogWriter.Event.LOGIN, user.sysId(), issued);
  }

  /** refresh token 회전. 직전 토큰 재사용이 감지되면 그 세션을 폐기한다. */
  public AuthTokens refresh(String refreshToken, ClientInfo client) {
    TenantKey key = TokenService.tenantOf(refreshToken);
    if (key == null
        || !site.allowsCurrentRequest(key.value())
        || activeTenant(key.value()).isEmpty()) {
      throw invalidCredentials();
    }
    String hash = TokenService.hash(refreshToken);
    RefreshOutcome outcome = tenantJdbc.inTenant(key, jdbc -> attemptRefresh(jdbc, key, hash));
    if (outcome.revokedSession() != null) {
      SessionRow reused = outcome.revokedSession();
      principals.evict(key, reused.sysId());
      log.warn("refresh token reuse detected tenant={} ip={}", key, client.ip());
      // 이미 폐기한 세션이면 같은 토큰을 되풀이해 보내는 것이다. 기록은 한 번만
      if (reused.revokedOn() == null) {
        loginLog.write(key, LoginLogWriter.Event.TOKEN_REUSE, reused.userId(), client);
      }
    }
    if (outcome.tokens() == null) {
      throw invalidCredentials();
    }
    return outcome.tokens();
  }

  private RefreshOutcome attemptRefresh(JdbcClient jdbc, TenantKey key, String hash) {
    Optional<SessionRow> found = sessions.findByRefreshHashForUpdate(jdbc, hash);
    if (found.isEmpty()) {
      Optional<SessionRow> reused = sessions.findByPreviousHash(jdbc, hash);
      reused.ifPresent(s -> sessions.revoke(key, s.sysId(), "reuse_detected"));
      return new RefreshOutcome(null, reused.orElse(null));
    }
    SessionRow session = found.get();
    if (session.revokedOn() != null || session.expiresOn().isBefore(OffsetDateTime.now())) {
      return new RefreshOutcome(null, null);
    }
    AuthUserRepository.PrincipalState state =
        users.principalState(jdbc, session.sysId()).orElse(null);
    if (state == null || !state.usable()) {
      return new RefreshOutcome(null, null);
    }
    // 가장 중인 세션은 refresh 후에도 가장 상태를 유지한다 (P-04 §8.3). 실제 사용자 admin 여부는 요청마다 PrincipalService가 확인
    AuthUserRepository.Impersonated imp = state.impersonated();
    if (imp != null && !imp.usable()) {
      return new RefreshOutcome(null, null);
    }
    UserInfo info =
        users.findInfo(jdbc, imp == null ? session.userId() : imp.userId()).orElse(null);
    if (info == null) {
      return new RefreshOutcome(null, null);
    }
    AuthenticatedUser.Impersonator actor =
        imp == null ? null : new AuthenticatedUser.Impersonator(state.userId(), state.userName());
    String refresh = tokens.newRefreshToken(key);
    sessions.rotate(key, session.sysId(), TokenService.hash(refresh));
    return new RefreshOutcome(
        issue(
            key,
            imp == null ? info : info.withLanguage(imp.language()),
            session.sysId(),
            refresh,
            actor),
        null);
  }

  /** 세션 폐기. 토큰이 없거나 이미 폐기됐어도 조용히 끝낸다. */
  public void logout(String refreshToken, ClientInfo client) {
    TenantKey key = TokenService.tenantOf(refreshToken);
    if (key == null
        || !site.allowsCurrentRequest(key.value())
        || activeTenant(key.value()).isEmpty()) {
      return;
    }
    String hash = TokenService.hash(refreshToken);
    Optional<SessionRow> revoked =
        tenantJdbc.inTenant(
            key,
            jdbc -> {
              Optional<SessionRow> s = sessions.findByRefreshHashForUpdate(jdbc, hash);
              s.ifPresent(row -> sessions.revoke(key, row.sysId(), "logout"));
              return s;
            });
    revoked.ifPresent(s -> {
      principals.evict(key, s.sysId());
      if (s.revokedOn() == null) {
        loginLog.write(key, LoginLogWriter.Event.LOGOUT, s.userId(), client);
      }
    });
  }

  /**
   * 본인 언어 변경 (P-19 §2.1). 일반 사용자에게 sys_user 쓰기 ACL을 열지 않고 이 필드만 저장한다. 커밋되면 principal 캐시가 비워져 다음
   * 요청부터 적용된다.
   *
   * <p>가장 중에는 이 세션에만 적용하고 가장한 사용자의 설정은 바꾸지 않는다. 가장을 끝내면 사라진다.
   *
   * @param language null이면 테넌트 기본 언어(가장 중이면 가장한 사용자의 언어)를 따른다
   */
  public UserInfo changeLanguage(AuthenticatedUser user, String language) {
    RecordContext ctx = RecordContext.currentUser();
    if (language != null && !translations.isActive(user.tenant(), language)) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "INVALID_LANGUAGE",
          Msg.of("server.i18n.language.notActive", language));
    }
    if (user.impersonating()) {
      sessions.setImpersonationLanguage(user.tenant(), user.sessionId(), language);
      principals.evict(user.tenant(), user.sessionId());
      UserInfo target =
          userInfo(user.tenant(), user.userSysId()).orElseThrow(LoginService::invalidCredentials);
      return language == null ? target : target.withLanguage(language);
    }
    records.update(
        ctx.elevated(),
        "sys_user",
        user.userSysId(),
        Collections.singletonMap("language", language),
        null,
        false);
    return userInfo(user.tenant(), user.userSysId()).orElseThrow(LoginService::invalidCredentials);
  }

  public Optional<UserInfo> userInfo(TenantKey tenant, UUID userId) {
    return tenantJdbc.inTenant(tenant, jdbc -> users.findInfo(jdbc, userId));
  }

  private AuthTokens issue(
      TenantKey key,
      UserInfo user,
      UUID sessionId,
      String refresh,
      AuthenticatedUser.Impersonator actor) {
    String access = tokens.tenantAccessToken(key, user.sysId(), user.userName(), sessionId, actor);
    return new AuthTokens(access, tokens.accessTtl().toSeconds(), refresh, user);
  }

  private Optional<TenantKey> activeTenant(String tenant) {
    TenantKey key;
    try {
      key = TenantKey.of(tenant);
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
    return tenants.find(key).filter(t -> t.status() == TenantStatus.ACTIVE).map(TenantRecord::key);
  }

  private void dummyVerify(String password) {
    passwordEncoder.matches(password == null ? "" : password, dummyHash);
  }

  static ApiException invalidCredentials() {
    return new ApiException(
        HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", Msg.of("server.auth.invalidCredentials"));
  }

  private record RefreshOutcome(AuthTokens tokens, SessionRow revokedSession) {}
}
