package com.vulnops.platform.security.acl;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiResult;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * ACL 판정 디버그 (P-05 §7, admin 전용): 호출한 사용자 기준으로 매칭 수준과 규칙별 결과를 보여 준다. 운영에서는 {@code
 * vulnops.security.acl.debug.enabled=false}(기본)로 막는다 — 막혀 있으면 404.
 */
@RestController
@RequestMapping("/api/v1/acl")
public class AclDebugController {

  private final AclEngine engine;
  private final boolean enabled;

  public AclDebugController(
      AclEngine engine, @Value("${vulnops.security.acl.debug.enabled:false}") boolean enabled) {
    this.engine = engine;
    this.enabled = enabled;
  }

  @GetMapping("/debug")
  ApiResult<AclEngine.Explanation> debug(
      @RequestParam String table,
      @RequestParam String operation,
      @RequestParam(name = "sys_id", required = false) String sysId,
      @RequestParam(required = false) String field) {
    if (!enabled) {
      throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", Msg.of("server.request.notFound"));
    }
    RecordContext ctx = RecordContext.currentUser();
    if (!ctx.hasRole(AclEngine.ADMIN)) {
      throw RecordErrors.forbidden();
    }
    Operation op;
    try {
      op = Operation.valueOf(operation.toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw RecordErrors.badRequest("INVALID_PARAMETER", Msg.of("server.acl.operation"));
    }
    UUID id;
    try {
      id = sysId == null || sysId.isBlank() ? null : UUID.fromString(sysId);
    } catch (IllegalArgumentException e) {
      throw RecordErrors.badRequest("INVALID_PARAMETER", Msg.of("server.acl.sysId"));
    }
    return ApiResult.of(
        engine.explain(ctx, table, op, id, field == null || field.isBlank() ? null : field));
  }
}
