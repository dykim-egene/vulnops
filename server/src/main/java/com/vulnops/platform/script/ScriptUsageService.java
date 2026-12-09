package com.vulnops.platform.script;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.Operator;
import com.vulnops.platform.security.acl.AclEngine;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * "이 Include를 사용하는 스크립트" (P-08 §9.3). 스크립트 본문 문자열 검색이라 동적으로 만든 이름은 찾지 못한다. {@code scope.Name}이면 짧은
 * 이름({@code Name})도 찾으므로 다른 스코프의 같은 이름이 섞일 수 있다. 실행 사용자 권한(ACL)으로 읽으므로 읽을 수 없는 레코드는 결과에 없다.
 */
@Service
public class ScriptUsageService {

  static final int MAX_PER_TABLE = 200;
  private static final Pattern API_NAME = Pattern.compile("^[A-Za-z_$][A-Za-z0-9_$.]{0,199}$");

  /** 서버 스크립트는 {@code include('x')}, 클라이언트 스크립트는 {@code callInclude('x'} */
  private static final List<Target> TARGETS =
      List.of(
          new Target("sys_script", "include("),
          new Target("sys_script_include", "include("),
          new Target("sys_security_acl", "include("),
          new Target("sysevent_script_action", "include("),
          new Target("sys_client_script", "callInclude("),
          new Target("sys_ui_script", "callInclude("));

  /** 예약 작업은 admin만 읽을 수 있다 (P-12 §A.5) */
  private static final Target SCHEDULED = new Target("sysauto_script", "include(");

  private record Target(String table, String call) {}

  public record Usage(String table, @JsonProperty("sys_id") String sysId, String name) {}

  /**
   * @param truncated 어느 테이블이든 {@link #MAX_PER_TABLE}건을 넘어 잘렸으면 true
   */
  public record Usages(List<Usage> usages, boolean truncated) {}

  private final RecordService records;

  public ScriptUsageService(RecordService records) {
    this.records = records;
  }

  public Usages find(RecordContext ctx, String apiName) {
    if (apiName == null || !API_NAME.matcher(apiName).matches()) {
      throw RecordErrors.badRequest("INVALID_PARAMETER", Msg.of("server.script.apiName"));
    }
    // 같은 스코프 안에서는 짧은 이름으로도 부를 수 있다 (include('VulnUtils'))
    int dot = apiName.lastIndexOf('.');
    List<String> names = dot < 0 ? List.of(apiName) : List.of(apiName, apiName.substring(dot + 1));
    List<Usage> result = new ArrayList<>();
    boolean truncated = false;
    List<Target> targets = new ArrayList<>(TARGETS);
    if (ctx.hasRole(AclEngine.ADMIN)) {
      targets.add(SCHEDULED);
    }
    for (Target target : targets) {
      List<String> needles = new ArrayList<>();
      for (String name : names) {
        needles.add(target.call() + "'" + name + "'");
        needles.add(target.call() + "\"" + name + "\"");
      }
      EncodedQuery query =
          new EncodedQuery(
              List.of(
                  new EncodedQuery.Group(
                      List.of(
                          new EncodedQuery.Clause(
                              needles.stream()
                                  .map(n -> new EncodedQuery.Condition("script", Operator.LIKE, n))
                                  .toList())))),
              List.of(new EncodedQuery.Order("name", false)));
      var page = records.query(ctx, target.table(), query, MAX_PER_TABLE, 0, DisplayMode.FALSE);
      truncated |= page.totalCount() > MAX_PER_TABLE;
      for (RecordData row : page.rows()) {
        // LIKE는 대소문자를 구분하지 않으므로 정확히 일치하는 것만 남긴다
        Object script = row.get("script");
        if (script instanceof String s && needles.stream().anyMatch(s::contains)) {
          Object name = row.get("name");
          result.add(
              new Usage(
                  target.table(), row.sysId().toString(), name == null ? "" : name.toString()));
        }
      }
    }
    return new Usages(result, truncated);
  }
}
