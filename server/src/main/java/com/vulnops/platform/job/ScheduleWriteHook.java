package com.vulnops.platform.job;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.tenant.TenantKey;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 예약 작업 정의의 저장 검증. 커밋되면 실행기가 큐를 정의에 맞춘다. */
@Component
public class ScheduleWriteHook implements SchemaWriteHook, RecordCommitListener {

  static final int MAX_TIMEOUT_SECONDS = 300;

  private final ObjectProvider<JobWorker> worker;

  public ScheduleWriteHook(ObjectProvider<JobWorker> worker) {
    this.worker = worker;
  }

  @Override
  public boolean supports(String table) {
    return ScheduleService.TABLE.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData r = e.current();
    List<FieldError> errors = new ArrayList<>();
    Schedule.parse(r, ZoneOffset.UTC, errors);
    if (!(r.get("timeout_seconds") instanceof Number n)
        || n.intValue() < 1
        || n.intValue() > MAX_TIMEOUT_SECONDS) {
      errors.add(
          new FieldError("timeout_seconds", Msg.of("server.field.range", MAX_TIMEOUT_SECONDS)));
    }
    // 이관(system)은 막지 않는다: 사용자가 없으면 실행할 때 오류로 남긴다
    Object runAs = r.get("run_as");
    if (!e.ctx().system()
        && (e.previous() == null || !Objects.equals(e.previous().get("run_as"), runAs))
        && e.jdbc()
            .sql("SELECT 1 FROM \"sys_user\" WHERE \"user_name\" = ? AND \"active\"")
            .param(runAs)
            .query(Integer.class)
            .optional()
            .isEmpty()) {
      errors.add(new FieldError("run_as", Msg.of("server.schedule.runAs")));
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    worker.getObject().schedulesChanged(tenant);
  }
}
