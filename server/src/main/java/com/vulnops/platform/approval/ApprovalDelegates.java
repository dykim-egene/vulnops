package com.vulnops.platform.approval;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.security.acl.AclEngine;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 결재 위임 (P-23 §10). 사용자가 기간을 정해 결재를 대신할 사람을 둔다. 결정 시점이 위임 기간 안이면 대결자가 원결재자의 요청을 결재할 수 있다. 위임은 한
 * 단계만이다: 대결자가 다시 위임해도 원결재자의 요청은 넘어가지 않는다.
 *
 * <p>저장 규칙 (ACL은 "본인 것만"을 판단하고 이 훅은 BR로 끌 수 없는 고정 규칙을 강제한다): admin이 아니면 {@code user}는 본인만, 자기 자신에게
 * 위임 불가, 끝은 시작보다 뒤.
 */
@Component
class ApprovalDelegates implements SchemaWriteHook {

  static final String TABLE = "sys_approval_delegate";

  private final ObjectProvider<RecordService> records;

  ApprovalDelegates(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  // ---------------------------------------------------------------- 조회

  /** 지금 {@code delegate}에게 결재를 맡긴 사용자 */
  Set<UUID> delegatorsOf(RecordContext system, UUID delegate, OffsetDateTime now) {
    return active(system, "delegate=" + delegate, now).stream()
        .map(r -> (UUID) r.get("user"))
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  /** 지금 {@code users}의 결재를 대신할 수 있는 사람 (원결재자 본인 제외) */
  Set<UUID> delegatesOf(RecordContext system, Collection<UUID> users, OffsetDateTime now) {
    if (users.isEmpty()) {
      return Set.of();
    }
    List<String> ids = users.stream().map(UUID::toString).toList();
    Set<UUID> out = new LinkedHashSet<>();
    for (RecordData r : active(system, "userIN" + String.join(",", ids), now)) {
      UUID d = (UUID) r.get("delegate");
      if (!users.contains(d)) {
        out.add(d);
      }
    }
    return out;
  }

  /** {@code delegate}가 지금 {@code user}를 대신해 결재할 수 있는지 */
  boolean canActFor(RecordContext system, UUID delegate, UUID user, OffsetDateTime now) {
    return !active(system, "user=" + user + "^delegate=" + delegate, now).isEmpty();
  }

  /** 끝나지 않은 위임을 읽고 기간 안인 것만 남긴다 (한 사람의 위임은 몇 건뿐이다) */
  private List<RecordData> active(RecordContext system, String query, OffsetDateTime now) {
    List<RecordData> out = new ArrayList<>();
    for (RecordData r :
        records
            .getObject()
            .query(
                system,
                TABLE,
                EncodedQuery.parse(query),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows()) {
      OffsetDateTime starts = (OffsetDateTime) r.get("starts");
      OffsetDateTime ends = (OffsetDateTime) r.get("ends");
      if (starts != null && ends != null && !now.isBefore(starts) && now.isBefore(ends)) {
        out.add(r);
      }
    }
    return out;
  }

  // ---------------------------------------------------------------- 저장 규칙

  @Override
  public boolean supports(String table) {
    return TABLE.equals(table);
  }

  @Override
  public void beforeValidate(Event e) {
    RecordContext ctx = e.ctx();
    // 비워 두면 본인 위임
    if (e.operation() == Operation.CREATE
        && !ctx.system()
        && ctx.userSysId() != null
        && e.current().get("user") == null) {
      e.current().put("user", ctx.userSysId());
    }
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordContext ctx = e.ctx();
    RecordData cur = e.current();
    boolean admin = ctx.system() || ctx.hasRole(AclEngine.ADMIN);
    if (!admin) {
      // 본인 것만 만들고, 다른 사람 것으로 바꿀 수 없다
      if (ctx.userSysId() == null || !ctx.userSysId().equals(cur.get("user"))) {
        throw RecordErrors.forbidden();
      }
      if (e.operation() == Operation.WRITE
          && !Objects.equals(e.previous().get("user"), cur.get("user"))) {
        throw RecordErrors.forbidden();
      }
    }
    List<FieldError> errors = new ArrayList<>();
    if (cur.get("delegate") != null && Objects.equals(cur.get("delegate"), cur.get("user"))) {
      errors.add(new FieldError("delegate", Msg.of("server.approval.delegateSelf")));
    }
    OffsetDateTime starts = (OffsetDateTime) cur.get("starts");
    OffsetDateTime ends = (OffsetDateTime) cur.get("ends");
    if (starts != null && ends != null && !ends.isAfter(starts)) {
      errors.add(new FieldError("ends", Msg.of("server.approval.delegateEnds")));
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }
}
