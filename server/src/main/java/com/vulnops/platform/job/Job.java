package com.vulnops.platform.job;

import java.util.UUID;

/**
 * 실행기가 꺼낸 작업 한 건.
 *
 * @param payload 작업 종류가 정한 JSON
 * @param leaseToken 이번 실행의 임대 표시. 임대를 잃은 실행은 결과를 저장할 수 없다
 * @param attempts 이번 실행을 포함한 시도 횟수
 * @param runUser 실행 사용자. null이면 플랫폼 내부 작업
 * @param actor 작업을 만든 사용자 이름
 * @param mailTo 이 작업이 보내는 메일을 받을 사용자 (워크플로우 실제 실행 시험, 아니면 null)
 */
public record Job(
    UUID sysId,
    String type,
    String name,
    String payload,
    UUID leaseToken,
    int attempts,
    int maxAttempts,
    UUID runUser,
    String actor,
    String impersonator,
    int depth,
    String groupKey,
    UUID mailTo) {

  public Job(
      UUID sysId,
      String type,
      String name,
      String payload,
      UUID leaseToken,
      int attempts,
      int maxAttempts,
      UUID runUser,
      String actor,
      String impersonator,
      int depth,
      String groupKey) {
    this(
        sysId,
        type,
        name,
        payload,
        leaseToken,
        attempts,
        maxAttempts,
        runUser,
        actor,
        impersonator,
        depth,
        groupKey,
        null);
  }

  /** 예약 회차인지. 끝나면 다음 회차를 넣는다. */
  boolean scheduled() {
    return groupKey != null && groupKey.startsWith(ScheduleService.GROUP_PREFIX);
  }
}
