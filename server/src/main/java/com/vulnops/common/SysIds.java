package com.vulnops.common;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.UUID;

/** sys_id 생성기: UUID v7 (RFC 9562). 시간순 정렬되어 인덱스 지역성이 좋다. */
public final class SysIds {

  private static final SecureRandom RANDOM = new SecureRandom();

  private SysIds() {}

  public static UUID newId() {
    return fromMillis(System.currentTimeMillis());
  }

  /**
   * 부모 레코드와 키에서 정해지는 sys_id (이름 기반 UUID v3). 테이블 생성 시 자동으로 만드는 부속 레코드(표준 필드 딕셔너리, 번호 규칙)에 쓴다. 환경이
   * 달라도 같은 테이블이면 같은 sys_id가 되므로 이관 시 같은 레코드로 맞춰진다 (P-07 결정 로그).
   */
  public static UUID derived(UUID parent, String key) {
    return UUID.nameUUIDFromBytes(
        (parent + ":" + key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  static UUID fromMillis(long epochMillis) {
    byte[] b = new byte[16];
    RANDOM.nextBytes(b);
    for (int i = 0; i < 6; i++) {
      b[i] = (byte) (epochMillis >>> (40 - 8 * i));
    }
    b[6] = (byte) ((b[6] & 0x0f) | 0x70);
    b[8] = (byte) ((b[8] & 0x3f) | 0x80);
    ByteBuffer buf = ByteBuffer.wrap(b);
    return new UUID(buf.getLong(), buf.getLong());
  }
}
