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

/** 작업 API (P-12 §A.5·A.8). 조회와 예약 정의 편집은 Table API로 한다. 모두 admin만. */
@RestController
public class JobController {

  private final ScheduleService schedules;
  private final JobAdminService jobs;

  public JobController(ScheduleService schedules, JobAdminService jobs) {
    this.schedules = schedules;
    this.jobs = jobs;
  }

  /** 지금 실행. 이미 실행 중이면 409. */
  @PostMapping("/api/v1/jobs/scheduled/{id}/run")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void run(@PathVariable UUID id) {
    schedules.runNow(admin(), id);
  }

  /** 실패·확인 필요 작업을 다시 실행 */
  @PostMapping("/api/v1/jobs/{id}/retry")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void retry(@PathVariable UUID id) {
    jobs.retry(admin(), id);
  }

  /** 대기 중인 작업을 취소 */
  @PostMapping("/api/v1/jobs/{id}/cancel")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void cancel(@PathVariable UUID id) {
    jobs.cancel(admin(), id);
  }

  private static RecordContext admin() {
    RecordContext ctx = RecordContext.currentUser();
    if (!ctx.hasRole(AclEngine.ADMIN)) {
      throw RecordErrors.forbidden();
    }
    return ctx;
  }
}
