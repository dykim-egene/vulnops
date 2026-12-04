package com.vulnops.platform.security.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.tenant.TenantKey;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** P-10 §6.1·6.2: AES-GCM 암호화, AAD로 레코드 고정, 키 버전·교체. */
class FieldCipherTest {

  private static final String K1 = "first-master-key-0123456789abcdefghijkl";
  private static final String K2 = "second-master-key-0123456789abcdefghijk";
  private static final UUID ID = UUID.randomUUID();
  private static final FieldCipher.Location AT =
      new FieldCipher.Location(TenantKey.of("demo"), "sys_credential", ID, "secret");

  private static FieldCipher cipher(String key, int version, String previous) {
    return new FieldCipher(new MasterKeyRing(new CryptoProperties(key, version, previous)));
  }

  @Test
  void roundTripWithRandomIvAndVersionPrefix() {
    FieldCipher c = cipher(K1, 1, null);
    String a = c.encrypt(AT, "p@ss");
    String b = c.encrypt(AT, "p@ss");
    assertThat(a).startsWith("v1:").doesNotContain("p@ss").isNotEqualTo(b);
    assertThat(c.decrypt(AT, a)).isEqualTo("p@ss");
    assertThat(c.needsRekey(a)).isFalse();
  }

  @Test
  void valueMovedToAnotherRecordOrTenantDoesNotDecrypt() {
    FieldCipher c = cipher(K1, 1, null);
    String v = c.encrypt(AT, "secret");
    for (FieldCipher.Location other :
        new FieldCipher.Location[] {
          new FieldCipher.Location(TenantKey.of("other"), "sys_credential", ID, "secret"),
          new FieldCipher.Location(
              TenantKey.of("demo"), "sys_credential", UUID.randomUUID(), "secret"),
          new FieldCipher.Location(TenantKey.of("demo"), "sys_credential", ID, "client_id")
        }) {
      assertThatThrownBy(() -> c.decrypt(other, v))
          .isInstanceOf(FieldCipher.DecryptionException.class);
    }
    String tampered = v.substring(0, v.length() - 4) + (v.endsWith("AAAA") ? "BBBB" : "AAAA");
    assertThatThrownBy(() -> c.decrypt(AT, tampered))
        .isInstanceOf(FieldCipher.DecryptionException.class);
  }

  @Test
  void rotationKeepsOldValuesReadableUntilRekey() {
    String old = cipher(K1, 1, null).encrypt(AT, "secret");
    FieldCipher rotated = cipher(K2, 2, "1:" + K1);
    assertThat(rotated.needsRekey(old)).isTrue();
    assertThat(rotated.decrypt(AT, old)).isEqualTo("secret");
    assertThat(rotated.encrypt(AT, "secret")).startsWith("v2:");
    // 이전 키를 빼면 읽을 수 없다 (메시지에 값 없음)
    assertThatThrownBy(() -> cipher(K2, 2, null).decrypt(AT, old))
        .isInstanceOf(FieldCipher.DecryptionException.class)
        .hasMessageNotContaining("secret");
  }

  @Test
  void missingOrShortMasterKeyFailsStartup() {
    assertThatThrownBy(() -> cipher(null, 1, null)).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> cipher("too-short", 1, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("too-short");
    assertThatThrownBy(() -> cipher(K1, 1, "garbage")).isInstanceOf(IllegalStateException.class);
  }
}
