package com.vulnops.platform.approval;

import com.vulnops.common.MailRedirect;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.tenant.TenantSite;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결재 기본 알림 (P-23 §12). 결재 엔진과 같은 트랜잭션에서 작업만 등록하고, 메일은 커밋한 뒤 {@link ApprovalNotifyJob}이 P-12의 {@code
 * called} 알림으로 만든다. 결정이 되돌려지면 알림도 나가지 않고, 알림이 실패해도 결정은 남는다.
 *
 * <p>결재 운영 테이블은 admin만 읽으므로 알림은 대상 레코드 없이 변수로 문서 번호·제목·링크를 받는다.
 */
@Component
class ApprovalNotifier {

  static final String REQUESTED = "approval.requested";
  static final String APPROVED = "approval.approved";
  static final String REJECTED = "approval.rejected";
  static final String WITHDRAWN = "approval.withdrawn";
  static final String OVERDUE = "approval.overdue";
  static final String CC = "approval.cc";
  static final String NO_APPROVERS = "approval.no_approvers";

  static final String DOCUMENT_PATH = "/app/approvals/";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final JobQueue jobs;
  private final TenantSite site;
  private final ObjectProvider<ApprovalListener> listeners;

  ApprovalNotifier(JobQueue jobs, TenantSite site, ObjectProvider<ApprovalListener> listeners) {
    this.listeners = listeners;
    this.jobs = jobs;
    this.site = site;
  }

  /**
   * @param request 결재 문서 (표시 값 포함으로 읽은 것)
   * @param order 차수 (없으면 null)
   * @param comments 의견 (없으면 null)
   */
  void send(
      RecordContext ctx,
      String notification,
      RecordData request,
      Collection<UUID> users,
      Integer order,
      String comments) {
    if (users == null || users.isEmpty() || ctx.packageApply()) {
      return;
    }
    Map<String, Object> vars = new LinkedHashMap<>();
    vars.put("number", request.get("number"));
    vars.put("subject", request.get("subject"));
    vars.put("requester", request.displayValue("requested_by").orElse(null));
    vars.put(
        "link",
        site.baseUrlOf(ctx.tenant()).map(u -> u + DOCUMENT_PATH + request.sysId()).orElse(null));
    if (order != null) {
      vars.put("order", order);
    }
    if (comments != null && !comments.isBlank()) {
      vars.put("comments", comments);
    }
    vars.values().removeIf(v -> v == null);
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("notification", notification);
    payload.put(
        "users", List.copyOf(new LinkedHashSet<>(users)).stream().map(UUID::toString).toList());
    payload.put("variables", vars);
    // 결재자의 결정·기한 지남 작업처럼 워크플로우 엔진 밖에서 보내는 알림도 시험하는 사람에게만 가게 결재마다 정한다
    MailRedirect.run(
        mailTo(ctx, request),
        () ->
            jobs.enqueue(
                ctx,
                JobRequest.now(
                    ApprovalNotifyJob.TYPE,
                    notification + " " + request.get("number"),
                    JSON.writeValueAsString(payload))));
  }

  private UUID mailTo(RecordContext ctx, RecordData request) {
    if (!(request.get("source_ref") instanceof UUID ref)) {
      return null;
    }
    return listeners.stream()
        .filter(l -> l.source().equals(request.get("source")))
        .map(l -> l.mailTo(ctx, ref))
        .filter(Objects::nonNull)
        .findFirst()
        .orElse(null);
  }
}
