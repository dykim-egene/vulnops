package com.vulnops.platform.approval;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiResult;
import com.vulnops.common.MessageResolver;
import com.vulnops.common.Msg;
import com.vulnops.platform.approval.ApprovalService.Decision;
import com.vulnops.platform.approval.ApprovalService.NewRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

  record BulkInput(List<UUID> approvals, String comments) {}

  /** 일괄 승인의 한 건 결과. 실패하면 {@code code}와 {@code message} */
  record BulkItem(UUID approval, boolean ok, String code, String message) {}

  record BulkResult(List<BulkItem> results) {}

  /** 일괄 승인 한 번에 고를 수 있는 건수 */
  static final int BULK_MAX = 100;

  private static final Logger log = LoggerFactory.getLogger(ApprovalController.class);

  private final ApprovalService service;
  private final ApprovalInbox inbox;
  private final MessageResolver messages;

  ApprovalController(ApprovalService service, ApprovalInbox inbox, MessageResolver messages) {
    this.service = service;
    this.inbox = inbox;
    this.messages = messages;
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

  /** 전결 승인 (§9): 양식에서 전결을 허용한 결재 칸에서만 */
  @PostMapping("/api/v1/approval/{approval}/final_approve")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void finalApprove(@PathVariable UUID approval, @RequestBody(required = false) DecisionInput in) {
    service.decide(
        RecordContext.currentUser(), approval, Decision.FINAL, in == null ? null : in.comments());
  }

  /** 일괄 승인 (§14). 건마다 따로 저장해서 한 건이 실패해도 나머지는 처리하고 건별 결과를 돌려준다. 반려는 의견이 필수라 한 건씩 한다. */
  @PostMapping("/api/v1/approval/bulk_approve")
  ApiResult<BulkResult> bulkApprove(@RequestBody BulkInput in) {
    List<UUID> ids =
        in == null || in.approvals() == null
            ? List.of()
            : new ArrayList<>(new LinkedHashSet<>(in.approvals()));
    if (ids.isEmpty() || ids.size() > BULK_MAX || ids.contains(null)) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "APPROVAL_BULK", Msg.of("server.approval.bulkSize", BULK_MAX));
    }
    RecordContext ctx = RecordContext.currentUser();
    List<BulkItem> results = new ArrayList<>();
    for (UUID id : ids) {
      try {
        service.decide(ctx, id, Decision.APPROVE, in.comments());
        results.add(new BulkItem(id, true, null, null));
      } catch (ApiException e) {
        results.add(new BulkItem(id, false, e.code(), messages.resolve(e.msg())));
      } catch (RuntimeException e) {
        log.warn("Bulk approval failed for {}: {}", id, e.getClass().getSimpleName());
        results.add(
            new BulkItem(
                id,
                false,
                "APPROVAL_BULK_FAILED",
                messages.resolve(Msg.of("server.approval.bulkFailed"))));
      }
    }
    return ApiResult.of(new BulkResult(results));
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
