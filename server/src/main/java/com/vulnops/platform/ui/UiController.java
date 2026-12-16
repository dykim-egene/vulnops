package com.vulnops.platform.ui;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 범용 렌더러 번들 API (P-08 §5.2, P-09 §4·§7.3). 메타데이터만 반환하고 레코드 값은 Table API로 읽는다. */
@RestController
@RequestMapping("/api/v1/ui")
public class UiController {

  private final FormBundleService forms;
  private final ListBundleService lists;
  private final NavigatorService navigator;
  private final UiPageService pages;

  public UiController(
      FormBundleService forms,
      ListBundleService lists,
      NavigatorService navigator,
      UiPageService pages) {
    this.forms = forms;
    this.lists = lists;
    this.navigator = navigator;
    this.pages = pages;
  }

  @GetMapping("/form/{table}")
  ApiResult<FormBundleService.FormBundle> form(
      @PathVariable String table,
      @RequestParam(required = false) String view,
      @RequestParam(name = "sys_id", required = false) String sysId,
      @RequestParam(name = "source_layout", defaultValue = "false") boolean sourceLayout) {
    return ApiResult.of(
        forms.bundle(RecordContext.currentUser(), table, view, id(sysId), sourceLayout));
  }

  @GetMapping("/list/{table}")
  ApiResult<ListBundleService.ListBundle> list(
      @PathVariable String table, @RequestParam(required = false) String view) {
    return ApiResult.of(lists.bundle(RecordContext.currentUser(), table, view));
  }

  @GetMapping("/navigator")
  ApiResult<NavigatorService.Tree> navigator() {
    return ApiResult.of(navigator.tree(RecordContext.currentUser()));
  }

  /** UI 페이지 내용 (P-20 §7). 없음·비활성·권한 없음은 모두 404 */
  @GetMapping("/page/{pageId}")
  ApiResult<UiPageService.Page> page(@PathVariable String pageId) {
    return ApiResult.of(pages.page(RecordContext.currentUser(), pageId));
  }

  private static UUID id(String sysId) {
    if (sysId == null || sysId.isBlank()) {
      return null;
    }
    try {
      return UUID.fromString(sysId);
    } catch (IllegalArgumentException e) {
      throw RecordErrors.recordNotFound();
    }
  }
}
