package com.vulnops.platform.job;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 작업 큐 실행기 설정 (P-12 §A.2). 운영자 설정이며 테넌트가 바꿀 수 없다.
 *
 * @param enabled false면 등록만 하고 실행하지 않는다
 * @param concurrency 서버 전체 동시 실행 수. 작업마다 DB 연결을 쓰므로 연결 풀보다 작아야 한다
 * @param tenantConcurrency 테넌트 하나의 동시 실행 수 (한 고객이 실행기를 독차지하지 않도록)
 * @param pollInterval 예약 시각이 된 작업과 놓친 신호를 확인하는 간격
 * @param shutdownWait 종료할 때 실행 중인 작업을 기다리는 시간
 */
@ConfigurationProperties("vulnops.jobs")
public record JobProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("4") int concurrency,
    @DefaultValue("2") int tenantConcurrency,
    @DefaultValue("5s") Duration pollInterval,
    @DefaultValue("20s") Duration shutdownWait) {

  public JobProperties {
    concurrency = Math.max(1, concurrency);
    tenantConcurrency = Math.min(Math.max(1, tenantConcurrency), concurrency);
    if (pollInterval.isNegative() || pollInterval.isZero()) {
      pollInterval = Duration.ofSeconds(5);
    }
  }
}
