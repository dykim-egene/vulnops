package com.vulnops.platform.script;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiResult;
import com.vulnops.common.Msg;
import com.vulnops.common.SysIds;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.AuditWriter;
import com.vulnops.platform.security.acl.AclEngine;
import com.vulnops.tenant.TenantJdbc;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스크립트 플랫폼 API (P-06 §5).
 *
 * <ul>
 *   <li>{@code POST /api/v1/script/validate} — 구문 검사 (admin, script_admin)
 *   <li>{@code POST /api/v1/script/background} — 백그라운드 스크립트 (admin). {@code
 *       vulnops.script.background-enabled=false}면 404. 실행 내역(스크립트 본문)은 sys_audit에 남긴다
 *   <li>{@code GET /api/v1/script/usages?api_name=} — Include 사용처 문자열 검색 (admin, script_admin, P-08
 *       §9.3)
 *   <li>{@code POST /api/v1/ajax/{apiName}/{method}} — client_callable Script Include 호출.
 *       client_callable 아니면 403, script_include execute ACL 거부면 403
 * </ul>
 */
@RestController
public class ScriptController {

  static final String SCRIPT_ADMIN = "script_admin";
  static final String BACKGROUND_TABLE = "sys_script_background";
  static final int MAX_SCRIPT = 100_000;

  private static final Pattern METHOD = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,99}$");
  private static final Set<String> BLOCKED_METHODS =
      Set.of(
          "constructor",
          "prototype",
          "toString",
          "toLocaleString",
          "valueOf",
          "hasOwnProperty",
          "isPrototypeOf",
          "propertyIsEnumerable",
          "apply",
          "call",
          "bind");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ScriptRunner runner;
  private final ScriptCache cache;
  private final AclEngine acl;
  private final AuditWriter audit;
  private final TenantJdbc tenantJdbc;
  private final ScriptProperties properties;
  private final ScriptUsageService usages;

  public ScriptController(
      ScriptRunner runner,
      ScriptCache cache,
      AclEngine acl,
      AuditWriter audit,
      TenantJdbc tenantJdbc,
      ScriptProperties properties,
      ScriptUsageService usages) {
    this.runner = runner;
    this.cache = cache;
    this.acl = acl;
    this.audit = audit;
    this.tenantJdbc = tenantJdbc;
    this.properties = properties;
    this.usages = usages;
  }

  /**
   * @param type business_rule(기본) / script_include / acl / background / expression / client /
   *     rest_operation / scheduled_job / script_action
   */
  public record ValidateRequest(String script, String type) {}

  public record ValidateResponse(boolean valid, List<ScriptRunner.SyntaxProblem> errors) {}

  @PostMapping("/api/v1/script/validate")
  ApiResult<ValidateResponse> validate(@RequestBody ValidateRequest request) {
    RecordContext ctx = RecordContext.currentUser();
    if (!ctx.hasRole(AclEngine.ADMIN) && !ctx.hasRole(SCRIPT_ADMIN)) {
      throw RecordErrors.forbidden();
    }
    String script = requireScript(request.script());
    List<ScriptRunner.SyntaxProblem> problems = runner.validate(kind(request.type()), script);
    return ApiResult.of(new ValidateResponse(problems.isEmpty(), problems));
  }

  @GetMapping("/api/v1/script/usages")
  ApiResult<ScriptUsageService.Usages> usages(@RequestParam("api_name") String apiName) {
    RecordContext ctx = RecordContext.currentUser();
    if (!ctx.hasRole(AclEngine.ADMIN) && !ctx.hasRole(SCRIPT_ADMIN)) {
      throw RecordErrors.forbidden();
    }
    return ApiResult.of(usages.find(ctx, apiName));
  }

  public record BackgroundRequest(String script) {}

  @PostMapping("/api/v1/script/background")
  ApiResult<ScriptRunner.BackgroundResult> background(@RequestBody BackgroundRequest request) {
    if (!properties.backgroundEnabled()) {
      throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", Msg.of("server.request.notFound"));
    }
    RecordContext ctx = RecordContext.currentUser();
    if (!ctx.hasRole(AclEngine.ADMIN)) {
      throw RecordErrors.forbidden();
    }
    String script = requireScript(request.script());
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          audit.event(
              BACKGROUND_TABLE,
              SysIds.newId(),
              "script",
              null,
              script,
              ctx.userName(),
              ctx.impersonatorName() == null ? null : "impersonated by " + ctx.impersonatorName());
          return null;
        });
    return ApiResult.of(runner.background(ctx, script));
  }

  @PostMapping(
      path = "/api/v1/ajax/{apiName}/{method}",
      produces = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<String> ajax(
      @PathVariable String apiName,
      @PathVariable String method,
      @RequestBody(required = false) String body) {
    RecordContext ctx = RecordContext.currentUser();
    ScriptCache.Include inc =
        cache
            .include(ctx.tenant(), apiName)
            .orElseThrow(() ->
                new ApiException(
                    HttpStatus.NOT_FOUND, "NOT_FOUND", Msg.of("server.script.includeNotFound")));
    if (!inc.clientCallable()) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "NOT_CLIENT_CALLABLE", Msg.of("server.script.notClientCallable"));
    }
    if (!acl.checkExecute(ctx, inc.apiName())) {
      throw RecordErrors.forbidden();
    }
    if (!METHOD.matcher(method).matches() || BLOCKED_METHODS.contains(method)) {
      throw new ApiException(
          HttpStatus.NOT_FOUND, "METHOD_NOT_FOUND", Msg.of("server.script.methodNotFound"));
    }
    String params = null;
    if (body != null && !body.isBlank()) {
      try {
        params = JSON.writeValueAsString(JSON.readTree(body));
      } catch (JacksonException e) {
        throw RecordErrors.badRequest("INVALID_JSON", Msg.of("server.rest.bodyNotJson"));
      }
    }
    String result = runner.callAjax(ctx, inc, method, params);
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .body("{\"result\":" + result + "}");
  }

  private static String requireScript(String script) {
    if (script == null || script.isBlank()) {
      throw RecordErrors.badRequest("INVALID_PARAMETER", Msg.of("server.script.required"));
    }
    if (script.length() > MAX_SCRIPT) {
      throw RecordErrors.badRequest("INVALID_PARAMETER", Msg.of("server.script.tooLong"));
    }
    return script;
  }

  private static ScriptKind kind(String type) {
    if (type == null || type.isBlank()) {
      return ScriptKind.BUSINESS_RULE;
    }
    try {
      return ScriptKind.valueOf(type.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw RecordErrors.badRequest("INVALID_PARAMETER", Msg.of("server.script.type"));
    }
  }
}
