package com.vulnops.platform.job;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.security.acl.AclEngine;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 예약 작업 API (P-12 §A.5). 정의는 Table API로 편집하고, 여기에는 "지금 실행"만 둔다. */
@RestController
public class ScheduledJobController {

  private final ScheduleService schedules;

  public ScheduledJobController(ScheduleService schedules) {
    this.schedules = schedules;
  }

  /** 다른 사용자로 실행하게 할 수 있으므로 admin만. 이미 실행 중이면 409. */
  @PostMapping("/api/v1/jobs/scheduled/{id}/run")
  @ResponseStatus(HttpStatus.ACCEPTED)
  void run(@PathVariable UUID id) {
    RecordContext ctx = RecordContext.currentUser();
    if (!ctx.hasRole(AclEngine.ADMIN)) {
      throw RecordErrors.forbidden();
    }
    schedules.runNow(ctx, id);
  }
}
