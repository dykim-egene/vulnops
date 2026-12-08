package com.vulnops.platform.job;

import java.time.OffsetDateTime;

/**
 * 등록할 작업.
 *
 * @param type 등록된 {@link JobHandler#type()}
 * @param name 관리 화면에 보일 이름
 * @param payload JSON. 비밀 필드 값을 넣지 않는다
 * @param runAt 실행할 시각 (null이면 바로)
 * @param priority 작을수록 먼저
 * @param groupKey 같은 값끼리는 등록 순서대로 하나씩 실행한다 (null이면 제한 없음)
 */
public record JobRequest(
    String type, String name, String payload, OffsetDateTime runAt, int priority, String groupKey) {

  public static final int DEFAULT_PRIORITY = 100;

  public static JobRequest now(String type, String name, String payload) {
    return new JobRequest(type, name, payload, null, DEFAULT_PRIORITY, null);
  }
}
