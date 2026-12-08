package com.vulnops.platform.security.oauth;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.security.auth.TokenService;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantRecord;
import com.vulnops.tenant.TenantSite;
import com.vulnops.tenant.TenantStatus;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * OAuth 2.0 Client Credentials 토큰 발급 (P-10 §5.3). 실패는 원인과 관계없이 {@code invalid_client} 하나로 응답하고 상세
 * 원인은 syslog에만 남긴다. 클라이언트가 없을 때도 해시 검증을 한 번 해서 응답 시간으로 존재 여부를 알 수 없게 한다.
 */
@Service
public class OAuthTokenService {

  /** last_used_on 갱신 간격 (토큰 요청마다 감사·캐시 무효화가 일어나지 않도록) */
  static final Duration LAST_USED_RESOLUTION = Duration.ofMinutes(5);

  private static final String ACTOR = "system:oauth";

  private final TenantJdbc tenantJdbc;
  private final PlatformTenantRepository tenants;
  private final OAuthClientStore clients;
  private final PasswordEncoder passwordEncoder;
  private final TokenService tokens;
  private final RecordService records;
  private final SyslogWriter syslog;
  private final TenantSite site;
  private final String dummyHash;

  public OAuthTokenService(
      TenantJdbc tenantJdbc,
      PlatformTenantRepository tenants,
      OAuthClientStore clients,
      PasswordEncoder passwordEncoder,
      TokenService tokens,
      RecordService records,
      SyslogWriter syslog,
      TenantSite site) {
    this.tenantJdbc = tenantJdbc;
    this.tenants = tenants;
    this.clients = clients;
    this.passwordEncoder = passwordEncoder;
    this.tokens = tokens;
    this.records = records;
    this.syslog = syslog;
    this.site = site;
    this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
  }

  /**
   * @param tenant 호출 로그를 남길 테넌트 (client_id의 테넌트가 실제로 있을 때만), 아니면 null
   * @param accessToken 성공이면 토큰, 실패면 null
   */
  public record Outcome(
      TenantKey tenant, UUID clientSysId, UUID userId, String accessToken, long expiresIn) {

    public boolean success() {
      return accessToken != null;
    }
  }

  public Outcome issue(String clientId, String secret, String clientIp) {
    TenantKey tenant = TokenService.tenantOf(clientId);
    // 다른 고객의 주소로 보낸 자격증명은 검증하지 않는다 (P-04 §11.3)
    if (tenant != null && !site.allowsCurrentRequest(tenant.value())) {
      return failed(null, null);
    }
    Optional<TenantRecord> record = tenant == null ? Optional.empty() : tenants.find(tenant);
    if (record.isEmpty()) {
      dummyVerify(secret);
      return failed(null, null);
    }
    if (record.get().status() != TenantStatus.ACTIVE) {
      dummyVerify(secret);
      return failed(tenant, null);
    }
    Optional<OAuthClientStore.ClientState> found =
        tenantJdbc.inTenant(tenant, jdbc -> clients.findByClientId(jdbc, clientId));
    if (found.isEmpty()) {
      dummyVerify(secret);
      warn(tenant, clientId, null, "unknown client_id");
      return failed(tenant, null);
    }
    OAuthClientStore.ClientState c = found.get();
    if (c.secretHash() == null) {
      dummyVerify(secret);
      warn(tenant, clientId, c.sysId(), "client secret not issued");
      return failed(tenant, c);
    }
    if (!passwordEncoder.matches(secret, c.secretHash())) {
      warn(tenant, clientId, c.sysId(), "invalid client secret");
      return failed(tenant, c);
    }
    if (!c.usable()) {
      warn(
          tenant,
          clientId,
          c.sysId(),
          "client inactive or user not usable (active, unlocked, integration)");
      return failed(tenant, c);
    }
    if (!IpAllowList.parseStored(c.allowedIps()).allows(clientIp)) {
      warn(tenant, clientId, c.sysId(), "client IP not in allowed_ips: " + clientIp);
      return failed(tenant, c);
    }
    Duration ttl = Duration.ofSeconds(c.tokenTtl());
    String token = tokens.clientAccessToken(tenant, c.userId(), c.userName(), c.sysId(), ttl);
    touch(tenant, c.sysId());
    return new Outcome(tenant, c.sysId(), c.userId(), token, ttl.toSeconds());
  }

  /**
   * Explorer runAs용 토큰 (P-10 §4.3): secret 없이 client로 발급한 것과 같은 access token. 호출자 권한 검사는 호출 쪽 책임
   */
  public record RunAs(String accessToken, String clientId, String userName) {}

  static final Duration RUN_AS_TTL = Duration.ofMinutes(5);

  public Optional<RunAs> runAsToken(TenantKey tenant, UUID clientSysId) {
    return tenantJdbc
        .inTenant(tenant, jdbc -> clients.findBySysId(jdbc, clientSysId))
        .filter(OAuthClientStore.ClientState::usable)
        .map(c ->
            new RunAs(
                tokens.clientAccessToken(
                    tenant,
                    c.userId(),
                    c.userName(),
                    c.sysId(),
                    RUN_AS_TTL.compareTo(Duration.ofSeconds(c.tokenTtl())) < 0
                        ? RUN_AS_TTL
                        : Duration.ofSeconds(c.tokenTtl())),
                c.clientId(),
                c.userName()));
  }

  /** 성공 응답 본문 (RFC 6749 §5.1) */
  public static Map<String, Object> tokenResponse(Outcome o) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("access_token", o.accessToken());
    body.put("token_type", "Bearer");
    body.put("expires_in", o.expiresIn());
    return body;
  }

  private void touch(TenantKey tenant, UUID sysId) {
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    boolean stale =
        tenantJdbc.inTenant(
            tenant,
            jdbc ->
                jdbc.sql("SELECT last_used_on FROM sys_oauth_client WHERE sys_id = ?")
                    .param(sysId)
                    .query(OffsetDateTime.class)
                    .optional()
                    .map(t -> t.isBefore(now.minus(LAST_USED_RESOLUTION)))
                    .orElse(true));
    if (stale) {
      Map<String, Object> changes = new LinkedHashMap<>();
      changes.put("last_used_on", now);
      records.update(
          RecordContext.system(tenant, ACTOR), OAuthClientStore.TABLE, sysId, changes, null, false);
    }
  }

  private static Outcome failed(TenantKey tenant, OAuthClientStore.ClientState c) {
    return new Outcome(tenant, c == null ? null : c.sysId(), null, null, 0);
  }

  private void dummyVerify(String secret) {
    passwordEncoder.matches(secret == null ? "" : secret, dummyHash);
  }

  private void warn(TenantKey tenant, String clientId, UUID sysId, String message) {
    syslog.write(
        tenant,
        ACTOR,
        List.of(
            new SyslogWriter.Entry(
                SyslogWriter.Level.WARN,
                "oauth:" + clientId,
                sysId == null ? null : OAuthClientStore.TABLE,
                sysId,
                "token request rejected: " + message)));
  }
}
