package com.vulnops.platform.script.api;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.rest.outbound.RestMessageService;
import com.vulnops.platform.script.ScriptExecution;
import com.vulnops.platform.script.ScriptHost;
import com.vulnops.platform.script.SyslogWriter;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.Value;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * prelude.js가 받는 호스트 객체 ({@code Record} 생성, {@code gs}, {@code include}). 스크립트 전역에는 노출되지 않고 prelude
 * 클로저 안에만 있다. 사용자·Role은 실행 컨텍스트에서 읽기만 하며 바꾸는 API는 없다 (권한 상승 금지, ADR-003).
 */
public final class HostBridge {

  private static final JsonMapper REQUEST_JSON = JsonMapper.builder().build();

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

  /**
   * RestMessage.execute() (P-10 §6.4·6.6). 요청 값은 prelude가 만든 JSON {@code {params, query, headers,
   * body}} — 문자열 값만 받는다. credential은 플랫폼이 붙이고 스크립트에는 돌려주지 않는다.
   */
  @HostAccess.Export
  public OutboundResponseHandle executeRest(String api, String function, String requestJson) {
    JsonNode req;
    try {
      req = REQUEST_JSON.readTree(requestJson == null ? "{}" : requestJson);
    } catch (RuntimeException e) {
      throw new ScriptApiException("RestMessage: invalid request value");
    }
    String body = req.path("body").isString() ? req.path("body").asString() : null;
    return new OutboundResponseHandle(
        host.restMessage(
            new RestMessageService.Call(
                api,
                function,
                strings(req.path("params")),
                strings(req.path("query")),
                strings(req.path("headers")),
                body)));
  }

  private static Map<String, String> strings(JsonNode node) {
    Map<String, String> out = new LinkedHashMap<>();
    if (node != null && node.isObject()) {
      for (Map.Entry<String, JsonNode> e : node.properties()) {
        out.put(e.getKey(), e.getValue().isNull() ? "" : e.getValue().asString(""));
      }
    }
    return out;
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

  /**
   * @param record 대상 레코드 (없으면 null)
   */
  @HostAccess.Export
  public void eventQueue(String name, RecordHandle record, String parm1, String parm2) {
    if (record != null && record.getUniqueValue() == null) {
      throw new ScriptApiException("eventQueue: the record is empty");
    }
    host.eventQueue(
        name,
        record == null ? null : record.table(),
        record == null ? null : UUID.fromString(record.getUniqueValue()),
        parm1,
        parm2);
  }

  /**
   * @param record 대상 레코드 (없으면 null)
   * @param inputs 입력 변수 JSON 객체 문자열 (스크립트 객체를 호스트로 넘기지 않는다)
   */
  @HostAccess.Export
  public String startWorkflow(String name, RecordHandle record, String inputs) {
    if (record != null && record.getUniqueValue() == null) {
      throw new ScriptApiException("startWorkflow: the record is empty");
    }
    return host.startWorkflow(
        name,
        record == null ? null : record.table(),
        record == null ? null : UUID.fromString(record.getUniqueValue()),
        inputs);
  }

  @HostAccess.Export
  public String getProperty(String name) {
    return host.property(name).orElse(null);
  }

  /**
   * @param args 문자열 배열의 JSON (스크립트 객체를 호스트로 넘기지 않는다)
   */
  @HostAccess.Export
  public String getMessage(String key, String args) {
    List<String> values = new ArrayList<>();
    try {
      for (JsonNode n : REQUEST_JSON.readTree(args)) {
        values.add(n.asString(""));
      }
    } catch (RuntimeException e) {
      throw new ScriptApiException("getMessage: invalid arguments");
    }
    return host.message(key, values);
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
