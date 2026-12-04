package com.vulnops.platform.security.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ApiRateLimiterTest {

  private final AtomicLong now = new AtomicLong(1_000_000);
  private final ApiRateLimiter limiter =
      new ApiRateLimiter(
          new Clock() {
            @Override
            public ZoneOffset getZone() {
              return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
              return this;
            }

            @Override
            public Instant instant() {
              return Instant.ofEpochMilli(now.get());
            }

            @Override
            public long millis() {
              return now.get();
            }
          });

  @Test
  void fixedWindowPerKey() {
    assertThat(limiter.acquire("a", 2).remaining()).isEqualTo(1);
    assertThat(limiter.acquire("a", 2).allowed()).isTrue();
    ApiRateLimiter.Decision denied = limiter.acquire("a", 2);
    assertThat(denied.allowed()).isFalse();
    assertThat(denied.remaining()).isZero();
    assertThat(denied.retryAfterSeconds()).isEqualTo(60);
    assertThat(limiter.acquire("b", 2).allowed()).isTrue();

    now.addAndGet(30_000);
    assertThat(limiter.acquire("a", 2).retryAfterSeconds()).isEqualTo(30);
    now.addAndGet(30_000);
    assertThat(limiter.acquire("a", 2).allowed()).isTrue();
  }
}
