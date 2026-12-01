package com.vulnops.platform.security.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.common.SysIds;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import jakarta.servlet.http.Cookie;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** P-04 §7 M2 인수 조건 (서버). */
@ExtendWith(OutputCaptureExtension.class)
class AuthApiTests extends AbstractIntegrationTest {

  private static final String ORIGIN = "http://localhost:5173";
  private static final String PASSWORD = "user-password-123";

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired JdbcClient jdbc;
  @Autowired PasswordEncoder passwordEncoder;
  @Autowired JwtEncoder jwtEncoder;

  @Test
  void adminLoginIssuesAccessTokenAndRefreshCookie() {
    MvcTestResult r = login(DEMO, "admin", ADMIN_PASSWORD);
    assertThat(r).hasStatusOk();
    String body = body(r);
    assertThat((String) JsonPath.read(body, "$.result.access_token")).isNotBlank();
    assertThat((String) JsonPath.read(body, "$.result.token_type")).isEqualTo("Bearer");
    assertThat((Integer) JsonPath.read(body, "$.result.expires_in")).isEqualTo(900);
    assertThat((String) JsonPath.read(body, "$.result.user.user_name")).isEqualTo("admin");
    assertThat(body).doesNotContain("password");

    String setCookie = r.getResponse().getHeader("Set-Cookie");
    assertThat(setCookie)
        .startsWith(AuthController.REFRESH_COOKIE + "=" + DEMO + ".")
        .contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/api/v1/auth");

    MvcTestResult me =
        mvc.get().uri("/api/v1/auth/me").header("Authorization", bearer(r)).exchange();
    assertThat(me).hasStatusOk();
    assertThat((String) JsonPath.read(body(me), "$.result.tenant")).isEqualTo(DEMO);
    assertThat((List<String>) JsonPath.read(body(me), "$.result.roles")).contains("admin");
  }

