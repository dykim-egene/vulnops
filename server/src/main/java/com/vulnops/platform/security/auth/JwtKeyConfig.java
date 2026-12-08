package com.vulnops.platform.security.auth;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/** RS256 서명 키와 JWT Encoder/Decoder (P-04 §3). */
@Configuration(proxyBeanMethods = false)
public class JwtKeyConfig {

  public static final String ISSUER = "vulnops";
  private static final Logger log = LoggerFactory.getLogger(JwtKeyConfig.class);

  @Bean
  RSAKey jwtSigningKey(AuthProperties props) {
    KeyPair pair = loadOrGenerate(props);
    return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
        .privateKey(pair.getPrivate())
        .keyID("vulnops-1")
        .build();
  }

  @Bean
  JwtEncoder jwtEncoder(RSAKey jwtSigningKey) {
    return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwtSigningKey)));
  }

  @Bean
  JwtDecoder jwtDecoder(RSAKey jwtSigningKey) throws Exception {
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withPublicKey(jwtSigningKey.toRSAPublicKey())
            .signatureAlgorithm(SignatureAlgorithm.RS256)
            .build();
    OAuth2TokenValidator<Jwt> validator =
        new DelegatingOAuth2TokenValidator<>(
            List.of(new JwtTimestampValidator(), new JwtIssuerValidator(ISSUER)));
    decoder.setJwtValidator(validator);
    return decoder;
  }

  private static KeyPair loadOrGenerate(AuthProperties props) {
    String pem = props.jwtPrivateKey();
    if (pem != null && !pem.isBlank()) {
      return parsePkcs8(pem);
    }
    if (!props.allowEphemeralKey()) {
      throw new IllegalStateException(
          "VULNOPS_JWT_PRIVATE_KEY is not set. (Only the local profile may use a temporary key: vulnops.auth.allow-ephemeral-key)");
    }
    log.warn(
        "No JWT signing key is configured; generating a temporary key. All issued tokens become invalid after a restart.");
    try {
      KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
      gen.initialize(2048);
      return gen.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("RSA key generation failed", e);
    }
  }

  /** PKCS#8 PEM. 환경변수에 넣기 쉽도록 리터럴 {@code \n}도 줄바꿈으로 받는다. */
  static KeyPair parsePkcs8(String pem) {
    String body =
        pem.replace("\\n", "\n")
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replaceAll("\\s", "");
    try {
      KeyFactory kf = KeyFactory.getInstance("RSA");
      RSAPrivateCrtKey priv =
          (RSAPrivateCrtKey)
              kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
      RSAPublicKey pub =
          (RSAPublicKey)
              kf.generatePublic(new RSAPublicKeySpec(priv.getModulus(), priv.getPublicExponent()));
      return new KeyPair(pub, priv);
    } catch (GeneralSecurityException | IllegalArgumentException | ClassCastException e) {
      // 키 내용은 메시지에 넣지 않는다
      throw new IllegalStateException(
          "Invalid VULNOPS_JWT_PRIVATE_KEY format (RSA PKCS#8 PEM required)");
    }
  }
}
