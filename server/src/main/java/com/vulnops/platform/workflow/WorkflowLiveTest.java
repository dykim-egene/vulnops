package com.vulnops.platform.workflow;

import com.vulnops.common.ApiException;
import com.vulnops.common.MailRedirect;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.platform.workflow.Program.Trigger;
import com.vulnops.platform.workflow.WorkflowCache.Published;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.node.ObjectNode;

/**
 * 실제 실행 시험 (P-13 §10·§14.14, M8.4e-2b). 저장한 초안을 게시하지 않고 실제 엔진으로 실행한다. 데이터 변경과 외부 호출은 실제로 일어나고, 메일은
 * 시험하는 사람에게만 간다({@link MailRedirect}). 속성으로 켜야 하고 admin만 시작한다.
 */
@Service
public class WorkflowLiveTest {

  /** 켜기 (기본 꺼짐) */
  static final String PROPERTY = "vulnops.workflow.live_test_enabled";

  /**
   * @param sysId 대상 레코드 (트리거에 테이블이 있으면 필수. 새 레코드는 만들지 않는다)
   * @param inputs 입력 변수
   */
  record Request(UUID sysId, Map<String, Object> inputs) {}

  private final WorkflowService service;
  private final WorkflowRuns runs;
  private final RecordService records;
  private final TenantJdbc tenantJdbc;
  private final SystemPropertyService properties;

  WorkflowLiveTest(
      WorkflowService service,
      WorkflowRuns runs,
      RecordService records,
      TenantJdbc tenantJdbc,
      SystemPropertyService properties) {
    this.service = service;
    this.runs = runs;
    this.records = records;
    this.tenantJdbc = tenantJdbc;
    this.properties = properties;
  }

  /** 이 테넌트에서 쓸 수 있는지 (화면이 버튼을 보일지 정한다) */
  boolean enabled(TenantKey tenant) {
    return properties
        .get(tenant, PROPERTY)
        .map(p -> "true".equalsIgnoreCase(p.value().strip()))
        .orElse(false);
  }

  /** 시험 실행을 시작한다. 진행은 실행 상세에서 본다 */
  UUID start(RecordContext ctx, UUID workflow, Request req) {
    if (ctx.system() || ctx.userSysId() == null || !ctx.hasRole(WorkflowService.ADMIN)) {
      throw RecordErrors.forbidden();
    }
    if (!enabled(ctx.tenant())) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "WORKFLOW_LIVE_TEST_DISABLED",
          Msg.of("server.workflow.liveTest.disabled", PROPERTY));
    }
    RecordData wf = service.workflowFor(ctx, workflow);
    ObjectNode definition = (ObjectNode) service.draft(ctx, workflow).definition().deepCopy();
    WorkflowCompiler.Result compiled = service.compile(ctx, definition);
    if (!compiled.ok()) {
      throw WorkflowService.invalid(compiled.problems());
    }
    // 게시할 때처럼 지금 게시한 사용자 정의 액션 버전을 고정한다
    WorkflowService.pinActions(definition, service.actions(ctx));
    Program program = compiled.program();
    Trigger trigger = program.trigger();
    UUID sysId = req == null ? null : req.sysId();
    TableMeta table = null;
    RecordData record = null;
    if (trigger.table() != null) {
      if (sysId == null) {
        throw RecordErrors.badRequest(
            "WORKFLOW_RECORD_REQUIRED", Msg.of("server.workflow.recordRequired"));
      }
      table = records.table(ctx, trigger.table());
      // 시험하는 사람이 읽을 수 있는 레코드여야 한다. 실행 기록에는 전체 값을 쓴다
      records
          .get(ctx, table.name(), sysId, DisplayMode.FALSE)
          .orElseThrow(RecordErrors::recordNotFound);
      record =
          records
              .get(WorkflowService.system(ctx), table.name(), sysId, DisplayMode.FALSE)
              .orElseThrow(RecordErrors::recordNotFound);
    } else if (sysId != null) {
      throw RecordErrors.badRequest(
          "WORKFLOW_NO_RECORD", Msg.of("server.workflow.noRecordExpected"));
    }
    ObjectNode variables =
        WorkflowService.variables(
            program.variables(), req == null || req.inputs() == null ? Map.of() : req.inputs());
    UUID runAs = wf.get("run_as") instanceof UUID u ? u : ctx.userSysId();
    Published published = new Published(workflow, (String) wf.get("name"), 0, runAs, null, program);
    TableMeta meta = table;
    RecordData target = record;
    String json = WorkflowValues.JSON.writeValueAsString(definition);
    return tenantJdbc.inTenant(
        ctx.tenant(),
        j -> {
          MailRedirect.bindToTransaction(ctx.userSysId());
          return runs.startLiveTest(
              RecordContext.system(ctx.tenant(), ctx.actor()),
              new WorkflowRuns.Start(
                  published,
                  trigger.type(),
                  meta,
                  target,
                  null,
                  variables,
                  ctx.userSysId(),
                  ctx.actor(),
                  WorkflowSla.sample(trigger)),
              runAs,
              ctx.userSysId(),
              json);
        });
  }
}
