package com.vulnops.platform.approval;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordValidator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 결재 중인 레코드 (P-23 §5). 결재 문서에 보인 필드는 결재가 끝날 때까지 누구도 바꿀 수 없다 (409). 레코드를 지우면 진행 중인 결재를 취소한다. */
@Component
class ApprovalLockHook implements SchemaWriteHook {

  private final ObjectProvider<ApprovalService> service;

  ApprovalLockHook(ObjectProvider<ApprovalService> service) {
    this.service = service;
  }

  @Override
  public boolean supports(String table) {
    return !table.startsWith("sys_approval");
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() != Operation.WRITE || e.previous() == null || e.current() == null) {
      return;
    }
    List<String> locked = new ArrayList<>();
    for (String fields : pending(e, e.previous().sysId()).stream().map(p -> p.fields).toList()) {
      for (String f : ApprovalApprovers.names(fields)) {
        if (!locked.contains(f) && changed(e.previous(), e.current(), f)) {
          locked.add(f);
        }
      }
    }
    if (!locked.isEmpty()) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "APPROVAL_LOCKED",
          Msg.of("server.approval.locked"),
          locked.stream()
              .map(f -> new FieldError(f, Msg.of("server.approval.lockedField")))
              .toList());
    }
  }

  @Override
  public void afterSave(Event e) {
    if (e.operation() != Operation.DELETE || e.previous() == null) {
      return;
    }
    RecordContext ctx = RecordContext.system(e.ctx().tenant(), e.ctx().actor());
    for (Pending p : pending(e, e.previous().sysId())) {
      service.getObject().cancel(ctx, p.sysId, true);
    }
  }

  private record Pending(UUID sysId, String fields) {}

  private static List<Pending> pending(Event e, UUID document) {
    return e.jdbc()
        .sql(
            """
            SELECT "sys_id", "fields" FROM "sys_approval_request"
             WHERE "document" = ? AND "state" = 'pending'
            """)
        .param(document)
        .query((rs, i) -> new Pending(rs.getObject("sys_id", UUID.class), rs.getString("fields")))
        .list();
  }

  private static boolean changed(RecordData before, RecordData after, String field) {
    return after.has(field) && RecordValidator.differs(before.get(field), after.get(field));
  }
}
