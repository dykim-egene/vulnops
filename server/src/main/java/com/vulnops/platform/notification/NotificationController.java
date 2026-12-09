package com.vulnops.platform.notification;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.notification.NotificationAdminService.PreviewRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.security.acl.AclEngine;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 알림 API (P-12 §B.6·B.8). 정의 편집은 Table API로 한다. */
@RestController
class NotificationController {

  record PreferenceInput(boolean enabled) {}

  private final NotificationAdminService admin;
  private final NotificationPreferenceService preferences;

  NotificationController(
      NotificationAdminService admin, NotificationPreferenceService preferences) {
    this.admin = admin;
    this.preferences = preferences;
  }

  /** 편집 중인 알림·템플릿·레이아웃에서 쓸 수 있는 변수 (admin) */
  @GetMapping("/api/v1/notifications/variables")
  ApiResult<NotificationAdminService.Variables> variables(
      @RequestParam(name = "table", required = false) String table,
      @RequestParam(name = "send_when", required = false) String sendWhen,
      @RequestParam(name = "variables", required = false) List<String> variables,
      @RequestParam(name = "layout", defaultValue = "false") boolean layout) {
    return ApiResult.of(
        admin.variables(
            admin(),
            table,
            sendWhen == null || sendWhen.isBlank() ? null : sendWhen,
            variables == null ? List.of() : variables,
            layout));
  }

  /** 한 사람이 받을 내용. 메일은 보내지 않는다 (admin) */
  @PostMapping("/api/v1/notifications/preview")
  ApiResult<NotificationSender.Preview> preview(@RequestBody PreviewRequest request) {
    return ApiResult.of(admin.preview(admin(), request));
  }

  /** 내 알림 설정 */
  @GetMapping("/api/v1/notifications/preferences")
  ApiResult<List<NotificationPreferenceService.Preference>> preferences() {
    return ApiResult.of(preferences.list(RecordContext.currentUser()));
  }

  @PutMapping("/api/v1/notifications/preferences/{notification}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void setPreference(@PathVariable UUID notification, @RequestBody PreferenceInput input) {
    preferences.set(RecordContext.currentUser(), notification, input.enabled());
  }

  private static RecordContext admin() {
    RecordContext ctx = RecordContext.currentUser();
    if (!ctx.hasRole(AclEngine.ADMIN)) {
      throw RecordErrors.forbidden();
    }
    return ctx;
  }
}
