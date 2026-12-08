package com.vulnops.platform.security.auth;

import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.security.auth.AuthUserRepository.Impersonated;
import com.vulnops.platform.security.auth.AuthUserRepository.PrincipalState;
import com.vulnops.platform.security.oauth.IpAllowList;
import com.vulnops.platform.security.oauth.OAuthClientStore;
import com.vulnops.platform.security.role.RoleResolver;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantRecord;
import com.vulnops.tenant.TenantStatus;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * 토큰의 세션·사용자 상태와 유효 Role을 요청마다 확인한다 (P-04 §5, §8). DB 조회를 줄이려고 짧게 캐시하며, 로그아웃·재사용
 * 감지·elevate·impersonate 시에는 세션 캐시를, Role·그룹 테이블이 바뀌면 커밋 후 테넌트 캐시 전체를 무효화한다.
 */
@Service
public class PrincipalService implements RecordCommitListener {

  /** 바뀌면 유효 Role이 달라지는 테이블 (P-04 §8.1) */
  static final Set<String> ROLE_TABLES =
      Set.of(
          "sys_user",
          "sys_user_role",
          "sys_user_role_contains",
          "sys_user_has_role",
          "sys_user_group",
          "sys_user_grmember",
          "sys_group_has_role",
          // OAuth 클라이언트 비활성화·사용자 변경 시 기존 토큰 즉시 거부 (P-10 §5.4)
          OAuthClientStore.TABLE);

  /** Impersonate 중에도 실제 사용자가 계속 보유해야 하는 Role */
  static final String ADMIN = "admin";

  private static final int PRUNE_THRESHOLD = 10_000;

  private final TenantJdbc tenantJdbc;
  private final PlatformTenantRepository tenants;
  private final AuthUserRepository users;
  private final RoleResolver roles;
  private final OAuthClientStore clients;
  private final long ttlMillis;
  private final Map<String, Cached> cache = new ConcurrentHashMap<>();

  public PrincipalService(
      TenantJdbc tenantJdbc,
      PlatformTenantRepository tenants,
      AuthUserRepository users,
      RoleResolver roles,
      OAuthClientStore clients,
      AuthProperties props) {
    this.tenantJdbc = tenantJdbc;
    this.tenants = tenants;
    this.users = users;
    this.roles = roles;
    this.clients = clients;
    this.ttlMillis = props.principalCacheTtl().toMillis();
  }

