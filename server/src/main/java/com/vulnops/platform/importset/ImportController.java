package com.vulnops.platform.importset;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.ApiResult;
import com.vulnops.common.Msg;
import com.vulnops.platform.importset.ImportRunService.Preview;
import com.vulnops.platform.importset.ImportService.ImportSet;
import com.vulnops.platform.importset.ImportService.Rows;
import com.vulnops.platform.importset.ImportService.Sample;
import com.vulnops.platform.importset.ImportService.Source;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

/** 데이터 가져오기 (P-14 §8). UI 사용자와 연계 토큰이 함께 쓴다 */
@RestController
@RequestMapping("/api/v1/import")
class ImportController {

  private final ImportService service;
  private final ImportRunService runs;

  ImportController(ImportService service, ImportRunService runs) {
    this.service = service;
    this.runs = runs;
  }

  @GetMapping("/sources")
  ApiResult<List<Source>> sources() {
    return ApiResult.of(service.sources(RecordContext.currentUser()));
  }

  /**
   * 본문 = 파일. 쿼리는 직접 읽는다: 컨테이너의 파라미터 해석은 Content-Type이 폼이면(curl {@code --data-binary}의 기본값) 본문을 먼저
   * 읽어 버린다.
   */
  @PostMapping("/sources/{apiName}/sets")
  @ResponseStatus(HttpStatus.CREATED)
  ApiResult<ImportSet> upload(@PathVariable String apiName, HttpServletRequest request)
      throws IOException {
    MultiValueMap<String, String> query =
        UriComponentsBuilder.newInstance().query(request.getQueryString()).build().getQueryParams();
    RecordContext ctx = RecordContext.currentUser();
    boolean run = "true".equals(query.getFirst("run"));
    if (run) {
      runs.checkRunnable(ctx, apiName);
    }
    ImportSet set =
        service.upload(
            ctx,
            apiName,
            decode(query.getFirst("file_name")),
            request.getContentLengthLong(),
            request.getInputStream(),
            integration());
    if (run) {
      set = runs.run(ctx, set.sysId(), false, integration());
    }
    return ApiResult.of(set);
  }

  /** 매핑 편집: 예시 파일의 컬럼과 앞 행. 저장하지 않는다 */
  @PostMapping("/definitions/{sourceId}/sample")
  ApiResult<Sample> sample(@PathVariable UUID sourceId, HttpServletRequest request)
      throws IOException {
    return ApiResult.of(
        service.sample(
            RecordContext.currentUser(),
            sourceId,
            request.getContentLengthLong(),
            request.getInputStream()));
  }

  record RunRequest(String only) {}

  record PreviewRequest(List<Integer> rows) {}

  @PostMapping("/sets/{id}/preview")
  ApiResult<Preview> preview(
      @PathVariable UUID id, @RequestBody(required = false) PreviewRequest in) {
    return ApiResult.of(
        runs.preview(
            RecordContext.currentUser(), id, in == null ? null : in.rows(), integration()));
  }

  @PostMapping("/sets/{id}/run")
  @ResponseStatus(HttpStatus.ACCEPTED)
  ApiResult<ImportSet> run(@PathVariable UUID id, @RequestBody(required = false) RunRequest in) {
    String only = in == null ? null : in.only();
    if (only != null && !"error".equals(only)) {
      throw RecordErrors.validation(
          List.of(new FieldError("only", Msg.of("server.field.invalidChoice"))));
    }
    return ApiResult.of(runs.run(RecordContext.currentUser(), id, only != null, integration()));
  }

  @PostMapping("/sets/{id}/cancel")
  ApiResult<ImportSet> cancel(@PathVariable UUID id) {
    return ApiResult.of(runs.cancel(RecordContext.currentUser(), id));
  }

  private static boolean integration() {
    return AuthenticatedUser.current().map(AuthenticatedUser::integration).orElse(false);
  }

  @GetMapping("/sets/{id}")
  ApiResult<ImportSet> get(@PathVariable UUID id) {
    return ApiResult.of(service.get(RecordContext.currentUser(), id));
  }

  @GetMapping("/sets/{id}/rows")
  ApiResult<Rows> rows(
      @PathVariable UUID id,
      @RequestParam(required = false) String state,
      @RequestParam(defaultValue = "20") int limit,
      @RequestParam(defaultValue = "0") int offset) {
    return ApiResult.of(service.rows(RecordContext.currentUser(), id, state, limit, offset));
  }

  private static String decode(String value) {
    if (value == null) {
      return null;
    }
    try {
      return UriUtils.decode(value.replace('+', ' '), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return value;
    }
  }
}
