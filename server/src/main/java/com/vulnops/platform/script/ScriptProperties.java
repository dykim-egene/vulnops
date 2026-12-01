package com.vulnops.platform.script;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 스크립트 엔진 설정 (P-06 §4, ADR-003). 운영자 설정(Spring 속성)이며 테넌트가 바꿀 수 없다. 상한을 넘는 값은 상한으로 잘라 쓴다.
 *
 * @param syncTimeout 동기 실행(BR·ACL·백그라운드·ajax) 한 번의 최상위 실행 시간 제한. 상한 {@link #MAX_SYNC_TIMEOUT}
 * @param asyncTimeout async BR 제한 (P-12에서 사용). 상한 {@link #MAX_ASYNC_TIMEOUT}
 * @param statementLimit 컨텍스트당 문장 수 제한 (시간 제한의 보조 수단)
 * @param maxDepth BR·include·스크립트 중첩 깊이 상한
 * @param backgroundEnabled false면 백그라운드 스크립트 API가 404
 */
@ConfigurationProperties("vulnops.script")
public record ScriptProperties(
    @DefaultValue("5s") Duration syncTimeout,
    @DefaultValue("60s") Duration asyncTimeout,
    @DefaultValue("100000000") long statementLimit,
    @DefaultValue("10") int maxDepth,
    @DefaultValue("true") boolean backgroundEnabled) {

  public static final Duration MAX_SYNC_TIMEOUT = Duration.ofSeconds(30);
  public static final Duration MAX_ASYNC_TIMEOUT = Duration.ofMinutes(5);

  public ScriptProperties {
    syncTimeout = clamp(syncTimeout, MAX_SYNC_TIMEOUT);
    asyncTimeout = clamp(asyncTimeout, MAX_ASYNC_TIMEOUT);
    statementLimit = statementLimit <= 0 ? 100_000_000L : statementLimit;
    maxDepth = Math.min(Math.max(maxDepth, 1), 10);
  }

  private static Duration clamp(Duration value, Duration max) {
    if (value == null || value.isNegative() || value.isZero()) {
      return max;
    }
    return value.compareTo(max) > 0 ? max : value;
  }
}
