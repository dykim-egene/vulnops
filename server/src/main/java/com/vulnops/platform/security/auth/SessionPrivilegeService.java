package com.vulnops.platform.security.auth;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.pipeline.AuditWriter;
import com.vulnops.platform.security.role.RoleResolver;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 세션 단위 권한 변경: elevated Role 활성화(P-04 §8.2)와 Impersonate(§8.3). 상태는 sys_user_session에 두고, 바꾼 뒤 해당
 * 세션의 인증 캐시를 비운다.
 */
@Service
public class SessionPrivilegeService {

  static final String ADMIN = "admin";

  /** 세션 이벤트 감사 (P-11 §A.6) */
  static final String SESSION_TABLE = "sys_user_session";

  static final String ELEVATED_ROLES = "elevated_roles";
  static final String IMPERSONATING = "impersonating";
  private static final Logger log = LoggerFactory.getLogger(SessionPrivilegeService.class);

  private final TenantJdbc tenantJdbc;
  private final AuthUserRepository users;
  private final UserSessionRepository sessions;
  private final RoleResolver roles;
  private final TokenService tokens;
  private final PrincipalService principals;
  private final AuditWriter audit;

  public SessionPrivilegeService(
      TenantJdbc tenantJdbc,
      AuthUserRepository users,
      UserSessionRepository sessions,
      RoleResolver roles,
      TokenService tokens,
      PrincipalService principals,
      AuditWriter audit) {
    this.tenantJdbc = tenantJdbc;
    this.users = users;
    this.sessions = sessions;
    this.roles = roles;
    this.tokens = tokens;
    this.principals = principals;
    this.audit = audit;
  }

  /** 보유한 elevated Role을 현재 세션에서 활성화한다 (기존 활성 Role에 추가). */
  public void elevate(AuthenticatedUser user, Set<String> requested) {
    if (user.impersonating()) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "IMPERSONATING", Msg.of("server.auth.elevateImpersonating"));
    }
    TenantKey tenant = user.tenant();
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          Set<String> granted = roles.grantedElevatedRoles(jdbc, user.userSysId());
          if (requested.isEmpty() || !granted.containsAll(requested)) {
            throw new ApiException(
                HttpStatus.FORBIDDEN, "ROLE_NOT_GRANTED", Msg.of("server.auth.roleNotGranted"));
          }
          Set<String> active = new TreeSet<>(user.elevatedRoles());
          active.addAll(requested);
          sessions.setElevatedRoles(tenant, user.sessionId(), active);
          auditElevation(user, active);
          return null;
        });
    principals.evict(tenant, user.sessionId());
    log.info(
        "elevated roles activated tenant={} user={} roles={}", tenant, user.userName(), requested);
  }

  /** 활성화한 elevated Role 모두 해제 */
  public void dropElevation(AuthenticatedUser user) {
    TenantKey tenant = user.tenant();
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          sessions.setElevatedRoles(tenant, user.sessionId(), Set.of());
          auditElevation(user, Set.of());
          return null;
        });
    principals.evict(tenant, user.sessionId());
    log.info("elevated roles dropped tenant={} user={}", tenant, user.userName());
  }

  /** 대상 사용자로 가장한다. 같은 세션에 대상 사용자 토큰(act=실제 사용자)을 발급한다. */
  public IssuedToken impersonate(AuthenticatedUser user, UUID targetId) {
    if (user.impersonating()) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "ALREADY_IMPERSONATING",
          Msg.of("server.auth.alreadyImpersonating"));
    }
    if (!user.hasRole(ADMIN)) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "ACCESS_DENIED", Msg.of("server.record.accessDenied"));
    }
    if (user.userSysId().equals(targetId)) {
      throw invalidTarget();
    }
    TenantKey tenant = user.tenant();
    UserInfo target =
        tenantJdbc.inTenant(
            tenant,
            jdbc -> {
              UserInfo info =
                  users
                      .findUsableInfo(jdbc, targetId)
                      .orElseThrow(SessionPrivilegeService::invalidTarget);
              sessions.setImpersonatedUser(tenant, user.sessionId(), targetId);
              audit.event(
                  SESSION_TABLE,
                  user.sessionId(),
                  IMPERSONATING,
                  null,
                  info.userName(),
                  user.userName(),
                  null);
              return info;
            });
    principals.evict(tenant, user.sessionId());
    log.info(
        "impersonation started tenant={} user={} target={}",
        tenant,
        user.userName(),
        target.userName());
    AuthenticatedUser.Impersonator actor =
        new AuthenticatedUser.Impersonator(user.userSysId(), user.userName());
    return issue(tenant, target, user.sessionId(), actor);
  }

  /** 가장 종료. 실제 사용자 토큰을 다시 발급한다. */
  public IssuedToken endImpersonation(AuthenticatedUser user) {
    if (!user.impersonating()) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "NOT_IMPERSONATING", Msg.of("server.auth.notImpersonating"));
    }
    TenantKey tenant = user.tenant();
    UUID realId = user.impersonator().userSysId();
    UserInfo real =
        tenantJdbc.inTenant(
            tenant,
            jdbc -> {
              sessions.setImpersonatedUser(tenant, user.sessionId(), null);
              UserInfo info =
                  users.findInfo(jdbc, realId).orElseThrow(LoginService::invalidCredentials);
              audit.event(
                  SESSION_TABLE,
                  user.sessionId(),
                  IMPERSONATING,
                  user.userName(),
                  null,
                  info.userName(),
                  null);
              return info;
            });
    principals.evict(tenant, user.sessionId());
    log.info(
        "impersonation ended tenant={} user={} target={}",
        tenant,
        real.userName(),
        user.userName());
    return issue(tenant, real, user.sessionId(), null);
  }

  private void auditElevation(AuthenticatedUser user, Set<String> active) {
    String before = String.join(",", new TreeSet<>(user.elevatedRoles()));
    String after = String.join(",", new TreeSet<>(active));
    if (!before.equals(after)) {
      audit.event(
          SESSION_TABLE,
          user.sessionId(),
          ELEVATED_ROLES,
          before.isEmpty() ? null : before,
          after.isEmpty() ? null : after,
          user.userName(),
          null);
    }
  }

  private IssuedToken issue(
      TenantKey tenant, UserInfo user, UUID sessionId, AuthenticatedUser.Impersonator actor) {
    String access =
        tokens.tenantAccessToken(tenant, user.sysId(), user.userName(), sessionId, actor);
    return new IssuedToken(access, tokens.accessTtl().toSeconds(), user);
  }

  private static ApiException invalidTarget() {
    return new ApiException(
        HttpStatus.BAD_REQUEST, "INVALID_TARGET", Msg.of("server.auth.impersonationTarget"));
  }

  public record IssuedToken(String accessToken, long expiresIn, UserInfo user) {}
}
