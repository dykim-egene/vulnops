package com.vulnops.platform.rest.outbound;

import com.vulnops.common.DryRun;
import com.vulnops.common.Msg;
import com.vulnops.platform.security.crypto.FieldCipher;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 자격증명 alias → 인증 헤더 (P-10 §6.3). 암호문은 여기서만 읽고 복호화한다 — 평문은 HTTP 헤더로만 나가고 스크립트·로그·응답에 남지 않는다. OAuth
 * 토큰은 (credential, sys_mod_count)별로 {@code expires_in - 30초}까지 캐시한다 (credential을 바꾸면 mod_count가 올라
 * 새 토큰을 받는다). 자격증명은 {@code allowed_hosts}에 있는 호스트(OAuth는 token_url 호스트 포함)로만 보낸다 — REST 메시지를 만들 수
 * 있는 사용자가 다른 호스트를 endpoint로 지정해 secret을 빼내지 못하게 한다.
 */
@Service
public class CredentialResolver {

  static final String TABLE = "sys_credential";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final TenantJdbc tenantJdbc;
  private final FieldCipher cipher;
  private final OutboundHttpService http;
  private final Map<String, CachedToken> tokens = new ConcurrentHashMap<>();

  public CredentialResolver(TenantJdbc tenantJdbc, FieldCipher cipher, OutboundHttpService http) {
    this.tenantJdbc = tenantJdbc;
    this.cipher = cipher;
    this.http = http;
  }

  record Row(
      UUID sysId,
      int modCount,
      String type,
      boolean active,
      String userName,
      String headerName,
      String clientId,
      String tokenUrl,
      String allowedHosts,
      String secret) {}

  private record CachedToken(String token, Instant expiresAt) {}

  /**
   * @param alias 빈 값이면 인증 없음
   * @param targetHost 인증 헤더를 보낼 호스트 — credential의 allowed_hosts에 있어야 한다
   * @param allowlist OAuth 토큰 URL도 같은 SSRF 검사를 받는다
   * @param deadlineNanos 호출 전체 기한 ({@link System#nanoTime()} 기준). 토큰 요청도 이 안에서 끝나야 한다
   * @return (헤더 이름, 값). alias가 비었으면 empty
   */
  public Optional<Map.Entry<String, String>> header(
      TenantKey tenant, String alias, String targetHost, String allowlist, long deadlineNanos) {
    if (alias == null || alias.isBlank()) {
      return Optional.empty();
    }
    Row row = load(tenant, alias.trim());
    requireHost(row, alias, targetHost);
    String secret = decrypt(tenant, row);
    return Optional.of(
        switch (row.type()) {
          case "basic" ->
              entry(
                  "Authorization",
                  "Basic "
                      + Base64.getEncoder()
                          .encodeToString(
                              (nz(row.userName()) + ":" + secret)
                                  .getBytes(StandardCharsets.UTF_8)));
          case "api_key" -> {
            String name = row.headerName();
            if (name == null
                || name.isBlank()
                || !("authorization".equalsIgnoreCase(name.trim()) || isPlainHeader(name.trim()))) {
              throw credential(alias, Msg.of("server.credential.headerName"));
            }
            yield entry(name.trim(), secret);
          }
          case "oauth_client_credentials" ->
              entry(
                  "Authorization",
                  "Bearer " + token(tenant, row, secret, allowlist, deadlineNanos));
          default -> throw credential(alias, Msg.of("server.credential.type"));
        });
  }

  /** 원격 인스턴스는 OAuth client credentials 자격증명만 쓴다 (P-10 §6.7) */
  public String type(TenantKey tenant, String alias) {
    return load(tenant, alias).type();
  }

  private static boolean isPlainHeader(String name) {
    try {
      OutboundHttpService.checkHeader(name, "");
      return true;
    } catch (OutboundException e) {
      return false;
    }
  }

  private static void requireHost(Row row, String alias, String host) {
    if (!OutboundAddressPolicy.hostAllowed(host, row.allowedHosts())) {
      throw credential(alias, Msg.of("server.credential.host", host));
    }
  }

  /** 기한까지 남은 시간(ms). 지났으면 TIMEOUT */
  public static int remainingMs(long deadlineNanos) {
    long ms = (deadlineNanos - System.nanoTime()) / 1_000_000;
    if (ms <= 0) {
      throw new OutboundException("TIMEOUT", Msg.of("server.outbound.deadline"));
    }
    return (int) Math.min(ms, OutboundHttpService.MAX_TIMEOUT_MS);
  }