  @Test
  void fiveFailuresLockTheUserAndCorrectPasswordIsThenRejected() {
    String user = createUser("human", true);
    String failure = null;
    for (int i = 0; i < 5; i++) {
      MvcTestResult r = login(DEMO, user, "wrong-password");
      assertThat(r).hasStatus(HttpStatus.UNAUTHORIZED);
      failure = body(r);
    }
    MvcTestResult locked = login(DEMO, user, PASSWORD);
    assertThat(locked).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(body(locked)).isEqualTo(failure);
    Boolean lockedOut =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql("SELECT locked_out FROM sys_user WHERE user_name = ?")
                    .param(user)
                    .query(Boolean.class)
                    .single());
    assertThat(lockedOut).isTrue();
  }

  @Test
  void loginRecordGoesThroughRecordEngineAndBumpsModCount() {
    String user = createUser("human", true);
    int before = modCount(user);
    assertThat(login(DEMO, user, "wrong-password")).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(modCount(user)).isEqualTo(before + 1);
    assertThat(login(DEMO, user, PASSWORD)).hasStatusOk();
    assertThat(modCount(user)).isEqualTo(before + 2);
    String updatedBy =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql(
                        "SELECT sys_updated_by || '/' || failed_attempts || '/'"
                            + " || (last_login_time IS NOT NULL) FROM sys_user WHERE user_name = ?")
                    .param(user)
                    .query(String.class)
                    .single());
    assertThat(updatedBy).isEqualTo("system:auth/0/true");
  }

  private int modCount(String user) {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql("SELECT sys_mod_count FROM sys_user WHERE user_name = ?")
                .param(user)
                .query(Integer.class)
                .single());
  }

  @Test
  void allFailureCausesLookTheSame() {
    String inactive = createUser("human", false);
    String integration = createUser("integration", true);
    String human = createUser("human", true);
    List<MvcTestResult> results =
        List.of(
            login("nosuchtenant", human, PASSWORD),
            login("Bad-Tenant!", human, PASSWORD),
            login(DEMO, "nobody_" + UUID.randomUUID(), PASSWORD),
            login(DEMO, human, "wrong-password"),
            login(DEMO, inactive, PASSWORD),
            login(DEMO, integration, PASSWORD));
    String expected = body(results.getFirst());
    assertThat(expected).contains("INVALID_CREDENTIALS");
    for (MvcTestResult r : results) {
      assertThat(r).hasStatus(HttpStatus.UNAUTHORIZED);
      assertThat(body(r)).isEqualTo(expected);
    }
  }

  @Test
  void refreshRotatesAndReuseRevokesTheSession() {
    MvcTestResult first = login(DEMO, "admin", ADMIN_PASSWORD);
    String oldRefresh = refreshCookie(first);

    MvcTestResult second = refresh(oldRefresh);
    assertThat(second).hasStatusOk();
    String newRefresh = refreshCookie(second);
    assertThat(newRefresh).isNotEqualTo(oldRefresh);

    // 회전 전 토큰 재사용 → 401 + 세션 폐기
    assertThat(refresh(oldRefresh)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(refresh(newRefresh)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(mvc.get().uri("/api/v1/auth/me").header("Authorization", bearer(second)))
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void logoutInvalidatesAccessTokenOfThatSession() {
    MvcTestResult r = login(DEMO, "admin", ADMIN_PASSWORD);
    assertThat(mvc.get().uri("/api/v1/auth/me").header("Authorization", bearer(r))).hasStatusOk();
    MvcTestResult out =
        mvc.post()
            .uri("/api/v1/auth/logout")
            .header("Origin", ORIGIN)
            .cookie(new Cookie(AuthController.REFRESH_COOKIE, refreshCookie(r)))
            .exchange();
    assertThat(out).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(out.getResponse().getHeader("Set-Cookie")).contains("Max-Age=0");
    assertThat(mvc.get().uri("/api/v1/auth/me").header("Authorization", bearer(r)))
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void refreshFromForeignOriginIsForbidden() {
    String refresh = refreshCookie(login(DEMO, "admin", ADMIN_PASSWORD));
    assertThat(
            mvc.post()
                .uri("/api/v1/auth/refresh")
                .header("Origin", "https://evil.example")
                .cookie(new Cookie(AuthController.REFRESH_COOKIE, refresh)))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void tenantAndOperatorTokensAreNotInterchangeable() {
    MvcTestResult tenant = login(DEMO, "admin", ADMIN_PASSWORD);
    assertThat(mvc.get().uri("/api/platform/tenants/demo").header("Authorization", bearer(tenant)))
        .hasStatus(HttpStatus.FORBIDDEN);

    String operator = "op_" + UUID.randomUUID().toString().substring(0, 8);
    jdbc.sql(
            "INSERT INTO platform.platform_operator (sys_id, user_name, password_hash) VALUES (?, ?, ?)")
        .param(SysIds.newId())
        .param(operator)
        .param(passwordEncoder.encode(PASSWORD))
        .update();
    MvcTestResult op =
        mvc.post()
            .uri("/api/platform/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"user_name\":\"%s\",\"password\":\"%s\"}".formatted(operator, PASSWORD))
            .exchange();
    assertThat(op).hasStatusOk();
    assertThat(mvc.get().uri("/api/platform/tenants/demo").header("Authorization", bearer(op)))
        .hasStatusOk();
    assertThat(mvc.get().uri("/api/v1/auth/me").header("Authorization", bearer(op)))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void forgedExpiredAndMalformedTokensAreRejected() throws Exception {
    MvcTestResult r = login(DEMO, "admin", ADMIN_PASSWORD);
    String valid = JsonPath.read(body(r), "$.result.access_token");
    String sub = JsonPath.read(body(r), "$.result.user.sys_id");
    String sid = com.nimbusds.jwt.SignedJWT.parse(valid).getJWTClaimsSet().getStringClaim("sid");

    KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
    gen.initialize(2048);
    var pair = gen.generateKeyPair();
    JwtEncoder foreign =
        new NimbusJwtEncoder(
            new ImmutableJWKSet<>(
                new JWKSet(
                    new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                        .privateKey(pair.getPrivate())
                        .build())));
    Instant now = Instant.now();
    String forged = encode(foreign, claims(sub, sid, now, now.plusSeconds(600)));
    String expired =
        encode(jwtEncoder, claims(sub, sid, now.minusSeconds(1200), now.minusSeconds(600)));

    for (String token :
        List.of(forged, expired, "not-a-jwt", valid.substring(0, valid.length() - 4))) {
      assertThat(mvc.get().uri("/api/v1/auth/me").header("Authorization", "Bearer " + token))
          .hasStatus(HttpStatus.UNAUTHORIZED);
    }
  }

  @Test
  void logsNeverContainPasswordsOrTokens(CapturedOutput output) {
    MvcTestResult r = login(DEMO, "admin", ADMIN_PASSWORD);
    login(DEMO, "admin", "secret-wrong-pw-xyz");
    String refresh = refreshCookie(r);
    MvcTestResult rotated = refresh(refresh);
    String access = JsonPath.read(body(r), "$.result.access_token");
    assertThat(output.getAll())
        .contains("login succeeded")
        .doesNotContain(
            ADMIN_PASSWORD, "secret-wrong-pw-xyz", access, refresh, refreshCookie(rotated));
  }

  // --- helpers ---

  private MvcTestResult login(String tenant, String user, String password) {
    return mvc.post()
        .uri("/api/v1/auth/login")
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            "{\"tenant\":\"%s\",\"user_name\":\"%s\",\"password\":\"%s\"}"
                .formatted(tenant, user, password))
        .exchange();
  }

  private MvcTestResult refresh(String refreshToken) {
    return mvc.post()
        .uri("/api/v1/auth/refresh")
        .header("Origin", ORIGIN)
        .cookie(new Cookie(AuthController.REFRESH_COOKIE, refreshToken))
        .exchange();
  }

  private String createUser(String userType, boolean active) {
    String name = "u_" + UUID.randomUUID().toString().substring(0, 8);
    tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j ->
            j.sql(
                    """
                    INSERT INTO sys_user (sys_id, sys_created_by, sys_updated_by, user_name,
                                          password_hash, user_type, active)
                    VALUES (?, 'test', 'test', ?, ?, ?, ?)
                    """)
                .param(SysIds.newId())
                .param(name)
                .param(passwordEncoder.encode(PASSWORD))
                .param(userType)
                .param(active)
                .update());
    return name;
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static String bearer(MvcTestResult r) {
    return "Bearer " + JsonPath.read(body(r), "$.result.access_token");
  }

  private static String refreshCookie(MvcTestResult r) {
    Cookie c = r.getResponse().getCookie(AuthController.REFRESH_COOKIE);
    assertThat(c).isNotNull();
    return c.getValue();
  }

  private static JwtClaimsSet claims(String sub, String sid, Instant iat, Instant exp) {
    return JwtClaimsSet.builder()
        .issuer(JwtKeyConfig.ISSUER)
        .audience(List.of(TokenService.AUD_TENANT))
        .subject(sub)
        .claim(TokenService.CLAIM_TENANT, DEMO)
        .claim(TokenService.CLAIM_SESSION, sid)
        .issuedAt(iat)
        .expiresAt(exp)
        .build();
  }

  private static String encode(JwtEncoder encoder, JwtClaimsSet claims) {
    return encoder
        .encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
        .getTokenValue();
  }
}
