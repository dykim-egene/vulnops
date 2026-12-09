package com.vulnops.platform.mail;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.security.acl.AclEngine;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 메일 API (P-12 §B.8). 설정 편집과 메일·발송 로그 조회는 Table API로 한다. 모두 admin만. */
@RestController
class EmailController {

  private final EmailService emails;

  EmailController(EmailService emails) {
    this.emails = emails;
  }

  /** 지금 적용되는 발송 방식 */
  @GetMapping("/api/v1/email/status")
  ApiResult<EmailService.Status> status() {
    return ApiResult.of(emails.status(admin()));
  }

  /** 본인에게 시험 메일 */
  @PostMapping("/api/v1/email/test")
  ApiResult<EmailService.Queued> test() {
    return ApiResult.of(emails.sendTest(admin()));
  }

  /** 실패·확인 필요 메일을 다시 보낸다 */
  @PostMapping("/api/v1/email/{id}/resend")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void resend(@PathVariable UUID id) {
    emails.resend(admin(), id);
  }

  private static RecordContext admin() {
    RecordContext ctx = RecordContext.currentUser();
    if (!ctx.hasRole(AclEngine.ADMIN)) {
      throw RecordErrors.forbidden();
    }
    return ctx;
  }
}
