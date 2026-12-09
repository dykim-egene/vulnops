package com.vulnops.platform.approval;

import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.security.acl.AclEngine;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결재함과 결재 문서 보기 (P-23 §7). 운영 테이블은 admin만 읽을 수 있으므로 본인이 관계된 문서만 플랫폼 권한으로 읽어 보여 준다.
 * 요청자·결재자·참조자·admin만 문서를 본다.
 */
@Service
class ApprovalInbox {

  static final List<String> BOXES = List.of("todo", "requested", "done", "cc");

  /** 결재함 한 줄. {@code approval}은 내 결재 요청 (요청한 문서함은 null) */
  record Item(
      UUID request,
      UUID approval,
      String number,
      String subject,
      String state,
      String approvalState,
      String requestedBy,
      Object requestedOn,
      String tableName,
      UUID document) {}

  record Approver(
      UUID approval,
      UUID approver,
      String approverName,
      String state,
      String comments,
      Object decidedOn) {}

  record Line(
      UUID sysId,
      int order,
      String kind,
      String rule,
      Integer ruleValue,
      String state,
      Object dueOn,
      List<Approver> approvers) {}

  /**
   * @param myApproval 내가 지금 결정할 요청 (없으면 null)
   * @param canWithdraw 요청자이고 진행 중
   */
  record Document(
      UUID sysId,
      String number,
      String subject,
      String state,
      String source,
      String template,
      String tableName,
      UUID document,
      UUID requestedBy,
      String requestedByName,
      Object requestedOn,
      Object decidedOn,
      Map<String, Object> snapshot,
      List<Line> lines,
      UUID myApproval,
      boolean canWithdraw) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RecordService records;
  private final ApprovalService service;

  ApprovalInbox(RecordService records, ApprovalService service) {
    this.records = records;
    this.service = service;
  }

  List<Item> inbox(RecordContext ctx, String box, int limit, int offset) {
    UUID me = ApprovalService.user(ctx);
    RecordContext system = RecordContext.system(ctx.tenant());
    if (!BOXES.contains(box)) {
      throw RecordErrors.badRequest("APPROVAL_BOX", Msg.of("server.approval.box", BOXES));
    }
    int size = Math.max(1, Math.min(limit, RecordService.MAX_LIMIT));
    if ("requested".equals(box)) {
      return records
          .query(
              system,
              ApprovalService.REQUEST,
              EncodedQuery.parse("requested_by=" + me + "^ORDERBYDESCsys_created_on"),
              size,
              offset,
              DisplayMode.ALL)
          .rows()
          .stream()
          .map(r -> item(r, null))
          .toList();
    }
    String states =
        switch (box) {
          case "todo" -> "state=" + ApprovalService.REQUESTED;
          case "cc" -> "state=" + ApprovalService.CC;
          default -> "stateINapproved,rejected";
        };
    String order = "done".equals(box) ? "^ORDERBYDESCdecided_on" : "^ORDERBYDESCsys_created_on";
    List<RecordData> mine =
        records
            .query(
                system,
                ApprovalService.APPROVAL,
                EncodedQuery.parse("approver=" + me + "^" + states + order),
                size,
                offset,
                DisplayMode.FALSE)
            .rows();
    List<Item> out = new ArrayList<>();
    for (RecordData a : mine) {
      records
          .get(system, ApprovalService.REQUEST, (UUID) a.get("request"), DisplayMode.ALL)
          .ifPresent(r -> out.add(item(r, a)));
    }
    return out;
  }

  long todoCount(RecordContext ctx) {
    UUID me = ApprovalService.user(ctx);
    return records.count(
        RecordContext.system(ctx.tenant()),
        ApprovalService.APPROVAL,
        EncodedQuery.parse("approver=" + me + "^state=" + ApprovalService.REQUESTED));
  }

  Document document(RecordContext ctx, UUID request) {
    UUID me = ApprovalService.user(ctx);
    RecordContext system = RecordContext.system(ctx.tenant());
    RecordData r =
        records
            .get(system, ApprovalService.REQUEST, request, DisplayMode.ALL)
            .orElseThrow(RecordErrors::recordNotFound);
    List<RecordData> all = service.approvalsOf(system, "request=" + request);
    boolean requester = me.equals(r.get("requested_by"));
    boolean participant = all.stream().anyMatch(a -> me.equals(a.get("approver")));
    if (!requester && !participant && !(ctx.hasRole(AclEngine.ADMIN) && !ctx.system())) {
      // 관계없는 문서는 있는지도 알리지 않는다
      throw RecordErrors.recordNotFound();
    }
    boolean pending = ApprovalService.PENDING.equals(r.get("state"));
    UUID myApproval =
        pending
            ? all.stream()
                .filter(a ->
                    me.equals(a.get("approver"))
                        && ApprovalService.REQUESTED.equals(a.get("state")))
                .map(RecordData::sysId)
                .findFirst()
                .orElse(null)
            : null;
    Map<UUID, String> names = names(system, all);
    List<Line> lines = new ArrayList<>();
    for (RecordData l : service.linesOf(system, request)) {
      List<Approver> people =
          all.stream()
              .filter(a -> Objects.equals(l.sysId(), a.get("line")))
              .map(a ->
                  new Approver(
                      a.sysId(),
                      (UUID) a.get("approver"),
                      names.get((UUID) a.get("approver")),
                      (String) a.get("state"),
                      (String) a.get("comments"),
                      a.get("decided_on")))
              .toList();
      lines.add(
          new Line(
              l.sysId(),
              (Integer) l.get("order"),
              (String) l.get("kind"),
              (String) l.get("rule"),
              (Integer) l.get("rule_value"),
              (String) l.get("state"),
              l.get("due_on"),
              people));
    }
    String snapshot = (String) r.get("snapshot");
    return new Document(
        r.sysId(),
        (String) r.get("number"),
        (String) r.get("subject"),
        (String) r.get("state"),
        (String) r.get("source"),
        r.displayValue("template").orElse(null),
        (String) r.get("table_name"),
        (UUID) r.get("document"),
        (UUID) r.get("requested_by"),
        r.displayValue("requested_by").orElse(null),
        r.get("sys_created_on"),
        r.get("decided_on"),
        snapshot == null
            ? Map.of()
            : JSON.readValue(snapshot, new TypeReference<LinkedHashMap<String, Object>>() {}),
        lines,
        myApproval,
        requester && pending);
  }

  private Map<UUID, String> names(RecordContext system, List<RecordData> approvals) {
    Map<UUID, String> out = new LinkedHashMap<>();
    for (RecordData a : approvals) {
      UUID u = (UUID) a.get("approver");
      if (u != null && !out.containsKey(u)) {
        out.put(
            u,
            records
                .get(system, "sys_user", u, DisplayMode.FALSE)
                .map(x -> (String) x.get("name"))
                .orElse(null));
      }
    }
    return out;
  }

  private static Item item(RecordData r, RecordData approval) {
    return new Item(
        r.sysId(),
        approval == null ? null : approval.sysId(),
        (String) r.get("number"),
        (String) r.get("subject"),
        (String) r.get("state"),
        approval == null ? null : (String) approval.get("state"),
        r.displayValue("requested_by").orElse(null),
        r.get("sys_created_on"),
        (String) r.get("table_name"),
        (UUID) r.get("document"));
  }
}
