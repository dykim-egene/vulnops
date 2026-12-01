package com.vulnops.platform.script.api;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.script.ScriptExecution;
import com.vulnops.platform.script.ScriptHost;
import com.vulnops.platform.script.SyslogWriter;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Value;

/**
 * prelude.js가 받는 호스트 객체 ({@code Record} 생성, {@code gs}, {@code include}). 스크립트 전역에는 노출되지 않고 prelude
 * 클로저 안에만 있다. 사용자·Role은 실행 컨텍스트에서 읽기만 하며 바꾸는 API는 없다 (권한 상승 금지, ADR-003).
 */
public final class HostBridge {

  private final ScriptHost host;

  public HostBridge(ScriptHost host) {
    this.host = host;
  }

  private static ScriptExecution execution() {
    return ScriptExecution.active();
  }

  @HostAccess.Export
  public RecordHandle newRecord(String table) {
    return RecordHandle.create(host, table);
  }

  @HostAccess.Export
  public Value include(String name) {
    return host.include(name);
  }

  @HostAccess.Export
  public void log(String level, String message) {
    SyslogWriter.Level l =
        switch (level.toLowerCase(Locale.ROOT)) {
          case "error" -> SyslogWriter.Level.ERROR;
          case "warn" -> SyslogWriter.Level.WARN;
          case "debug" -> SyslogWriter.Level.DEBUG;
          default -> SyslogWriter.Level.INFO;
        };
    execution().log(l, message);
  }

  @HostAccess.Export
  public String userId() {
    RecordContext ctx = execution().ctx();
    return ctx.userSysId() == null ? null : ctx.userSysId().toString();
  }

  @HostAccess.Export
  public String userName() {
    return execution().ctx().userName();
  }

  @HostAccess.Export
  public boolean hasRole(String role) {
    RecordContext ctx = execution().ctx();
    return ctx.system() || ctx.hasRole(role);
  }

  @HostAccess.Export
  public String getProperty(String name) {
    return host.property(name).orElse(null);
  }

  /** 현재 시각 UTC ISO-8601 (초 단위) — encoded query 날짜 값으로 그대로 쓸 수 있다 */
  @HostAccess.Export
  public String nowDateTime() {
    return OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS).toString();
  }

  @HostAccess.Export
  public void addErrorMessage(String message) {
    execution().addErrorMessage(message);
  }
}
