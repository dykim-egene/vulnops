package com.vulnops.platform.sla;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.sla.HolidayService.CheckRequest;
import com.vulnops.platform.sla.HolidayService.CheckResult;
import com.vulnops.platform.sla.HolidayService.Item;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 휴일 달력 관리 (P-16 §3.1·§10, admin) */
@RestController
@RequestMapping("/api/v1/sla/holiday-calendar/{id}")
class HolidayController {

  record SaveRequest(List<Item> items) {}

  record Count(int count) {}

  private final HolidayService service;

  HolidayController(HolidayService service) {
    this.service = service;
  }

  @PostMapping("/check")
  ApiResult<CheckResult> check(@PathVariable UUID id, @RequestBody CheckRequest in) {
    return ApiResult.of(service.check(RecordContext.currentUser(), id, in));
  }

  @PostMapping("/holidays")
  ApiResult<Count> save(@PathVariable UUID id, @RequestBody SaveRequest in) {
    return ApiResult.of(new Count(service.save(RecordContext.currentUser(), id, in.items())));
  }

  @GetMapping("/recalculate")
  ApiResult<Count> affected(@PathVariable UUID id) {
    return ApiResult.of(new Count(service.affected(RecordContext.currentUser(), id)));
  }

  @PostMapping("/recalculate")
  ApiResult<Count> recalculate(@PathVariable UUID id) {
    return ApiResult.of(new Count(service.recalculate(RecordContext.currentUser(), id)));
  }
}
