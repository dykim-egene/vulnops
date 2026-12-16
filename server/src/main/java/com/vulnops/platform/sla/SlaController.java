package com.vulnops.platform.sla;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.sla.SlaService.Measurement;
import com.vulnops.platform.sla.SlaService.Preview;
import com.vulnops.platform.sla.SlaService.PreviewRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** SLA 조회·미리 보기·다시 계산 (P-16 §10). 정의와 시간표의 저장은 Table API로 한다 */
@RestController
class SlaController {

  record Measurements(List<Measurement> records) {}

  record ListRequest(String table, List<UUID> ids) {}

  record Urgent(Map<UUID, Measurement> records) {}

  private final SlaService service;

  SlaController(SlaService service) {
    this.service = service;
  }

  @GetMapping("/api/v1/sla/record/{table}/{sysId}")
  ApiResult<Measurements> record(@PathVariable String table, @PathVariable UUID sysId) {
    return ApiResult.of(
        new Measurements(service.forRecord(RecordContext.currentUser(), table, sysId)));
  }

  /** 목록의 SLA 컬럼 */
  @PostMapping("/api/v1/sla/list")
  ApiResult<Urgent> list(@RequestBody ListRequest in) {
    return ApiResult.of(
        new Urgent(
            service.mostUrgent(
                RecordContext.currentUser(), in.table(), in.ids() == null ? List.of() : in.ids())));
  }

  @PostMapping("/api/v1/sla/preview")
  ApiResult<Preview> preview(@RequestBody PreviewRequest in) {
    return ApiResult.of(service.preview(RecordContext.currentUser(), in));
  }

  @PostMapping("/api/v1/sla/record/{id}/recalculate")
  ApiResult<Measurement> recalculate(@PathVariable UUID id) {
    return ApiResult.of(service.recalculate(RecordContext.currentUser(), id));
  }
}
