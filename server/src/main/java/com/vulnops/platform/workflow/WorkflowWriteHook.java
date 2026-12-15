package com.vulnops.platform.workflow;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.security.role.RoleResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 워크플로우 정의의 저장 규칙 (P-13 §13·§14.1). 실행 사용자로 admin Role을 가진 사용자를 지정할 수 없다. 진행 중인 실행이 있으면 지울 수 없고,
 * 지우면 초안과 게시한 버전도 지운다 (버전 삭제는 Update Set에 캡처된다).
 */
@Component
class WorkflowWriteHook implements SchemaWriteHook {

  private final DictionaryService dictionary;
  private final RoleResolver roles;
  private final ObjectProvider<RecordService> records;

  WorkflowWriteHook(
      DictionaryService dictionary, RoleResolver roles, ObjectProvider<RecordService> records) {
    this.dictionary = dictionary;
    this.roles = roles;
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return WorkflowService.WORKFLOW.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      delete(e);
      return;
    }
    RecordData r = e.current();
    List<FieldError> errors = new ArrayList<>();
    String table = (String) r.get("table_name");
    if (table != null && dictionary.table(e.ctx().tenant(), table).isEmpty()) {
      errors.add(new FieldError("table_name", Msg.of("server.workflow.invalid.table", table)));
    }
    UUID runAs = (UUID) r.get("run_as");
    boolean changed = e.previous() == null || !Objects.equals(e.previous().get("run_as"), runAs);
    if (runAs != null && changed) {
      Set<String> granted = roles.effectiveRoles(e.jdbc(), runAs, Set.of());
      if (granted.contains(WorkflowService.ADMIN)) {
        errors.add(new FieldError("run_as", Msg.of("server.workflow.runAsAdmin")));
      }
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private void delete(Event e) {
    UUID id = e.previous().sysId();
    RecordService rs = records.getObject();
    RecordContext system = RecordContext.system(e.ctx().tenant(), e.ctx().actor());
    if (rs.count(
            system,
            WorkflowService.RUN,
            EncodedQuery.parse("workflow=" + id + "^" + WorkflowRuns.ACTIVE_QUERY))
        > 0) {
      throw new ApiException(
          HttpStatus.CONFLICT, "WORKFLOW_IN_USE", Msg.of("server.workflow.inUse"));
    }
    RecordContext capture = e.ctx().elevated();
    for (String table :
        List.of(WorkflowService.DRAFT, WorkflowService.VERSION, WorkflowService.TEST)) {
      for (RecordData r :
          rs.query(
                  system,
                  table,
                  EncodedQuery.parse("workflow=" + id),
                  RecordService.MAX_LIMIT,
                  0,
                  DisplayMode.FALSE)
              .rows()) {
        // 게시본·시험은 메타데이터라 Update Set에 삭제를 남긴다
        rs.delete(WorkflowService.DRAFT.equals(table) ? system : capture, table, r.sysId(), null);
      }
    }
  }
}
