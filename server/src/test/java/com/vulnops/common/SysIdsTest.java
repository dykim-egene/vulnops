package com.vulnops.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SysIdsTest {

  @Test
  void generatesVersion7WithTimestamp() {
    long now = System.currentTimeMillis();
    UUID id = SysIds.newId();
    assertThat(id.version()).isEqualTo(7);
    assertThat(id.variant()).isEqualTo(2);
    long ts = id.getMostSignificantBits() >>> 16;
    assertThat(ts).isBetween(now - 1000, now + 1000);
  }

  @Test
  void laterMillisecondsSortLater() {
    UUID a = SysIds.fromMillis(1_000_000L);
    UUID b = SysIds.fromMillis(1_000_001L);
    assertThat(a.toString()).isLessThan(b.toString());
  }
}
