package com.vulnops.platform.approval;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.approval.ApprovalRules.Outcome;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.security.acl.AclEngine;
import com.vulnops.platform.sla.WorkCalendars;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 결재 엔진 (P-23). 결재 문서를 만들고 결재선을 차수 순서대로 진행한다. 운영 테이블은 이 서비스만 플랫폼 권한으로 쓴다. 결정·회수·취소는 결재 문서 행을 잠가서 먼저
 * 저장된 것 하나만 반영한다. 결과는 같은 트랜잭션에서 받는 쪽({@link ApprovalListener})에 넘긴다.
 */
@Service
public class ApprovalService {

  public static final String TEMPLATE = "sys_approval_template";
  static final String TEMPLATE_LINE = "sys_approval_template_line";
  static final String REQUEST = "sys_approval_request";
  static final String LINE = "sys_approval_line";
  static final String APPROVAL = "sys_approval";

  static final String PENDING = "pending";
  static final String APPROVED = "approved";
  static final String REJECTED = "rejected";
  static final String WITHDRAWN = "withdrawn";
  static final String CANCELLED = "cancelled";

  /** 결재자별 요청 상태 */
  static final String REQUESTED = "requested";

  static final String NO_LONGER_REQUIRED = "no_longer_required";
  static final String REASSIGNED = "reassigned";
  static final String CC = "cc";

  /** 전결 승인 (§9): 뒤 차수를 건너뛰고 문서를 승인한 결정 */
  static final String FINAL_APPROVED = "final_approved";

  /** 결재선 칸 상태 */
  static final String WAITING = "waiting";

  static final String SKIPPED = "skipped";
  static final String NOTIFIED = "notified";
  static final String NO_APPROVERS = "no_approvers";

  /** 합의 반대 후 진행 (§11, 양식에서 "반대해도 진행") */
  static final String OPPOSED = "opposed";

  /** 결정 종류 */
  enum Decision {
    APPROVE,
    REJECT,
    FINAL
  }

  static final String KIND_APPROVE = "approve";
  static final String KIND_AGREE = "agree";
  static final String KIND_CC = "cc";

  public static final String SOURCE_MANUAL = "manual";
  public static final String SOURCE_API = "api";
  public static final String SOURCE_WORKFLOW = "workflow";

  private static final Pattern FIELD_VARIABLE = Pattern.compile("\\$\\{([a-z0-9_]+)}");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * 새 결재 요청
   *
   * @param chosen 요청할 때 고른 결재자 {차수: 사용자}
   * @param source {@code manual} / {@code api} / {@code workflow}
   * @param sourceRef 결과를 받을 쪽의 식별자
   */
  public record NewRequest(
      UUID template,
      String tableName,
      UUID document,
      Map<Integer, List<UUID>> chosen,
      String source,
      UUID sourceRef) {}

  private final TenantJdbc tenantJdbc;
  private final RecordService records;
  private final ApprovalApprovers approvers;
  private final List<ApprovalListener> listeners;
  private final ApprovalNotifier notifier;
  private final ApprovalDelegates delegates;
  private final WorkCalendars calendars;

  ApprovalService(
      TenantJdbc tenantJdbc,
      RecordService records,
      ApprovalApprovers approvers,
      List<ApprovalListener> listeners,
      ApprovalNotifier notifier,
      ApprovalDelegates delegates,
      WorkCalendars calendars) {
    this.tenantJdbc = tenantJdbc;
    this.records = records;
    this.approvers = approvers;
    this.listeners = listeners;
    this.notifier = notifier;
    this.delegates = delegates;
    this.calendars = calendars;
  }

  // ---------------------------------------------------------------- 요청

