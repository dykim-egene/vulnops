package com.vulnops.platform.security.crypto;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * 버전별 AES-256 키 (P-10 §6.2). 설정 값(32자 이상)에서 HMAC-SHA256으로 키를 유도한다. 활성 키가 없거나 짧으면 기동 실패. KMS는 M10.
 */
@Component
public class MasterKeyRing {

  static final int MIN_LENGTH = 32;
  private static final byte[] LABEL =
      "vulnops/password2/aes-256-gcm".getBytes(StandardCharsets.US_ASCII);

  private final int activeVersion;
  private final Map<Integer, SecretKey> keys;

  public MasterKeyRing(CryptoProperties props) {
    if (props.activeKeyVersion() < 1) {
      throw new IllegalStateException("vulnops.crypto.active-key-version must be >= 1");
    }
    Map<Integer, SecretKey> map = new HashMap<>();
    if (props.previousKeys() != null && !props.previousKeys().isBlank()) {
      for (String part : props.previousKeys().split(",")) {
        String p = part.trim();
        int colon = p.indexOf(':');
        if (colon <= 0) {
          throw new IllegalStateException(
              "VULNOPS_CREDENTIAL_PREVIOUS_KEYS must be 'version:key' pairs");
        }
        int version;
        try {
          version = Integer.parseInt(p.substring(0, colon).trim());
        } catch (NumberFormatException e) {
          throw new IllegalStateException(
              "VULNOPS_CREDENTIAL_PREVIOUS_KEYS must be 'version:key' pairs");
        }
        map.put(version, derive(p.substring(colon + 1).trim(), "previous key v" + version));
      }
    }
    map.put(props.activeKeyVersion(), derive(props.masterKey(), "VULNOPS_CREDENTIAL_MASTER_KEY"));
    this.activeVersion = props.activeKeyVersion();
    this.keys = Collections.unmodifiableMap(map);
  }

  public int activeVersion() {
    return activeVersion;
  }

  public SecretKey active() {
    return keys.get(activeVersion);
  }

  public Optional<SecretKey> key(int version) {
    return Optional.ofNullable(keys.get(version));
  }

  private static SecretKey derive(String material, String what) {
    if (material == null || material.length() < MIN_LENGTH) {
      throw new IllegalStateException(
          what + " is missing or shorter than " + MIN_LENGTH + " characters (P-10 §6.2)");
    }
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(material.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return new SecretKeySpec(mac.doFinal(LABEL), "AES");
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
