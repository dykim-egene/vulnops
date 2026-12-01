package com.vulnops.platform.security.auth;

import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantRecord;
import com.vulnops.tenant.TenantStatus;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/** 토큰의 세션·사용자 상태와 Role을 요청마다 확인한다 (P-04 §5). DB 조회를 줄이려고 짧게 캐시하며, 로그아웃·재사용 감지 시에는 즉시 무효화한다. */
@Service
public class PrincipalService {

  private static final int PRUNE_THRESHOLD = 10_000;

  private final TenantJdbc tenantJdbc;
  private final PlatformTenantRepository tenants;
  private final AuthUserRepository users;
  private final long ttlMillis;
  private final Map<String, Cached> cache = new ConcurrentHashMap<>();

  public PrincipalService(
      TenantJdbc tenantJdbc,
      PlatformTenantRepository tenants,
      AuthUserRepository users,
      AuthProperties props) {
    this.tenantJdbc = tenantJdbc;
    this.tenants = tenants;
    this.users = users;
    this.ttlMillis = props.principalCacheTtl().toMillis();
  }

  /** 사용할 수 없는 세션·사용자·테넌트면 비어 있다. */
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
                .map(s ->
                    new AuthenticatedUser(
                        tenant,
                        s.userId(),
                        s.userName(),
                        sessionId,
                        Set.copyOf(users.roles(jdbc, s.userId())))));
  }

  private static String key(TenantKey tenant, UUID sessionId) {
    return tenant.value() + ":" + sessionId;
  }

  private record Cached(Optional<AuthenticatedUser> user, long loadedAt) {}
}
