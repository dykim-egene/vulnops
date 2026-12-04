package com.vulnops.platform.security.crypto;

import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.springframework.stereotype.Component;

/**
 * {@code password2} 필드 값 암호화 (P-10 §6.1). 형식 {@code v{키버전}:{base64(iv ‖ ciphertext ‖ tag)}},
 * AES-256-GCM, AAD = {@code tenant|table|sys_id|column} — 다른 레코드·테넌트로 옮겨 붙인 값은 복호화되지 않는다. 평문을 로그·예외
 * 메시지에 넣지 않는다.
 */
@Component
public class FieldCipher {

  private static final int IV_BYTES = 12;
  private static final int TAG_BITS = 128;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final MasterKeyRing keys;

  public FieldCipher(MasterKeyRing keys) {
    this.keys = keys;
  }

  /** 복호화 실패 (키 없음·변조·다른 레코드의 값). 원인 메시지에 값은 넣지 않는다. */
  public static class DecryptionException extends RuntimeException {
    DecryptionException(String message) {
      super(message);
    }
  }

  public record Location(TenantKey tenant, String table, UUID sysId, String column) {
    byte[] aad() {
      return (tenant.value() + "|" + table + "|" + sysId + "|" + column)
          .getBytes(StandardCharsets.UTF_8);
    }
  }

  public String encrypt(Location at, String plaintext) {
    byte[] iv = new byte[IV_BYTES];
    RANDOM.nextBytes(iv);
    try {
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.ENCRYPT_MODE, keys.active(), new GCMParameterSpec(TAG_BITS, iv));
      c.updateAAD(at.aad());
      byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
      byte[] out = new byte[iv.length + ct.length];
      System.arraycopy(iv, 0, out, 0, iv.length);
      System.arraycopy(ct, 0, out, iv.length, ct.length);
      return "v" + keys.activeVersion() + ":" + Base64.getEncoder().encodeToString(out);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("encryption failed", e);
    }
  }

  public String decrypt(Location at, String stored) {
    int version = version(stored);
    SecretKey key =
        keys.key(version)
            .orElseThrow(() -> new DecryptionException("no master key for version " + version));
    byte[] raw;
    try {
      raw = Base64.getDecoder().decode(stored.substring(stored.indexOf(':') + 1));
    } catch (IllegalArgumentException e) {
      throw new DecryptionException("malformed encrypted value");
    }
    if (raw.length <= IV_BYTES) {
      throw new DecryptionException("malformed encrypted value");
    }
    try {
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES));
      c.updateAAD(at.aad());
      return new String(c.doFinal(raw, IV_BYTES, raw.length - IV_BYTES), StandardCharsets.UTF_8);
    } catch (AEADBadTagException e) {
      throw new DecryptionException("encrypted value does not match its record or key");
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("decryption failed", e);
    }
  }

  /** 활성 키가 아닌 버전으로 암호화된 값인지 (rekey 대상) */
  public boolean needsRekey(String stored) {
    return version(stored) != keys.activeVersion();
  }

  static int version(String stored) {
    if (stored == null || !stored.startsWith("v")) {
      throw new DecryptionException("malformed encrypted value");
    }
    int colon = stored.indexOf(':');
    try {
      return Integer.parseInt(stored.substring(1, colon));
    } catch (RuntimeException e) {
      throw new DecryptionException("malformed encrypted value");
    }
  }
}