  private Row load(TenantKey tenant, String alias) {
    Row row =
        tenantJdbc.inTenant(
            tenant,
            jdbc ->
                jdbc.sql(
                        "SELECT sys_id, sys_mod_count, type, active, user_name, header_name,"
                            + " client_id, token_url, allowed_hosts, secret"
                            + " FROM sys_credential WHERE alias = ?")
                    .param(alias)
                    .query((rs, i) ->
                        new Row(
                            rs.getObject("sys_id", UUID.class),
                            rs.getInt("sys_mod_count"),
                            rs.getString("type"),
                            rs.getBoolean("active"),
                            rs.getString("user_name"),
                            rs.getString("header_name"),
                            rs.getString("client_id"),
                            rs.getString("token_url"),
                            rs.getString("allowed_hosts"),
                            rs.getString("secret")))
                    .optional()
                    .orElse(null));
    if (row == null || !row.active()) {
      throw credential(alias, Msg.of("server.credential.missing"));
    }
    return row;
  }

  private String decrypt(TenantKey tenant, Row row) {
    if (row.secret() == null || row.secret().isEmpty()) {
      throw new OutboundException("CREDENTIAL", Msg.of("server.credential.noSecret"));
    }
    try {
      return cipher.decrypt(
          new FieldCipher.Location(tenant, TABLE, row.sysId(), "secret"), row.secret());
    } catch (FieldCipher.DecryptionException e) {
      throw new OutboundException("CREDENTIAL", Msg.of("server.credential.decrypt"));
    }
  }

  private String token(
      TenantKey tenant, Row row, String secret, String allowlist, long deadlineNanos) {
    if (DryRun.active()) {
      // 모의 실행: 요청을 보내지 않으므로 토큰도 받지 않는다 (client secret을 보내지 않게)
      return "dry-run";
    }
    String prefix = tenant.value() + "|" + row.sysId() + "|";
    String key = prefix + row.modCount();
    CachedToken cached = tokens.get(key);
    if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
      return cached.token();
    }
    if (row.tokenUrl() == null || row.clientId() == null) {
      throw new OutboundException("CREDENTIAL", Msg.of("server.credential.oauthFields"));
    }
    String basic =
        Base64.getEncoder()
            .encodeToString(
                (form(row.clientId()) + ":" + form(secret)).getBytes(StandardCharsets.UTF_8));
    URI uri;
    try {
      uri = URI.create(row.tokenUrl().trim());
    } catch (IllegalArgumentException e) {
      throw new OutboundException("CREDENTIAL", Msg.of("server.credential.tokenUrl"));
    }
    // client secret이 나가는 token_url도 allowed_hosts 안이어야 한다
    requireHost(row, row.tokenUrl(), uri.getHost());
    OutboundHttpService.Response res =
        http.execute(
            new OutboundHttpService.Request(
                "POST",
                uri,
                Map.of(
                    "Content-Type",
                    "application/x-www-form-urlencoded",
                    "Accept",
                    "application/json"),
                "grant_type=client_credentials",
                entry("Authorization", "Basic " + basic),
                remainingMs(deadlineNanos),
                allowlist));
    if (res.status() != 200) {
      throw new OutboundException(
          "CREDENTIAL", Msg.of("server.credential.tokenFailed", res.status()));
    }
    String token;
    long expiresIn;
    try {
      JsonNode body = JSON.readTree(res.body());
      token = body.path("access_token").asString("");
      expiresIn = body.path("expires_in").asLong(300);
    } catch (RuntimeException e) {
      throw new OutboundException("CREDENTIAL", Msg.of("server.credential.tokenFormat"));
    }
    if (token.isEmpty()) {
      throw new OutboundException("CREDENTIAL", Msg.of("server.credential.noToken"));
    }
    tokens.keySet().removeIf(k -> k.startsWith(prefix));
    tokens.put(key, new CachedToken(token, Instant.now().plusSeconds(Math.max(expiresIn - 30, 0))));
    return token;
  }

  /** RFC 6749 §2.3.1: client_secret_basic의 id·secret은 form-urlencoded 후 Base64 */
  private static String form(String v) {
    return URLEncoder.encode(v, StandardCharsets.UTF_8);
  }

  private static OutboundException credential(String alias, Msg message) {
    return new OutboundException(
        "CREDENTIAL", Msg.of("server.credential.withAlias", message, alias));
  }

  private static Map.Entry<String, String> entry(String k, String v) {
    return new SimpleImmutableEntry<>(k, v);
  }

  private static String nz(String s) {
    return s == null ? "" : s;
  }
}