  /** 결재 문서를 만들고 첫 차수에 요청한다. 첫 결재 차수에 결재자가 없으면 거부한다. */
  public UUID request(RecordContext ctx, NewRequest in) {
    UUID requester = user(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordContext system = system(ctx);
          RecordData template =
              records
                  .get(system, TEMPLATE, in.template(), DisplayMode.FALSE)
                  .filter(t -> Boolean.TRUE.equals(t.get("active")))
                  .orElseThrow(() -> bad("APPROVAL_TEMPLATE", "server.approval.template"));
          String source = in.source() == null ? SOURCE_MANUAL : in.source();
          if (!SOURCE_WORKFLOW.equals(source) && !Boolean.TRUE.equals(template.get("manual"))) {
            throw bad("APPROVAL_NOT_MANUAL", "server.approval.notManual");
          }
          TableMeta table = records.table(ctx, in.tableName());
          String templateTable = (String) template.get("table_name");
          if (!table.hierarchy().contains(templateTable) || in.document() == null) {
            throw RecordErrors.badRequest(
                "APPROVAL_TABLE", Msg.of("server.approval.table", templateTable));
          }
          // 요청자는 대상 레코드를 읽을 수 있어야 한다 (없거나 못 읽으면 404)
          RecordData record =
              records
                  .get(ctx, table.name(), in.document(), DisplayMode.ALL)
                  .orElseThrow(RecordErrors::recordNotFound);
          long open =
              records.count(
                  system,
                  REQUEST,
                  EncodedQuery.parse(
                      "template="
                          + in.template()
                          + "^document="
                          + in.document()
                          + "^state=pending"));
          if (open > 0) {
            throw new ApiException(
                HttpStatus.CONFLICT, "APPROVAL_PENDING", Msg.of("server.approval.pending"));
          }
          List<RecordData> lines = templateLines(system, in.template());
          if (lines.isEmpty()) {
            throw bad("APPROVAL_NO_LINES", "server.approval.noLines");
          }
          Map<Integer, List<UUID>> chosen = in.chosen() == null ? Map.of() : in.chosen();
          for (RecordData l : lines) {
            int order = (Integer) l.get("order");
            boolean choose = ApprovalApprovers.REQUESTER.equals(l.get("approver_type"));
            List<UUID> picked = chosen.get(order);
            if (choose && (picked == null || picked.isEmpty())) {
              throw RecordErrors.badRequest(
                  "APPROVAL_CHOOSE", Msg.of("server.approval.choose", order));
            }
          }
          for (Integer order : chosen.keySet()) {
            boolean ok =
                lines.stream()
                    .anyMatch(l ->
                        order.equals(l.get("order"))
                            && ApprovalApprovers.REQUESTER.equals(l.get("approver_type")));
            if (!ok) {
              throw RecordErrors.badRequest(
                  "APPROVAL_CHOOSE", Msg.of("server.approval.notChoosable", order));
            }
          }
          List<String> fields = ApprovalApprovers.names((String) template.get("fields"));
          Map<String, Object> snapshot = new LinkedHashMap<>();
          for (String f : fields) {
            Map<String, Object> pair = new HashMap<>();
            Object value = record.get(f);
            pair.put("value", value == null ? null : String.valueOf(value));
            pair.put(
                "display_value",
                record
                    .displayValue(f)
                    .orElse(pair.get("value") == null ? null : String.valueOf(value)));
            snapshot.put(f, pair);
          }
          Map<String, Object> values = new HashMap<>();
          values.put("template", in.template());
          values.put("table_name", table.name());
          values.put("document", in.document());
          values.put("subject", subject(template, table, record));
          values.put("requested_by", requester);
          values.put("state", PENDING);
          values.put("source", source);
          values.put("source_ref", in.sourceRef());
          values.put("snapshot", snapshot);
          values.put("fields", String.join(",", fields));
          values.put("chosen", chosen);
          RecordData request = records.insert(system, REQUEST, values);
          for (RecordData l : lines) {
            Map<String, Object> line = new HashMap<>();
            line.put("request", request.sysId());
            for (String k :
                List.of(
                    "order",
                    "kind",
                    "approver_type",
                    "approvers",
                    "rule",
                    "rule_value",
                    "reject_rule",
                    "due_hours",
                    "calendar",
                    "allow_final",
                    "agree_continue")) {
              line.put(k, l.get(k));
            }
            line.put("state", WAITING);
            records.insert(system, LINE, line);
          }
          advance(ctx, jdbc, request.sysId(), 0, true);
          return request.sysId();
        });
  }

  // ---------------------------------------------------------------- 결정

  /** 승인·반려. 결재자 본인만, Impersonate 중이 아닐 때, 대상 레코드를 읽을 수 있을 때 결정한다. */
  public void decide(RecordContext ctx, UUID approval, boolean approve, String comments) {
    decide(ctx, approval, approve ? Decision.APPROVE : Decision.REJECT, comments);
  }

  /**
   * 결재자나 지금 위임받은 대결자가 결정한다 (§5·§9·§10·§11). 반려·반대는 의견이 필수다. 전결은 양식에서 허용한 결재 칸에서만 된다. 합의 칸의 반대는 양식이
   * "반대해도 진행"이면 다음 차수로 가고 아니면 문서를 반려한다.
   */
  public void decide(RecordContext ctx, UUID approval, Decision decisionKind, String comments) {
    boolean approve = decisionKind != Decision.REJECT;
    UUID me = user(ctx);
    if (ctx.impersonatorName() != null) {
      throw forbidden("APPROVAL_IMPERSONATING", "server.approval.impersonating");
    }
    if (!approve && (comments == null || comments.isBlank())) {
      throw bad("APPROVAL_COMMENT", "server.approval.comment");
    }
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordContext system = system(ctx);
          RecordData row =
              records
                  .get(system, APPROVAL, approval, DisplayMode.FALSE)
                  .orElseThrow(RecordErrors::recordNotFound);
          // 같은 문서의 결정·회수·취소는 차례로 (먼저 저장된 것만 반영)
          RecordData request = lock(jdbc, system, (UUID) row.get("request"));
          row = records.get(system, APPROVAL, approval, DisplayMode.FALSE).orElseThrow();
          UUID approver = (UUID) row.get("approver");
          // 대결: 결정하는 지금 위임 기간 안이어야 한다 (한 단계만)
          if (!me.equals(approver) && !delegates.canActFor(system, me, approver, now())) {
            throw RecordErrors.forbidden();
          }
          if (me.equals(request.get("requested_by"))) {
            throw forbidden("APPROVAL_OWN", "server.approval.own");
          }
          if (!REQUESTED.equals(row.get("state")) || !PENDING.equals(request.get("state"))) {
            throw new ApiException(
                HttpStatus.CONFLICT, "APPROVAL_DECIDED", Msg.of("server.approval.decided"));
          }
          String table = (String) request.get("table_name");
          UUID document = (UUID) request.get("document");
          if (records.get(ctx, table, document, DisplayMode.FALSE).isEmpty()) {
            throw forbidden("APPROVAL_NO_ACCESS", "server.approval.noAccess");
          }
          RecordData line =
              records.get(system, LINE, (UUID) row.get("line"), DisplayMode.FALSE).orElseThrow();
          if (decisionKind == Decision.FINAL
              && !(KIND_APPROVE.equals(line.get("kind"))
                  && Boolean.TRUE.equals(line.get("allow_final")))) {
            throw bad("APPROVAL_FINAL", "server.approval.finalNotAllowed");
          }
          Map<String, Object> decision = new HashMap<>();
          decision.put(
              "state",
              switch (decisionKind) {
                case APPROVE -> APPROVED;
                case REJECT -> REJECTED;
                case FINAL -> FINAL_APPROVED;
              });
          decision.put("comments", comments == null || comments.isBlank() ? null : comments);
          decision.put("decided_on", now());
          decision.put("decided_by", me);
          records.update(system, APPROVAL, approval, decision, null, false);

          if (decisionKind == Decision.FINAL) {
            // 전결: 이 칸을 승인으로 닫고 뒤 결재·합의 칸은 건너뛴다 (참조 칸은 그대로 알린다)
            closeLine(system, line, APPROVED, NO_LONGER_REQUIRED);
            advance(ctx, jdbc, request.sysId(), (Integer) line.get("order"), false, true);
            return null;
          }
          List<RecordData> votes = approvalsOf(system, "line=" + line.sysId());
          int total = 0;
          int approved = 0;
          int rejected = 0;
          for (RecordData v : votes) {
            String s = (String) v.get("state");
            if (REASSIGNED.equals(s) || CC.equals(s)) {
              continue;
            }
            total++;
            approved += APPROVED.equals(s) ? 1 : 0;
            rejected += REJECTED.equals(s) ? 1 : 0;
          }
          Outcome outcome =
              ApprovalRules.evaluate(
                  (String) line.get("rule"),
                  (Integer) line.get("rule_value"),
                  (String) line.get("reject_rule"),
                  total,
                  approved,
                  rejected);
          if (outcome == Outcome.PENDING) {
            return null;
          }
          boolean opposedContinue =
              outcome == Outcome.REJECTED
                  && KIND_AGREE.equals(line.get("kind"))
                  && Boolean.TRUE.equals(line.get("agree_continue"));
          closeLine(
              system,
              line,
              outcome == Outcome.APPROVED ? APPROVED : opposedContinue ? OPPOSED : REJECTED,
              NO_LONGER_REQUIRED);
          if (outcome == Outcome.REJECTED && !opposedContinue) {
            finish(ctx, request.sysId(), REJECTED, me, comments);
          } else {
            advance(ctx, jdbc, request.sysId(), (Integer) line.get("order"), false);
          }
          return null;
        });
  }

  /** 요청자가 진행 중인 결재를 회수한다 */
  public void withdraw(RecordContext ctx, UUID request) {
    UUID me = user(ctx);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordData row = lock(jdbc, system(ctx), request);
          if (!me.equals(row.get("requested_by"))) {
            throw RecordErrors.forbidden();
          }
          requirePending(row);
          finish(ctx, request, WITHDRAWN, null, null);
          return null;
        });
  }

  /**
   * 진행 중인 결재를 취소한다 (워크플로우 취소, 대상 레코드 삭제, admin). 호출하는 쪽이 권한을 확인한다.
   *
   * @param notifySource 결과를 받는 쪽에 알릴지 (받는 쪽이 스스로 취소할 때는 false)
   */
  public void cancel(RecordContext ctx, UUID request, boolean notifySource) {
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordData row = lock(jdbc, system(ctx), request);
          requirePending(row);
          finish(ctx, request, CANCELLED, null, null, notifySource);
          return null;
        });
  }

  /** admin: 진행 중인 요청의 결재자를 바꾼다. 기존 요청은 {@code reassigned}로 남는다 */
  public UUID reassign(RecordContext ctx, UUID approval, UUID newApprover) {
    requireAdmin(ctx);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordContext system = system(ctx);
          RecordData row =
              records
                  .get(system, APPROVAL, approval, DisplayMode.FALSE)
                  .orElseThrow(RecordErrors::recordNotFound);
          RecordData request = lock(jdbc, system, (UUID) row.get("request"));
          row = records.get(system, APPROVAL, approval, DisplayMode.FALSE).orElseThrow();
          requirePending(request);
          if (!REQUESTED.equals(row.get("state"))) {
            throw new ApiException(
                HttpStatus.CONFLICT, "APPROVAL_DECIDED", Msg.of("server.approval.decided"));
          }
          checkNewApprover(jdbc, ctx, request, (UUID) row.get("line"), newApprover);
          records.update(system, APPROVAL, approval, Map.of("state", REASSIGNED), null, false);
          notifier.send(
              ctx,
              ApprovalNotifier.REQUESTED,
              withDisplay(system, request.sysId()),
              List.of(newApprover),
              null,
              null);
          return records
              .insert(
                  system,
                  APPROVAL,
                  Map.of(
                      "request",
                      request.sysId(),
                      "line",
                      row.get("line"),
                      "approver",
                      newApprover,
                      "state",
                      REQUESTED))
              .sysId();
        });
  }

  /** admin: 결재자가 없어 멈춘 차수에 결재자를 넣는다 */
  public void assignStalled(RecordContext ctx, UUID line, List<UUID> users) {
    requireAdmin(ctx);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          RecordContext system = system(ctx);
          RecordData l =
              records
                  .get(system, LINE, line, DisplayMode.FALSE)
                  .orElseThrow(RecordErrors::recordNotFound);
          RecordData request = lock(jdbc, system, (UUID) l.get("request"));
          requirePending(request);
          if (!NO_APPROVERS.equals(l.get("state")) || users == null || users.isEmpty()) {
            throw new ApiException(
                HttpStatus.CONFLICT, "APPROVAL_NOT_STALLED", Msg.of("server.approval.notStalled"));
          }
          for (UUID u : new java.util.LinkedHashSet<>(users)) {
            checkNewApprover(jdbc, ctx, request, line, u);
            records.insert(
                system,
                APPROVAL,
                Map.of(
                    "request", request.sysId(), "line", line, "approver", u, "state", REQUESTED));
          }
          records.update(
              system, LINE, line, Map.of("state", PENDING, "started_on", now()), null, false);
          notifier.send(
              ctx,
              ApprovalNotifier.REQUESTED,
              withDisplay(system, request.sysId()),
              users,
              (Integer) l.get("order"),
              null);
          return null;
        });
  }

  // ---------------------------------------------------------------- 진행

  /**
   * {@code afterOrder} 다음 차수부터 결재자를 정해 요청한다. 참조 칸은 알리기만 하고 지나간다. 결재자가 요청자뿐이라 비면 건너뛰고, 그 밖의 이유로 비면 첫
   * 요청은 거부하고 진행 중에는 멈춘다(admin이 결재자를 넣는다). 남은 칸이 없으면 승인으로 끝낸다.
   */
  private void advance(
      RecordContext ctx, JdbcClient jdbc, UUID request, int afterOrder, boolean creating) {
    advance(ctx, jdbc, request, afterOrder, creating, false);
  }

  /**
   * {@code afterOrder} 뒤의 첫 결재·합의 칸을 시작한다. 남은 칸이 없으면 문서를 승인한다.
   *
   * @param finalApproved 전결 뒤: 결재·합의 칸은 건너뛰고 참조 칸만 알린 뒤 승인한다
   */
  private void advance(
      RecordContext ctx,
      JdbcClient jdbc,
      UUID request,
      int afterOrder,
      boolean creating,
      boolean finalApproved) {
    RecordContext system = system(ctx);
    RecordData req = withDisplay(system, request);
    UUID requester = (UUID) req.get("requested_by");
    String tableName = (String) req.get("table_name");
    UUID document = (UUID) req.get("document");
    TableMeta table = records.table(system, tableName);
    RecordData record = records.get(system, tableName, document, DisplayMode.FALSE).orElse(null);
    Map<Integer, List<UUID>> chosen = chosen((String) req.get("chosen"));
    boolean approverStarted = afterOrder > 0;
    for (RecordData line : linesOf(system, request)) {
      int order = (Integer) line.get("order");
      if (order <= afterOrder || !WAITING.equals(line.get("state"))) {
        continue;
      }
      if (finalApproved && !KIND_CC.equals(line.get("kind"))) {
        records.update(
            system, LINE, line.sysId(), Map.of("state", SKIPPED, "decided_on", now()), null, false);
        continue;
      }
      var found =
          record == null
              ? java.util.Set.<UUID>of()
              : approvers.resolve(
                  jdbc,
                  (String) line.get("approver_type"),
                  (String) line.get("approvers"),
                  table,
                  record,
                  chosen.get(order));
      boolean onlyRequester = found.size() == 1 && found.contains(requester);
      List<UUID> users = new ArrayList<>(found);
      users.remove(requester);
      users = approvers.readable(jdbc, ctx.tenant(), users, tableName, document);
      if (KIND_CC.equals(line.get("kind"))) {
        for (UUID u : users) {
          records.insert(
              system,
              APPROVAL,
              Map.of("request", request, "line", line.sysId(), "approver", u, "state", CC));
        }
        records.update(
            system,
            LINE,
            line.sysId(),
            Map.of("state", NOTIFIED, "started_on", now()),
            null,
            false);
        notifier.send(ctx, ApprovalNotifier.CC, req, users, order, null);
        continue;
      }
      if (users.isEmpty()) {
        if (onlyRequester) {
          records.update(system, LINE, line.sysId(), Map.of("state", SKIPPED), null, false);
          continue;
        }
        if (creating && !approverStarted) {
          throw RecordErrors.badRequest(
              "APPROVAL_NO_APPROVERS", Msg.of("server.approval.noApprovers", order));
        }
        records.update(
            system,
            LINE,
            line.sysId(),
            Map.of("state", NO_APPROVERS, "started_on", now()),
            null,
            false);
        records.update(system, REQUEST, request, Map.of("current_order", order), null, false);
        // 결재자를 넣을 수 있는 admin에게 알린다
        notifier.send(
            ctx,
            ApprovalNotifier.NO_APPROVERS,
            req,
            approvers.resolve(jdbc, ApprovalApprovers.ROLE, AclEngine.ADMIN, table, record, null),
            order,
            null);
        return;
      }
      approverStarted = true;
      for (UUID u : users) {
        records.insert(
            system,
            APPROVAL,
            Map.of("request", request, "line", line.sysId(), "approver", u, "state", REQUESTED));
      }
      Map<String, Object> start = new HashMap<>();
      start.put("state", PENDING);
      start.put("started_on", now());
      Integer hours = (Integer) line.get("due_hours");
      if (hours != null && hours > 0) {
        start.put(
            "due_on",
            calendars.after(
                ctx.tenant(),
                (UUID) line.get("calendar"),
                now(),
                Duration.ofHours(hours),
                "Approval " + req.get("number")));
      }
      records.update(system, LINE, line.sysId(), start, null, false);
      records.update(system, REQUEST, request, Map.of("current_order", order), null, false);
      // 지금 위임받은 대결자에게도 알린다 (레코드를 읽을 수 있는 사람만)
      List<UUID> notify = new ArrayList<>(users);
      List<UUID> acting = new ArrayList<>(delegates.delegatesOf(system, users, now()));
      acting.remove(requester);
      notify.addAll(approvers.readable(jdbc, ctx.tenant(), acting, tableName, document));
      notifier.send(ctx, ApprovalNotifier.REQUESTED, req, notify, order, null);
      return;
    }
    finish(ctx, request, APPROVED, lastApprover(system, request), lastComments(system, request));
  }

  private void finish(
      RecordContext ctx, UUID request, String state, UUID lastApprover, String comments) {
    finish(ctx, request, state, lastApprover, comments, true);
  }

  /** 문서를 끝내고 남은 요청을 닫은 뒤 받는 쪽에 결과를 넘긴다 */
  private void finish(
      RecordContext ctx,
      UUID request,
      String state,
      UUID lastApprover,
      String comments,
      boolean notifySource) {
    RecordContext system = system(ctx);
    // 회수 알림은 아직 결정하지 않은 결재자에게 간다 (닫기 전에 모은다)
    List<UUID> open =
        approvalsOf(system, "request=" + request + "^state=" + REQUESTED).stream()
            .map(a -> (UUID) a.get("approver"))
            .toList();
    for (RecordData line : linesOf(system, request)) {
      Object s = line.get("state");
      if (WAITING.equals(s) || PENDING.equals(s) || NO_APPROVERS.equals(s)) {
        closeLine(system, line, CANCELLED, CANCELLED);
      }
    }
    Map<String, Object> done = new HashMap<>();
    done.put("state", state);
    done.put("decided_on", now());
    records.update(system, REQUEST, request, done, null, false);
    RecordData req = withDisplay(system, request);
    switch (state) {
      case APPROVED, REJECTED ->
          notifier.send(
              ctx,
              APPROVED.equals(state) ? ApprovalNotifier.APPROVED : ApprovalNotifier.REJECTED,
              req,
              List.of((UUID) req.get("requested_by")),
              null,
              comments);
      case WITHDRAWN -> notifier.send(ctx, ApprovalNotifier.WITHDRAWN, req, open, null, null);
      default -> {}
    }
    if (!notifySource) {
      return;
    }
    ApprovalResult result =
        new ApprovalResult(
            request,
            (String) req.get("number"),
            state,
            (String) req.get("table_name"),
            (UUID) req.get("document"),
            (UUID) req.get("source_ref"),
            lastApprover,
            comments);
    String source = (String) req.get("source");
    for (ApprovalListener l : listeners) {
      if (Objects.equals(l.source(), source)) {
        l.onResult(ctx, result);
      }
    }
  }

  /** 칸을 닫고 아직 결정하지 않은 요청을 {@code openState}로 바꾼다 */
  private void closeLine(RecordContext system, RecordData line, String state, String openState) {
    for (RecordData a : approvalsOf(system, "line=" + line.sysId() + "^state=" + REQUESTED)) {
      records.update(system, APPROVAL, a.sysId(), Map.of("state", openState), null, false);
    }
    records.update(
        system, LINE, line.sysId(), Map.of("state", state, "decided_on", now()), null, false);
  }

  // ---------------------------------------------------------------- 조회 도우미

  /** 알림에 요청자 이름을 넣기 위해 표시 값까지 읽는다 */
  private RecordData withDisplay(RecordContext system, UUID request) {
    return records.get(system, REQUEST, request, DisplayMode.ALL).orElseThrow();
  }

  List<RecordData> linesOf(RecordContext system, UUID request) {
    return records
        .query(
            system,
            LINE,
            EncodedQuery.parse("request=" + request + "^ORDERBYorder"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  List<RecordData> approvalsOf(RecordContext system, String query) {
    return records
        .query(
            system,
            APPROVAL,
            EncodedQuery.parse(query + "^ORDERBYsys_created_on^ORDERBYsys_id"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  /**
   * 이 테이블(상위 테이블 포함)에 쓸 수 있는 켜진 양식
   *
   * @param manualOnly 워크플로우 없이 요청할 수 있는 양식만
   */
  List<RecordData> templatesFor(RecordContext system, TableMeta table, boolean manualOnly) {
    return records
        .query(
            system,
            TEMPLATE,
            EncodedQuery.parse(
                "active=true"
                    + (manualOnly ? "^manual=true" : "")
                    + "^table_nameIN"
                    + String.join(",", table.hierarchy())
                    + "^ORDERBYname"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  List<RecordData> templateLinesOf(RecordContext system, UUID template) {
    return templateLines(system, template);
  }

  /** 대상 레코드의 결재 문서 (최근 것부터) */
  List<RecordData> requestsOf(RecordContext system, String tableName, UUID document) {
    return records
        .query(
            system,
            REQUEST,
            EncodedQuery.parse(
                "table_name=" + tableName + "^document=" + document + "^ORDERBYDESCsys_created_on"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.ALL)
        .rows();
  }

  /** 업무 폼에 결재 탭을 보일지: 이 테이블에 양식이 있거나 이 레코드에 결재 문서가 있을 때 */
  public boolean showTab(RecordContext ctx, TableMeta table, UUID document) {
    RecordContext system = RecordContext.system(ctx.tenant());
    return !templatesFor(system, table, false).isEmpty()
        || records.count(
                system,
                REQUEST,
                EncodedQuery.parse("table_name=" + table.name() + "^document=" + document))
            > 0;
  }

  private List<RecordData> templateLines(RecordContext system, UUID template) {
    return records
        .query(
            system,
            TEMPLATE_LINE,
            EncodedQuery.parse("template=" + template + "^ORDERBYorder"),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  private UUID lastApprover(RecordContext system, UUID request) {
    RecordData last = lastDecision(system, request);
    return last == null ? null : (UUID) last.get("decided_by");
  }

  private String lastComments(RecordContext system, UUID request) {
    RecordData last = lastDecision(system, request);
    return last == null ? null : (String) last.get("comments");
  }

  private RecordData lastDecision(RecordContext system, UUID request) {
    return records
        .query(
            system,
            APPROVAL,
            EncodedQuery.parse(
                "request="
                    + request
                    + "^stateINapproved,rejected,final_approved^ORDERBYDESCdecided_on"),
            1,
            0,
            DisplayMode.FALSE)
        .rows()
        .stream()
        .findFirst()
        .orElse(null);
  }

  private static Map<Integer, List<UUID>> chosen(String json) {
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    Map<String, List<UUID>> raw = JSON.readValue(json, new TypeReference<>() {});
    Map<Integer, List<UUID>> out = new HashMap<>();
    raw.forEach((k, v) -> out.put(Integer.valueOf(k), v));
    return out;
  }

  /** 제목: 양식의 제목에 필드 표시 값을 넣는다. 비었으면 양식 이름과 레코드 표시 값 */
  private static String subject(RecordData template, TableMeta table, RecordData record) {
    String format = (String) template.get("subject");
    String text;
    if (format == null || format.isBlank()) {
      String display =
          table
              .displayField()
              .map(f ->
                  record.displayValue(f.element()).orElse(String.valueOf(record.get(f.element()))))
              .orElse("");
      text = template.get("name") + (display.isEmpty() ? "" : " - " + display);
    } else {
      Matcher m = FIELD_VARIABLE.matcher(format);
      StringBuilder out = new StringBuilder();
      while (m.find()) {
        String f = m.group(1);
        Object value = record.get(f);
        String shown = record.displayValue(f).orElse(value == null ? "" : String.valueOf(value));
        m.appendReplacement(out, Matcher.quoteReplacement(shown));
      }
      m.appendTail(out);
      text = out.toString();
    }
    return text.length() > 500 ? text.substring(0, 500) : text;
  }

  private void checkNewApprover(
      JdbcClient jdbc, RecordContext ctx, RecordData request, UUID line, UUID user) {
    if (user == null || user.equals(request.get("requested_by"))) {
      throw bad("APPROVAL_APPROVER", "server.approval.approver");
    }
    List<UUID> ok =
        approvers.readable(
            jdbc,
            ctx.tenant(),
            List.of(user),
            (String) request.get("table_name"),
            (UUID) request.get("document"));
    boolean already =
        !approvalsOf(system(ctx), "line=" + line + "^approver=" + user + "^state=" + REQUESTED)
            .isEmpty();
    if (ok.isEmpty() || already) {
      throw bad("APPROVAL_APPROVER", "server.approval.approver");
    }
  }

  /** 결재 문서 행을 잠그고 다시 읽는다 */
  private RecordData lock(JdbcClient jdbc, RecordContext system, UUID request) {
    jdbc.sql("SELECT 1 FROM \"sys_approval_request\" WHERE \"sys_id\" = ? FOR UPDATE")
        .param(request)
        .query(Integer.class)
        .optional()
        .orElseThrow(RecordErrors::recordNotFound);
    return records.get(system, REQUEST, request, DisplayMode.FALSE).orElseThrow();
  }

  /** 결재 문서 행을 잠근다 (기한 작업이 결정과 겹치지 않게) */
  RecordData lockRequest(JdbcClient jdbc, RecordContext system, UUID request) {
    return lock(jdbc, system, request);
  }

  private static void requirePending(RecordData request) {
    if (!PENDING.equals(request.get("state"))) {
      throw new ApiException(
          HttpStatus.CONFLICT, "APPROVAL_CLOSED", Msg.of("server.approval.closed"));
    }
  }

  static void requireAdmin(RecordContext ctx) {
    if (ctx.system() || !ctx.hasRole(AclEngine.ADMIN)) {
      throw RecordErrors.forbidden();
    }
  }

  /** 사용자 레코드가 있는 사람만 (시스템·연계 호출 제외) */
  static UUID user(RecordContext ctx) {
    if (ctx.userSysId() == null) {
      throw RecordErrors.forbidden();
    }
    return ctx.userSysId();
  }

  /** 엔진의 쓰기: 플랫폼 권한, 작성자는 요청한 사람 */
  static RecordContext system(RecordContext ctx) {
    return RecordContext.system(ctx.tenant(), ctx.actor());
  }

  private static OffsetDateTime now() {
    return OffsetDateTime.now(ZoneOffset.UTC);
  }

  private static ApiException bad(String code, String key) {
    return RecordErrors.badRequest(code, Msg.of(key));
  }

  private static ApiException forbidden(String code, String key) {
    return new ApiException(HttpStatus.FORBIDDEN, code, Msg.of(key));
  }
}
