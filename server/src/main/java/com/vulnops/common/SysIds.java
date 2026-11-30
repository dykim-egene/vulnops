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
