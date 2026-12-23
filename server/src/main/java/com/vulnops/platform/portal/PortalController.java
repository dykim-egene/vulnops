package com.vulnops.platform.portal;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 포털 API (P-15 §B.5). 로그인한 사용자 누구나 부를 수 있고, 안에서 읽고 쓰는 것은 모두 레코드 엔진의 ACL을 따른다. OAuth 연계 토큰의 허용 경로가
 * 아니다 (연계는 Table API를 쓴다).
 */
@RestController
@RequestMapping("/api/v1/portal")
public class PortalController {

  /** 홈의 내 요청 건수 */
  static final int HOME_REQUESTS = 5;

  public record Home(
      List<RequestForms.Link> links,
      List<RequestForms.Category> categories,
      int uncategorized,
      List<MyRequestsService.Row> requests) {}

  public record Submission(Map<String, Object> answers) {}

  private final RequestForms forms;
  private final RequestSubmitService submits;
  private final MyRequestsService requests;

  public PortalController(
      RequestForms forms, RequestSubmitService submits, MyRequestsService requests) {
    this.forms = forms;
    this.submits = submits;
    this.requests = requests;
  }

  @GetMapping("/home")
  ApiResult<Home> home() {
    RecordContext ctx = RecordContext.currentUser();
    List<RequestForms.Category> categories = forms.categories(ctx);
    return ApiResult.of(
        new Home(
            forms.links(ctx),
            categories,
            forms.uncategorized(ctx, categories),
            requests.list(ctx, null, 0, HOME_REQUESTS).rows()));
  }

  /**
   * @param category 분류 sys_id, {@code none}(분류 없음) 또는 비움(전체)
   */
  @GetMapping("/forms")
  ApiResult<List<RequestForms.FormSummary>> forms(@RequestParam(required = false) String category) {
    return ApiResult.of(forms.list(RecordContext.currentUser(), category));
  }

  @GetMapping("/forms/{formId}")
  ApiResult<RequestForms.Definition> form(@PathVariable String formId) {
    return ApiResult.of(forms.definition(RecordContext.currentUser(), formId));
  }

  /** 관리 화면의 미리보기 (§C.4, admin). 비활성 양식도 보이고 문구는 {@code lang} 언어 */
  @GetMapping("/forms/preview/{sysId}")
  ApiResult<RequestForms.Definition> preview(
      @PathVariable String sysId, @RequestParam(required = false) String lang) {
    return ApiResult.of(forms.preview(RecordContext.currentUser(), sysId, lang));
  }

  @PostMapping("/forms/{formId}/submit")
  ApiResult<RequestSubmitService.Submitted> submit(
      @PathVariable String formId, @RequestBody(required = false) Submission body) {
    return ApiResult.of(
        submits.submit(
            RecordContext.currentUser(), formId, body == null ? Map.of() : body.answers()));
  }

  @GetMapping("/requests")
  ApiResult<MyRequestsService.Page> requests(
      @RequestParam(required = false) String state,
      @RequestParam(defaultValue = "0") int offset,
      @RequestParam(defaultValue = "20") int limit) {
    return ApiResult.of(requests.list(RecordContext.currentUser(), state, offset, limit));
  }

  @GetMapping("/requests/{table}/{sysId}")
  ApiResult<MyRequestsService.Detail> request(
      @PathVariable String table, @PathVariable String sysId) {
    return ApiResult.of(requests.detail(RecordContext.currentUser(), table, sysId));
  }
}
