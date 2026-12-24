package com.vulnops.platform.script;

import com.vulnops.common.RequestId;
import com.vulnops.common.SysIds;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * syslog 기록 (P-06, P-17에서 확장). 스크립트 오류는 바깥 트랜잭션을 롤백하므로 로그는 별도 트랜잭션에 쓴다. 레코드 엔진을 거치지 않는 로그 테이블 자체
 * 기록이다 (server/CLAUDE.md 예외). 기록 실패는 업무 처리에 영향을 주지 않는다.
 */
@Component
public class SyslogWriter {

  public static final String TABLE = "syslog";

  /** 메시지 길이 상한 (스크립트가 대량 문자열을 남기는 것 방지) */
  static final int MAX_MESSAGE = 4000;

  /** 한 실행에서 남길 수 있는 로그 수 상한 */
  static final int MAX_ENTRIES = 200;

  private static final Logger log = LoggerFactory.getLogger(SyslogWriter.class);

  /** 이보다 낮은 수준은 저장하지 않는다 (P-17 §A.2) */
  static final String PROP_MIN_LEVEL = "vulnops.syslog.min_level";

  private final TenantJdbc tenantJdbc;
  private final SystemPropertyService properties;

  public SyslogWriter(TenantJdbc tenantJdbc, SystemPropertyService properties) {
    this.tenantJdbc = tenantJdbc;
    this.properties = properties;
  }

  public enum Level {
    DEBUG,
    INFO,
    WARN,
    ERROR
  }

  /**
   * @param source 예: {@code sys_script:Set severity}
   */
  public record Entry(
      Level level, String source, String sourceTable, UUID sourceSysId, String message) {

    public Entry {
      if (message != null && message.length() > MAX_MESSAGE) {
        message = message.substring(0, MAX_MESSAGE) + "…";
      }
    }
  }

  public void write(TenantKey tenant, String user, List<Entry> entries) {
    if (entries.isEmpty()) {
      return;
    }
    try {
      tenantJdbc.inNewTenantTransaction(
          tenant,
          jdbc -> {
            // 새 트랜잭션 안에서 읽는다: 바깥 트랜잭션이 이미 실패한 상태일 수 있다
            Level min = minLevel(tenant);
            for (Entry e : entries) {
              if (e.level().compareTo(min) < 0) {
                continue;
              }
              jdbc.sql(
                      "INSERT INTO \"syslog\" (\"sys_id\", \"sys_created_by\", \"sys_updated_by\","
                          + " \"level\", \"source\", \"source_table\", \"source_sys_id\", \"message\","
                          + " \"request_id\") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                  .params(
                      SysIds.newId(),
                      user,
                      user,
                      e.level().name().toLowerCase(java.util.Locale.ROOT),
                      truncate(e.source(), 200),
                      e.sourceTable(),
                      e.sourceSysId(),
                      e.message(),
                      RequestId.current())
                  .update();
            }
            return null;
          });
    } catch (RuntimeException ex) {
      // 메시지 본문은 남기지 않는다 (스크립트가 개인정보를 기록했을 수 있음)
      log.warn(
          "Failed to write syslog ({} entries): {}", entries.size(), ex.getClass().getSimpleName());
    }
  }

  /** 속성이 없거나 잘못된 값이면 모두 저장한다 */
  private Level minLevel(TenantKey tenant) {
    String value =
        properties
            .get(tenant, PROP_MIN_LEVEL)
            .map(SystemPropertyService.Property::value)
            .orElse("");
    for (Level level : Level.values()) {
      if (value != null && level.name().equalsIgnoreCase(value.trim())) {
        return level;
      }
    }
    return Level.DEBUG;
  }

  private static String truncate(String s, int max) {
    if (s == null) {
      return "script";
    }
    return s.length() > max ? s.substring(0, max) : s;
  }
}
