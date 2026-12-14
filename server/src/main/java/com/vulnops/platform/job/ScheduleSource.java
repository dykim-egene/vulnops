package com.vulnops.platform.job;

import com.vulnops.tenant.TenantKey;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * 예약 작업 정의(`sysauto_script`) 밖의 일정 (예: 예약 트리거 워크플로우, P-13 M8.4d-3a). {@link ScheduleService}가 큐를 맞출
 * 때 함께 읽는다. 일정이 바뀌면 {@link JobWorker#schedulesChanged}로 알린다.
 */
public interface ScheduleSource {

  /**
   * @param key 같은 일정끼리 고유한 키 (큐의 group key가 된다)
   * @param type 회차마다 실행할 작업 종류
   * @param definition 작업 payload의 {@code definition}
   * @param updatedOn 일정을 저장한 시각 ("한 번" 일정의 늦은 실행 한도)
   */
  record Entry(
      String key,
      String type,
      String name,
      UUID definition,
      Schedule schedule,
      Instant updatedOn) {}

  /**
   * @param defaultZone 테넌트 시간대
   */
  List<Entry> schedules(TenantKey tenant, ZoneId defaultZone);
}
