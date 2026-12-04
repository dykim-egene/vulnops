package com.vulnops.platform.rest.explorer;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** REST API Explorer (P-10 §4.3·§4.4). 권한: rest_api_explorer 또는 admin. 연계 토큰 허용 경로가 아니다. */
@RestController
@RequestMapping("/api/v1/rest-explorer")
public class RestExplorerController {

  public record RunRequest(String runAs) {}

  private final RestExplorerService explorer;
  private final RestTestRunner runner;

  public RestExplorerController(RestExplorerService explorer, RestTestRunner runner) {
    this.explorer = explorer;
    this.runner = runner;
  }

  @PostMapping("/execute")
  public ApiResult<RestExplorerService.Result> execute(
      @RequestBody RestExplorerService.Request request,
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
    return ApiResult.of(explorer.execute(RecordContext.currentUser(), request, authorization));
  }

  @PostMapping("/collections/{id}/run")
  public ApiResult<RestTestRunner.Run> run(
      @PathVariable UUID id,
      @RequestBody(required = false) RunRequest request,
      @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
    return ApiResult.of(
        runner.run(
            RecordContext.currentUser(),
            id,
            request == null ? null : request.runAs(),
            authorization));
  }
}