  @Override
  public boolean supports(String table) {
    return ROLE_TABLES.contains(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    evictTenant(tenant);
  }

  /** 테넌트의 모든 세션 캐시 무효화 */
  public void evictTenant(TenantKey tenant) {
    String prefix = tenant.value() + ":";
    cache.keySet().removeIf(k -> k.startsWith(prefix));
  }

  /** 사용할 수 없는 세션·사용자·테넌트면 비어 있다. {@code userId}는 토큰 sub(유효 사용자)와 일치해야 한다. */
  public Optional<AuthenticatedUser> resolve(TenantKey tenant, UUID userId, UUID sessionId) {
    long now = System.currentTimeMillis();
    String key = key(tenant, sessionId);
    Cached cached = cache.get(key);
    if (cached == null || cached.loadedAt + ttlMillis < now) {
      if (cache.size() > PRUNE_THRESHOLD) {
        cache.values().removeIf(c -> c.loadedAt + ttlMillis < now);
      }
      cached = new Cached(load(tenant, sessionId), now);
      cache.put(key, cached);
    }
    return cached.user.filter(u -> u.userSysId().equals(userId));
  }

  /**
   * OAuth 클라이언트 토큰 주체 (P-10 §5.4). 테넌트 ACTIVE, client active, client.user = 토큰 sub, 사용자
   * 활성·미잠금·integration이어야 한다. 세션과 같은 방식으로 짧게 캐시하고 커밋 후 무효화한다.
   */
  public Optional<AuthenticatedUser> resolveClient(TenantKey tenant, UUID userId, UUID clientId) {
    long now = System.currentTimeMillis();
    String key = tenant.value() + ":client:" + clientId;
    Cached cached = cache.get(key);
    if (cached == null || cached.loadedAt + ttlMillis < now) {
      if (cache.size() > PRUNE_THRESHOLD) {
        cache.values().removeIf(c -> c.loadedAt + ttlMillis < now);
      }
      cached = new Cached(loadClient(tenant, clientId), now);
      cache.put(key, cached);
    }
    return cached.user.filter(u -> u.userSysId().equals(userId));
  }

  private Optional<AuthenticatedUser> loadClient(TenantKey tenant, UUID clientId) {
    boolean active =
        tenants.find(tenant).map(TenantRecord::status).orElse(null) == TenantStatus.ACTIVE;
    if (!active) {
      return Optional.empty();
    }
    return tenantJdbc.inTenant(
        tenant,
        jdbc ->
            clients
                .findBySysId(jdbc, clientId)
                .filter(OAuthClientStore.ClientState::usable)
                .map(c ->
                    new AuthenticatedUser(
                        tenant,
                        c.userId(),
                        c.userName(),
                        null,
                        Set.copyOf(roles.effectiveRoles(jdbc, c.userId(), Set.of())),
                        Set.of(),
                        null,
                        new AuthenticatedUser.OAuthClientRef(
                            c.sysId(),
                            c.clientId(),
                            IpAllowList.parseStored(c.allowedIps()),
                            c.rateLimitPerMinute()),
                        c.language(),
                        c.timeZone())));
  }

  public void evict(TenantKey tenant, UUID sessionId) {
    cache.remove(key(tenant, sessionId));
  }

  private Optional<AuthenticatedUser> load(TenantKey tenant, UUID sessionId) {
    boolean active =
        tenants.find(tenant).map(TenantRecord::status).orElse(null) == TenantStatus.ACTIVE;
    if (!active) {
      return Optional.empty();
    }
    return tenantJdbc.inTenant(
        tenant,
        jdbc ->
            users
                .principalState(jdbc, sessionId)
                .filter(s -> s.usable() && s.expiresOn().isAfter(OffsetDateTime.now()))
                .flatMap(s -> principal(jdbc, tenant, sessionId, s)));
  }

  private Optional<AuthenticatedUser> principal(
      JdbcClient jdbc, TenantKey tenant, UUID sessionId, PrincipalState s) {
    Impersonated imp = s.impersonated();
    if (imp == null) {
      Set<String> effective = roles.effectiveRoles(jdbc, s.userId(), s.elevatedRoles());
      Set<String> elevated = new TreeSet<>(s.elevatedRoles());
      elevated.retainAll(effective);
      return Optional.of(
          new AuthenticatedUser(
              tenant,
              s.userId(),
              s.userName(),
              sessionId,
              Set.copyOf(effective),
              Set.copyOf(elevated),
              null,
              null,
              s.language(),
              s.timeZone()));
    }
    // 가장 중: 대상이 사용 가능하고 실제 사용자가 여전히 admin이어야 한다. elevated는 적용하지 않는다 (P-04 §8.3)
    if (!imp.usable() || !roles.effectiveRoles(jdbc, s.userId(), Set.of()).contains(ADMIN)) {
      return Optional.empty();
    }
    return Optional.of(
        new AuthenticatedUser(
            tenant,
            imp.userId(),
            imp.userName(),
            sessionId,
            Set.copyOf(roles.effectiveRoles(jdbc, imp.userId(), Set.of())),
            Set.of(),
            new AuthenticatedUser.Impersonator(s.userId(), s.userName()),
            null,
            imp.language(),
            imp.timeZone()));
  }

  private static String key(TenantKey tenant, UUID sessionId) {
    return tenant.value() + ":" + sessionId;
  }

  private record Cached(Optional<AuthenticatedUser> user, long loadedAt) {}
}
