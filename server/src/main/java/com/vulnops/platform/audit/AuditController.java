package com.vulnops.platform.audit;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 레코드 감사 이력 (P-11 §A.4). 저장 단위(checkpoint) 그룹으로 최신순 페이징. */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

  private final AuditHistoryService history;

  public AuditController(AuditHistoryService history) {
    this.history = history;
  }

  @GetMapping("/{table}/{sysId}")
  ApiResult<List<AuditHistoryService.Entry>> history(
      @PathVariable String table,
      @PathVariable String sysId,
      @RequestParam(required = false) Integer limit,
      @RequestParam(required = false) Integer offset) {
    UUID id;
    try {
      id = UUID.fromString(sysId);
    } catch (IllegalArgumentException e) {
      throw RecordErrors.recordNotFound();
    }
    int l =
        limit == null || limit < 1
            ? RecordService.DEFAULT_LIMIT
            : Math.min(limit, RecordService.MAX_LIMIT);
    int o = offset == null || offset < 0 ? 0 : offset;
    return ApiResult.of(history.history(RecordContext.currentUser(), table, id, l, o));
  }
}
