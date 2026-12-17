package com.vulnops.platform.importset;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 가져오기 한 건의 상태 (P-14 §3.4). 실행·취소·묶음이 서로 겹치지 않게 행을 잠그고 읽는다. 저장은 레코드 엔진(system)으로 한다. 테넌트 트랜잭션 안에서만
 * 부른다.
 */
@Component
class ImportSets {

  static final String LOADED = "loaded";
  static final String QUEUED = "queued";
  static final String RUNNING = "running";
  static final String COMPLETED = "completed";
  static final String WITH_ERRORS = "completed_with_errors";
  static final String CANCELLED = "cancelled";
  static final String FAILED = "failed";

  /**
   * @param startedAt 이번 실행의 표시. 묶음 작업은 자기를 만든 실행과 같을 때만 처리한다 (취소한 뒤 다시 실행한 경우)
   */
  record Locked(UUID sysId, String state, OffsetDateTime startedAt, RecordData record) {}

  private final JdbcTemplate jdbc;
  private final RecordService records;

  ImportSets(JdbcTemplate jdbc, RecordService records) {
    this.jdbc = jdbc;
    this.records = records;
  }

  Optional<Locked> lock(RecordContext ctx, UUID id) {
    boolean exists =
        !jdbc.queryForList("SELECT 1 FROM \"sys_import_set\" WHERE \"sys_id\" = ? FOR UPDATE", id)
            .isEmpty();
    if (!exists) {
      return Optional.empty();
    }
    RecordData r =
        records
            .get(RecordContext.system(ctx.tenant()), ImportService.SET, id, DisplayMode.FALSE)
            .orElseThrow();
    return Optional.of(
        new Locked(id, (String) r.get("state"), (OffsetDateTime) r.get("started_at"), r));
  }

  void update(RecordContext ctx, UUID id, Map<String, Object> values) {
    records.update(
        RecordContext.system(ctx.tenant(), ctx.actor()),
        ImportService.SET,
        id,
        values,
        null,
        false);
  }

  /** 건수를 더한다. 잠근 뒤에 부른다 */
  void add(RecordContext ctx, Locked set, Map<String, Integer> counts) {
    Map<String, Object> values = new HashMap<>();
    counts.forEach((field, n) -> {
      if (n != 0) {
        values.put(field, ((Integer) set.record().get(field)) + n);
      }
    });
    if (!values.isEmpty()) {
      update(ctx, set.sysId(), values);
    }
  }

  static OffsetDateTime now() {
    // DB에 저장되는 정밀도로 맞춘다: 실행 표시로 비교한다
    return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
  }
}
