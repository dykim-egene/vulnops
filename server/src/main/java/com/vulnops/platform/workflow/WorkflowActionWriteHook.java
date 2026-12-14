package com.vulnops.platform.workflow;

import com.vulnops.common.ApiException;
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
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 사용자 정의 액션의 저장 규칙 (P-13 §7.2, M8.4d-4a). 이름은 스텝 id와 같은 형식이다. 게시한 워크플로우가 부르는 액션은 지우거나 이름을 바꿀 수 없고,
 * 진행 중인 실행이 쓰는 액션도 지울 수 없다. 지우면 초안과 게시한 버전도 지운다 (버전 삭제는 Update Set에 캡처된다).
 */
@Component
class WorkflowActionWriteHook implements SchemaWriteHook {

  private final ObjectProvider<RecordService> records;

  WorkflowActionWriteHook(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return WorkflowService.ACTION.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      delete(e);
      return;
    }
    String name = (String) e.current().get("name");
    if (name != null && !WorkflowCompiler.ID.matcher(name).matches()) {
      throw RecordErrors.validation(
          List.of(new FieldError("name", Msg.of("server.workflow.invalid.id", name))));
    }
    if (e.previous() != null && !Objects.equals(e.previous().get("name"), name)) {
      inUse(e, (String) e.previous().get("name"));
    }
  }

  /** 게시한 워크플로우가 부르면 409 */
  private static void inUse(Event e, String name) {
    List<WorkflowActionService.Usage> used = WorkflowActionService.usedBy(e.jdbc(), name);
    if (!used.isEmpty()) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "WORKFLOW_ACTION_IN_USE",
          Msg.of(
              "server.workflow.actionInUse",
              used.stream()
                  .map(WorkflowActionService.Usage::name)
                  .collect(Collectors.joining(", "))));
    }
  }

  private void delete(Event e) {
    UUID id = e.previous().sysId();
    inUse(e, (String) e.previous().get("name"));
    RecordService rs = records.getObject();
    RecordContext system = RecordContext.system(e.ctx().tenant(), e.ctx().actor());
    List<RecordData> versions =
        rs.query(
                system,
                WorkflowService.ACTION_VERSION,
                EncodedQuery.parse("action=" + id),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows();
    if (!versions.isEmpty()
        && rs.count(
                system,
                WorkflowService.RUN,
                EncodedQuery.parse(
                    "action_versionIN"
                        + versions.stream()
                            .map(v -> v.sysId().toString())
                            .collect(Collectors.joining(","))
                        + "^"
                        + WorkflowRuns.ACTIVE_QUERY))
            > 0) {
      throw new ApiException(
          HttpStatus.CONFLICT, "WORKFLOW_IN_USE", Msg.of("server.workflow.actionRunning"));
    }
    for (RecordData d :
        rs.query(
                system,
                WorkflowService.ACTION_DRAFT,
                EncodedQuery.parse("action=" + id),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows()) {
      rs.delete(system, WorkflowService.ACTION_DRAFT, d.sysId(), null);
    }
    RecordContext capture = e.ctx().elevated();
    for (RecordData v : versions) {
      rs.delete(capture, WorkflowService.ACTION_VERSION, v.sysId(), null);
    }
  }
}
