package com.vulnops.platform.security.auth;

import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Access token(JWT) 발급과 refresh token 생성·해시 (P-04 §3). */
@Service
public class TokenService {

  public static final String AUD_TENANT = "tenant";
  public static final String AUD_PLATFORM = "platform";
  public static final String CLAIM_TENANT = "tenant";
  public static final String CLAIM_USER_NAME = "user_name";
  public static final String CLAIM_SESSION = "sid";

  /** OAuth Client Credentials 토큰의 클라이언트 sys_id (P-10 §5.4). {@code sid} 대신 쓴다 */
  public static final String CLAIM_CLIENT = "cid";

  /** RFC 8693 actor: Impersonate 중 실제 사용자 (P-04 §8.3) */
  public static final String CLAIM_ACTOR = "act";

  private static final int REFRESH_BYTES = 32;

  private final JwtEncoder encoder;
  private final AuthProperties props;
  private final SecureRandom random = new SecureRandom();

  public TokenService(JwtEncoder encoder, AuthProperties props) {
    this.encoder = encoder;
    this.props = props;
  }

  public String tenantAccessToken(TenantKey tenant, UUID userId, String userName, UUID sessionId) {
    return tenantAccessToken(tenant, userId, userName, sessionId, null);
  }

  /**
   * @param actor Impersonate 중이면 실제 사용자 ({@code act} 클레임), 아니면 null
   */
  public String tenantAccessToken(
      TenantKey tenant,
      UUID userId,
      String userName,
      UUID sessionId,
      AuthenticatedUser.Impersonator actor) {
    Instant now = Instant.now();
    JwtClaimsSet.Builder claims =
        base(now, props.accessTtl(), AUD_TENANT, userId)
            .claim(CLAIM_TENANT, tenant.value())
            .claim(CLAIM_USER_NAME, userName)
            .claim(CLAIM_SESSION, sessionId.toString());
    if (actor != null) {
      claims.claim(
          CLAIM_ACTOR,
          Map.of("sub", actor.userSysId().toString(), CLAIM_USER_NAME, actor.userName()));
    }
    return encode(claims.build());
  }

  /** OAuth Client Credentials access token (P-10 §5.4): 세션 없이 클라이언트에 묶인다. refresh token은 없다. */
  public String clientAccessToken(
      TenantKey tenant, UUID userId, String userName, UUID clientSysId, Duration ttl) {
    JwtClaimsSet claims =
        base(Instant.now(), ttl, AUD_TENANT, userId)
            .claim(CLAIM_TENANT, tenant.value())
            .claim(CLAIM_USER_NAME, userName)
            .claim(CLAIM_CLIENT, clientSysId.toString())
            .build();
    return encode(claims);
  }

  public String operatorAccessToken(UUID operatorId, String userName) {
    JwtClaimsSet claims =
        base(Instant.now(), props.operatorAccessTtl(), AUD_PLATFORM, operatorId)
            .claim(CLAIM_USER_NAME, userName)
            .build();
    return encode(claims);
  }

  /** 형식: {@code {tenant}.{base64url 256bit}}. refresh 요청만으로 테넌트 스키마를 찾기 위해 tenant를 앞에 둔다. */
  public String newRefreshToken(TenantKey tenant) {
    byte[] bytes = new byte[REFRESH_BYTES];
    random.nextBytes(bytes);
    return tenant.value() + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** refresh token의 테넌트 부분. 형식이 틀리면 null. */
  public static TenantKey tenantOf(String refreshToken) {
    if (refreshToken == null) {
      return null;
    }
    int dot = refreshToken.indexOf('.');
    if (dot <= 0 || dot == refreshToken.length() - 1) {
      return null;
    }
    try {
      return TenantKey.of(refreshToken.substring(0, dot));
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  public static String hash(String token) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public Duration accessTtl() {
    return props.accessTtl();
  }

  public long operatorAccessTtlSeconds() {
    return props.operatorAccessTtl().toSeconds();
  }

  public Duration refreshTtl() {
    return props.refreshTtl();
  }

  private static JwtClaimsSet.Builder base(Instant now, Duration ttl, String aud, UUID subject) {
    return JwtClaimsSet.builder()
        .issuer(JwtKeyConfig.ISSUER)
        .audience(List.of(aud))
        .subject(subject.toString())
        .id(UUID.randomUUID().toString())
        .issuedAt(now)
        .expiresAt(now.plus(ttl));
  }

  private String encode(JwtClaimsSet claims) {
    JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).build();
    return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
  }
}
