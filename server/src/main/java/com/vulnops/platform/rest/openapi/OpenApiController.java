package com.vulnops.platform.rest.openapi;

import com.vulnops.platform.record.RecordContext;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 자동 생성 OpenAPI 3.1 문서 (P-10 §4.2). 일반 사용자·연계 토큰 모두 쓸 수 있고, 연계 토큰은 ws_access가 적용된다
 * (IntegrationApiFilter). 응답은 래퍼 없이 OpenAPI 문서 그대로다 (api-contract 예외).
 */
@RestController
@RequestMapping("/api/v1/openapi")
public class OpenApiController {

  private final OpenApiService openApi;

  public OpenApiController(OpenApiService openApi) {
    this.openApi = openApi;
  }

  @GetMapping("/table/{table}")
  ResponseEntity<Map<String, Object>> table(@PathVariable String table) {
    return ResponseEntity.ok(openApi.table(RecordContext.currentUser(), table));
  }

  @GetMapping("/scripted/{scope}/{apiId}")
  ResponseEntity<Map<String, Object>> scripted(
      @PathVariable String scope, @PathVariable String apiId) {
    return ResponseEntity.ok(openApi.scripted(RecordContext.currentUser(), scope, apiId));
  }
}
