package com.vulnops.platform.approval;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.security.acl.AclEngine;
import java.util.ArrayList;
import java.util.HashMap;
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
      UUID document,
      boolean overdue) {}

  /** 요청할 수 있는 양식. {@code choose}는 요청자가 결재자를 골라야 하는 차수 */
  record Template(UUID sysId, String name, String description, List<Integer> choose) {}

  /** 업무 폼의 결재 탭: 요청할 수 있는 양식과 이 레코드의 결재 문서 (내가 볼 수 있는 것) */
  record RecordApprovals(List<Template> templates, List<Item> documents) {}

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
      Object overdueOn,
      List<Approver> approvers) {}

  /**
   * @param myApproval 내가 지금 결정할 요청 (없으면 null)
   * @param canWithdraw 요청자이고 진행 중
   * @param current 결재 문서에 보인 필드의 지금 값 (내가 읽을 수 있는 필드만, 레코드를 못 읽으면 비어 있음)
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
      boolean canWithdraw,
      Map<String, Object> current,
      boolean recordReadable) {}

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
          .map(r -> item(system, r, null))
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
          .ifPresent(r -> out.add(item(system, r, a)));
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
              l.get("overdue_on"),
              people));
    }
    String snapshot = (String) r.get("snapshot");
    Map<String, Object> shown =
        snapshot == null
            ? Map.of()
            : JSON.readValue(snapshot, new TypeReference<LinkedHashMap<String, Object>>() {});
    // 지금 값은 보는 사람의 권한으로 읽는다
    RecordData now =
        records
            .get(ctx, (String) r.get("table_name"), (UUID) r.get("document"), DisplayMode.ALL)
            .orElse(null);
    Map<String, Object> current = new LinkedHashMap<>();
    if (now != null) {
      for (String f : shown.keySet()) {
        if (now.has(f)) {
          Map<String, Object> pair = new HashMap<>();
          Object value = now.get(f);
          pair.put("value", value == null ? null : String.valueOf(value));
          pair.put(
              "display_value",
              now.displayValue(f).orElse(value == null ? null : String.valueOf(value)));
          current.put(f, pair);
        }
      }
    }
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
        shown,
        lines,
        myApproval,
        requester && pending,
        current,
        now != null);
  }

  /** 업무 폼의 결재 탭 (대상 레코드를 읽을 수 있는 사람만) */
  RecordApprovals forRecord(RecordContext ctx, String tableName, UUID document) {
    UUID me = ApprovalService.user(ctx);
    TableMeta table = records.table(ctx, tableName);
    if (records.get(ctx, table.name(), document, DisplayMode.FALSE).isEmpty()) {
      throw RecordErrors.recordNotFound();
    }
    RecordContext system = RecordContext.system(ctx.tenant());
    List<Template> templates = new ArrayList<>();
    for (RecordData t : service.templatesFor(system, table, true)) {
      List<Integer> choose =
          service.templateLinesOf(system, t.sysId()).stream()
              .filter(l -> ApprovalApprovers.REQUESTER.equals(l.get("approver_type")))
              .map(l -> (Integer) l.get("order"))
              .toList();
      templates.add(
          new Template(t.sysId(), (String) t.get("name"), (String) t.get("description"), choose));
    }
    boolean admin = ctx.hasRole(AclEngine.ADMIN) && !ctx.system();
    List<Item> documents = new ArrayList<>();
    for (RecordData r : service.requestsOf(system, table.name(), document)) {
      RecordData mine = null;
      if (!me.equals(r.get("requested_by"))) {
        List<RecordData> own =
            service.approvalsOf(system, "request=" + r.sysId() + "^approver=" + me);
        if (own.isEmpty() && !admin) {
          continue;
        }
        mine = own.isEmpty() ? null : own.get(own.size() - 1);
      }
      documents.add(item(system, r, mine));
    }
    return new RecordApprovals(templates, documents);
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

  /** 내 요청이 있으면 그 차수, 없으면 문서의 진행 중인 차수가 기한을 넘겨 다시 알렸는지 */
  private boolean overdue(RecordContext system, RecordData r, RecordData approval) {
    if (!ApprovalService.PENDING.equals(r.get("state"))) {
      return false;
    }
    if (approval != null && !ApprovalService.REQUESTED.equals(approval.get("state"))) {
      return false;
    }
    String query =
        approval != null
            ? "sys_id=" + approval.get("line")
            : "request=" + r.sysId() + "^state=" + ApprovalService.PENDING;
    return records
        .query(
            system,
            ApprovalService.LINE,
            EncodedQuery.parse(query + "^overdue_onISNOTEMPTY"),
            1,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .findAny()
        .isPresent();
  }

  private Item item(RecordContext system, RecordData r, RecordData approval) {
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
        (UUID) r.get("document"),
        overdue(system, r, approval));
  }
}
