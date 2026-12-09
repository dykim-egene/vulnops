package com.vulnops.platform.approval;

import com.vulnops.common.ApiResult;
import com.vulnops.platform.approval.ApprovalService.NewRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 결재 API (P-23 §15). 운영 테이블은 Table API로 쓸 수 없고 이 API만 결재 엔진을 부른다. */
@RestController
class ApprovalController {

  record RequestInput(
      UUID template, String table, UUID document, Map<Integer, List<UUID>> approvers) {}

  record DecisionInput(String comments) {}

  record ReassignInput(UUID approver) {}

  record AssignInput(List<UUID> approvers) {}

  record Inbox(List<ApprovalInbox.Item> items) {}

  record Count(long todo) {}

  private final ApprovalService service;
  private final ApprovalInbox inbox;

  ApprovalController(ApprovalService service, ApprovalInbox inbox) {
    this.service = service;
    this.inbox = inbox;
  }

  /** 결재 요청. OAuth 연계로 부르면 출처는 api */
  @PostMapping("/api/v1/approval")
  @ResponseStatus(HttpStatus.CREATED)
  ApiResult<ApprovalInbox.Document> request(@RequestBody RequestInput in) {
    RecordContext ctx = RecordContext.currentUser();
    boolean api = AuthenticatedUser.current().map(u -> u.oauthClient() != null).orElse(false);
    UUID id =
        service.request(
            ctx,
            new NewRequest(
                in.template(),
                in.table(),
                in.document(),
                in.approvers(),
                api ? ApprovalService.SOURCE_API : ApprovalService.SOURCE_MANUAL,
                null));
    return ApiResult.of(inbox.document(ctx, id));
  }

  @GetMapping("/api/v1/approval/inbox")
  ApiResult<Inbox> inbox(
      @RequestParam(name = "box", defaultValue = "todo") String box,
      @RequestParam(name = "limit", defaultValue = "50") int limit,
      @RequestParam(name = "offset", defaultValue = "0") int offset) {
    return ApiResult.of(
        new Inbox(inbox.inbox(RecordContext.currentUser(), box, limit, Math.max(0, offset))));
  }

  @GetMapping("/api/v1/approval/inbox/count")
  ApiResult<Count> count() {
    return ApiResult.of(new Count(inbox.todoCount(RecordContext.currentUser())));
  }

  /** 업무 폼의 결재 탭: 요청할 수 있는 양식과 이 레코드의 결재 문서 */
  @GetMapping("/api/v1/approval/record/{table}/{document}")
  ApiResult<ApprovalInbox.RecordApprovals> forRecord(
      @PathVariable String table, @PathVariable UUID document) {
    return ApiResult.of(inbox.forRecord(RecordContext.currentUser(), table, document));
  }

  @GetMapping("/api/v1/approval/{request}")
  ApiResult<ApprovalInbox.Document> document(@PathVariable UUID request) {
    return ApiResult.of(inbox.document(RecordContext.currentUser(), request));
  }

  @PostMapping("/api/v1/approval/{approval}/approve")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void approve(@PathVariable UUID approval, @RequestBody(required = false) DecisionInput in) {
    service.decide(RecordContext.currentUser(), approval, true, in == null ? null : in.comments());
  }

  @PostMapping("/api/v1/approval/{approval}/reject")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void reject(@PathVariable UUID approval, @RequestBody(required = false) DecisionInput in) {
    service.decide(RecordContext.currentUser(), approval, false, in == null ? null : in.comments());
  }

  @PostMapping("/api/v1/approval/{request}/withdraw")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void withdraw(@PathVariable UUID request) {
    service.withdraw(RecordContext.currentUser(), request);
  }

  /** admin: 진행 중인 결재 취소 */
  @PostMapping("/api/v1/approval/{request}/cancel")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void cancel(@PathVariable UUID request) {
    RecordContext ctx = RecordContext.currentUser();
    ApprovalService.requireAdmin(ctx);
    service.cancel(ctx, request, true);
  }

  /** admin: 결재자 변경 */
  @PostMapping("/api/v1/approval/{approval}/reassign")
  ApiResult<Map<String, UUID>> reassign(
      @PathVariable UUID approval, @RequestBody ReassignInput in) {
    return ApiResult.of(
        Map.of("approval", service.reassign(RecordContext.currentUser(), approval, in.approver())));
  }

  /** admin: 결재자가 없어 멈춘 차수에 결재자 넣기 */
  @PostMapping("/api/v1/approval/line/{line}/assign")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void assign(@PathVariable UUID line, @RequestBody AssignInput in) {
    service.assignStalled(RecordContext.currentUser(), line, in.approvers());
  }
}
