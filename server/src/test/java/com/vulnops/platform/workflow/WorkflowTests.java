package com.vulnops.platform.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-13 M8.4a 워크플로우 엔진: 레코드 트리거와 실행 빈도, 중복 실행, 버전과 게시, 수동·API·스크립트 시작, 레코드 액션과 if, 실행 사용자 권한, 순환 제한,
 * 이관·롤백에서 시작하지 않음, 엔진 전용 테이블, 테넌트 격리
 */
class WorkflowTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "workflow-user-pw-1";
  private static final String OTHER = "wfiso";
  private static final String OTHER_PASSWORD = "wf-iso-admin-pw-1";
  private static boolean provisioned;

  /** 작업은 테스트가 직접 실행한다 */
  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
  }

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired TenantProvisioner provisioner;
  @Autowired List<JobHandler> handlers;

  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(OTHER), "Workflow isolation", OTHER_PASSWORD);
      provisioned = true;
    }
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_wf_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Workflow test"));
    field("title", "string");
    field("note", "string");
    field("state", "string");
    field("priority", "integer");
    field("owner", "reference", Map.of("reference", "sys_user"));
  }

  // ------------------------------------------------------------------ 트리거·액션

  @Test
  void recordTriggerRunsLookupIfAndUpdate() {
    String wf = workflow(null);
    publish(
        wf,
        """
        {"trigger": {"type": "record_created", "table": "%s", "condition": "priority=1"},
         "stages": [{"id": "main", "label": "Main", "steps": [
           {"id": "find", "type": "action", "action": "lookup_record",
            "inputs": {"table": "sys_user", "query": "user_name=admin"}},
           {"id": "check", "type": "if",
            "branches": [{"conditions": [{"value": "{{steps.find.found}}", "operator": "=", "compare": "true"}],
                          "steps": [{"id": "set", "type": "action", "action": "update_record",
                                     "inputs": {"values": {"owner": "{{steps.find.sys_id}}",
                                                           "note": "{{record.title}} by {{steps.find.values.user_name}}"}}}]}],
            "else": [{"id": "stop", "type": "end", "state": "cancelled"}]}
         ]}]}
        """
            .formatted(table));
    String doc = create(table, Map.of("title", "T1", "priority", 1));
    create(table, Map.of("title", "T2", "priority", 2));
    assertThat(runStates(wf)).containsExactly("running");

    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "note")).isEqualTo("T1 by admin");
    assertThat(value(doc, "owner")).isEqualTo(userId("admin").toString());
    assertThat(
            list(
                "SELECT s.step_id || ':' || s.status FROM sys_workflow_step_run s JOIN sys_workflow_run r"
                    + " ON r.sys_id = s.run WHERE s.step_type <> 'stage' AND r.workflow = '"
                    + wf
                    + "' ORDER BY s.sys_created_on, s.step_id"))
        .containsExactly("find:completed", "check:completed", "set:completed");
    assertThat(text("SELECT stage FROM sys_workflow_run WHERE workflow = '" + wf + "'"))
        .isEqualTo("main");
  }

  @Test
  void updateFrequencies() {
    String onMatch = recordWorkflow("record_updated", "state=open", "\"frequency\": \"on_match\"");
    String onChange =
        recordWorkflow(
            "record_updated",
            null,
            "\"frequency\": \"on_change\", \"change_fields\": [\"priority\"]");
    String firstOnly = recordWorkflow("record_updated", null, "\"frequency\": \"first_only\"");
    String every =
        recordWorkflow(
            "record_updated", null, "\"frequency\": \"every\", \"if_running\": \"parallel\"");
    String doc = create(table, Map.of("title", "F", "state", "new", "priority", 3));
    assertThat(runCount(onMatch) + runCount(onChange) + runCount(firstOnly) + runCount(every))
        .isZero(); // 수정 트리거는 생성에서 시작하지 않는다

    patch(doc, Map.of("state", "open")); // on_match: 맞게 됨
    patch(doc, Map.of("note", "x")); // 계속 맞음 → on_match 아님
    patch(doc, Map.of("priority", 1)); // on_change
    assertThat(runCount(onMatch)).isEqualTo(1);
    assertThat(runCount(onChange)).isEqualTo(1);
    assertThat(runCount(firstOnly)).isEqualTo(1);
    assertThat(runCount(every)).isEqualTo(3);
  }

  @Test
  void runningRunIsSkippedOrRestarted() {
    String skip = recordWorkflow("record_created_or_updated", null, "\"frequency\": \"every\"");
    String restart =
        recordWorkflow(
            "record_created_or_updated",
            null,
            "\"frequency\": \"every\", \"if_running\": \"restart\"");
    String doc = create(table, Map.of("title", "R"));
    patch(doc, Map.of("note", "1"));
    assertThat(runStates(skip)).containsExactly("running");
    assertThat(runStates(restart)).containsExactlyInAnyOrder("cancelled", "running");

    runJobs(); // 취소된 실행의 작업은 아무것도 하지 않는다
    assertThat(runStates(restart)).containsExactlyInAnyOrder("cancelled", "completed");
    assertThat(
            count(
                "sys_workflow_step_run s JOIN sys_workflow_run r ON r.sys_id = s.run"
                    + " WHERE r.status = 'cancelled' AND r.workflow = '"
                    + restart
                    + "'"))
        .isZero();
  }

  @Test
  void rolledBackSaveAndTransfersStartNothing() {
    String wf = recordWorkflow("record_created", null, "");
    RecordContext adminCtx = context(userId("admin"));
    assertThatThrownBy(() ->
            tenantJdbc.inTenant(
                TENANT,
                j -> {
                  records.insert(adminCtx, table, Map.of("title", "rolled back"));
                  throw new IllegalStateException("rollback");
                }))
        .isInstanceOf(IllegalStateException.class);
    // Update Set Commit(캡처 없음)과 Package Loader는 시작하지 않는다
    records.insert(adminCtx.withCaptureMode(CaptureMode.NONE), table, Map.of("title", "commit"));
    records.insert(RecordContext.packageLoader(TENANT), table, Map.of("title", "package"));
    assertThat(runCount(wf)).isZero();
    assertThat(count("sys_job WHERE type = 'workflow.step' AND state = 'ready'"))
        .isEqualTo(count("sys_workflow_run WHERE status = 'running'"));
    // system 저장은 실행 사용자가 없으면 시작하지 않고 syslog에 남긴다
    records.insert(SYSTEM, table, Map.of("title", "system"));
    assertThat(runCount(wf)).isZero();
    assertThat(
            count(
                "syslog WHERE source = 'sys_workflow:"
                    + name(wf)
                    + "' AND message LIKE '%Run as%'"))
        .isEqualTo(1);
  }

  @Test
  void deletingTheRecordCancelsItsRuns() {
    String wf = recordWorkflow("record_created", null, "");
    String doc = create(table, Map.of("title", "D"));
    assertThat(runStates(wf)).containsExactly("running");
    MvcTestResult r = send("DELETE", "/api/v1/table/" + table + "/" + doc, null, admin);
    assertThat(r.getResponse().getStatus()).isEqualTo(204);
    assertThat(runStates(wf)).containsExactly("cancelled");
    runJobs();
    assertThat(runStates(wf)).containsExactly("cancelled");
  }

  @Test
  void workflowsStartingEachOtherStopAtTheDepthLimit() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created_or_updated", "table": "%s", "frequency": "every",
                         "if_running": "parallel"},
             "stages": [{"id": "s", "steps": [
               {"id": "touch", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "x{{record.note}}"}}}]}]}
            """
                .formatted(table));
    String doc = create(table, Map.of("title", "loop"));
    runJobs();
    // 저장 1회 + 워크플로우가 일으킨 5단계
    assertThat(runCount(wf)).isEqualTo(1 + WorkflowRuns.MAX_DEPTH);
    assertThat(value(doc, "note")).isEqualTo("x".repeat(1 + WorkflowRuns.MAX_DEPTH));
    assertThat(
            count(
                "syslog WHERE source = 'sys_workflow:"
                    + name(wf)
                    + "' AND message LIKE '%more than 5%'"))
        .isEqualTo(1);
  }

  @Test
  void substitutedValuesCannotChangeConditions() {
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "steps": [
               {"id": "find", "type": "action", "action": "lookup_record",
                "inputs": {"table": "sys_user", "query": "user_name={{record.title}}"}},
               {"id": "check", "type": "if",
                "branches": [{"record_condition": "note={{record.title}}", "steps": [
                  {"id": "hit", "type": "action", "action": "update_record",
                   "inputs": {"values": {"state": "matched"}}}]}],
                "else": [{"id": "miss", "type": "action", "action": "update_record",
                          "inputs": {"values": {"state": "{{steps.find.found}}"}}}]}]}]}
            """
                .formatted(table));
    // 값의 ^는 값으로만 쓰인다: 조회도 조건도 넓어지지 않는다
    String injected = create(table, Map.of("title", "x^ORsys_idISNOTEMPTY", "note", "y"));
    String literal = create(table, Map.of("title", "a^b", "note", "a^b"));
    // javascript: 값은 조건에 넣지 않는다
    String script = create(table, Map.of("title", "javascript:gs.getUserID()"));
    runJobs();
    assertThat(value(injected, "state")).isEqualTo("false");
    assertThat(value(literal, "state")).isEqualTo("matched");
    assertThat(value(script, "state")).isNull();
    assertThat(
            text(
                "SELECT error FROM sys_workflow_run WHERE workflow = '"
                    + wf
                    + "' AND document = '"
                    + script
                    + "'"))
        .startsWith("WORKFLOW_UNSAFE_VALUE");
  }

  @Test
  void stepsNamingTheTriggerTableWorkOnChildRecords() {
    // 확장 가능한 부모 테이블은 만들 때 정한다
    table = table + "_p";
    String parentId =
        create("sys_db_object", Map.of("name", table, "label", "Parent", "is_extendable", true));
    field("title", "string");
    field("note", "string");
    String child = table + "_c";
    create("sys_db_object", Map.of("name", child, "label", "Child", "super_class", parentId));
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_created", "table": "%s"},
             "stages": [{"id": "s", "steps": [
               {"id": "set", "type": "action", "action": "update_record",
                "inputs": {"table": "%s", "values": {"note": "from parent step"}}}]}]}
            """
                .formatted(table, table));
    String doc = create(child, Map.of("title", "child record"));
    runJobs();
    assertThat(runStates(wf)).containsExactly("completed");
    assertThat(value(doc, "note")).isEqualTo("from parent step");
  }

  // ------------------------------------------------------------------ 실행 사용자

  @Test
  void stepsRunAsTheRunUserAndFailWithoutAccess() {
    UUID plain = user("plain", null);
    String wf = workflow(null);
    patchRecord("sys_workflow/" + wf, Map.of("run_as", plain.toString()));
    publish(
        wf,
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "steps": [
           {"id": "set", "type": "action", "action": "update_record", "inputs": {"values": {"note": "changed"}}}]}]}
        """
            .formatted(table));
    String doc = create(table, Map.of("title", "acl"));
    runJobs();
    assertThat(runStates(wf)).containsExactly("error");
    assertThat(value(doc, "note")).isNull();
    assertThat(text("SELECT error FROM sys_workflow_run WHERE workflow = '" + wf + "'"))
        .startsWith("ACCESS_DENIED");
    assertThat(
            text(
                "SELECT run_user FROM sys_workflow_step_run s JOIN sys_workflow_run r ON r.sys_id = s.run WHERE s.step_type <> 'stage' AND r.workflow = '"
                    + wf
                    + "'"))
        .isNull();

    // system 권한을 켠 스텝은 성공한다. 비활성 사용자면 실패한다
    saveDraft(
        wf,
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "steps": [
           {"id": "set", "type": "action", "action": "update_record", "run_as_system": true,
            "inputs": {"values": {"note": "changed"}}}]}]}
        """
            .formatted(table),
        0);
    publishDraft(wf, "system step");
    String doc2 = create(table, Map.of("title", "system"));
    runJobs();
    assertThat(value(doc2, "note")).isEqualTo("changed");

    records.update(SYSTEM, "sys_user", plain, Map.of("active", false), null, false);
    String doc3 = create(table, Map.of("title", "inactive"));
    runJobs();
    assertThat(value(doc3, "note")).isNull();
    assertThat(
            text(
                "SELECT error FROM sys_workflow_run WHERE workflow = '"
                    + wf
                    + "' AND document = '"
                    + doc3
                    + "'"))
        .contains("inactive");
  }

  @Test
  void runAsCannotBeAnAdmin() {
    String wf = workflow(null);
    MvcTestResult r =
        send(
            "PATCH",
            "/api/v1/table/sys_workflow/" + wf,
            Map.of("run_as", userId("admin").toString()),
            admin);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(400);
    assertThat(body(r)).contains("run_as");
  }

  // ------------------------------------------------------------------ 초안·게시·버전

  @Test
  void draftsVersionsAndRevert() {
    String wf = workflow(null);
    String v1 = noteFlow("v1");
    MvcTestResult first =
        send(
            "PUT",
            "/api/v1/workflow/" + wf + "/draft",
            Map.of("definition", JSON.readTree(v1), "mod_count", 0),
            admin);
    assertThat(first).as(body(first)).hasStatusOk();
    assertThat((Integer) JsonPath.read(body(first), "$.result.mod_count")).isEqualTo(1);
    // 같은 mod_count로 다시 저장하면 409
    MvcTestResult stale =
        send(
            "PUT",
            "/api/v1/workflow/" + wf + "/draft",
            Map.of("definition", JSON.readTree(v1), "mod_count", 0),
            admin);
    assertThat(stale.getResponse().getStatus()).isEqualTo(409);
    publishDraft(wf, "first");

    String running = create(table, Map.of("title", "on v1"));
    // 초안 저장은 게시한 버전에 영향이 없다
    saveDraft(wf, noteFlow("v2"), 0);
    String stillV1 = create(table, Map.of("title", "still v1"));
    publishDraft(wf, "second");
    String onV2 = create(table, Map.of("title", "on v2"));
    runJobs();
    assertThat(value(running, "note")).isEqualTo("v1");
    assertThat(value(stillV1, "note")).isEqualTo("v1");
    assertThat(value(onV2, "note")).isEqualTo("v2");

    // 되돌리기: v1을 새 번호(v3)로 다시 게시한다
    MvcTestResult revert =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/publish",
            Map.of("notes", "back to v1", "from_version", 1),
            admin);
    assertThat(revert).as(body(revert)).hasStatus(org.springframework.http.HttpStatus.CREATED);
    assertThat((Integer) JsonPath.read(body(revert), "$.result.version")).isEqualTo(3);
    String onV3 = create(table, Map.of("title", "on v3"));
    runJobs();
    assertThat(value(onV3, "note")).isEqualTo("v1");
    MvcTestResult versions = send("GET", "/api/v1/workflow/" + wf + "/versions", null, admin);
    assertThat(JsonPath.<List<Integer>>read(body(versions), "$.result.versions[*].version"))
        .containsExactly(3, 2, 1);
    MvcTestResult draft = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    assertThat(
            (String)
                JsonPath.read(
                    body(draft), "$.result.definition.stages[0].steps[0].inputs.values.note"))
        .isEqualTo("v1");

    // 게시한 버전·실행은 Table API로 바꿀 수 없다
    String version =
        text("SELECT current_version::text FROM sys_workflow WHERE sys_id = '" + wf + "'");
    assertThat(
            send(
                    "PATCH",
                    "/api/v1/table/sys_workflow_version/" + version,
                    Map.of("notes", "x"),
                    admin)
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(
            send("POST", "/api/v1/table/sys_workflow_run", Map.of("workflow", wf), admin)
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(
            send(
                    "PATCH",
                    "/api/v1/table/sys_workflow/" + wf,
                    Map.of("current_version", version),
                    admin)
                .getResponse()
                .getStatus())
        .isEqualTo(400);

    // 게시한 버전은 Update Set에 캡처되고 초안은 캡처되지 않는다
    assertThat(count("sys_update_entry WHERE name = 'sys_workflow_version_" + version + "'"))
        .isEqualTo(1);
    assertThat(count("sys_update_entry WHERE name LIKE 'sys_workflow_draft%'")).isZero();
  }

  @Test
  void validationAndPublishPermissions() {
    String wf = workflow(null);
    String bad =
        """
        {"trigger": {"type": "record_created", "table": "%s", "roles": ["no_such_role"]},
         "stages": [{"id": "s", "steps": [
           {"id": "a", "type": "action", "action": "update_record",
            "inputs": {"values": {"missing_field": "x", "note": "{{steps.b.sys_id}}"}}},
           {"id": "l", "type": "action", "action": "lookup_record", "inputs": {"table": "no_table"}},
           {"id": "p", "type": "action", "action": "lookup_record",
            "inputs": {"table": "sys_user", "query": "user_name=x"}},
           {"id": "q", "type": "action", "action": "create_record",
            "inputs": {"table": "%s", "values": {"note": "{{steps.p.values.user_name}}"}}},
           {"id": "e", "type": "end"},
           {"id": "b", "type": "action", "action": "create_record", "inputs": {"table": "%s", "values": {"note": "x"}}}
         ]}]}
        """
            .formatted(table, table, table);
    MvcTestResult v =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/validate",
            Map.of("definition", JSON.readTree(bad)),
            admin);
    assertThat(v).as(body(v)).hasStatusOk();
    assertThat(JsonPath.<List<String>>read(body(v), "$.result.errors[*].code"))
        .contains(
            "UNKNOWN_ROLE", "UNKNOWN_FIELD", "INVALID_REFERENCE", "UNKNOWN_TABLE", "UNREACHABLE");

    saveDraft(wf, bad, 0);
    MvcTestResult refused =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "bad"), admin);
    assertThat(refused.getResponse().getStatus()).isEqualTo(400);
    assertThat(body(refused)).contains("WORKFLOW_INVALID");
    assertThat(text("SELECT current_version::text FROM sys_workflow WHERE sys_id = '" + wf + "'"))
        .isNull();

    // workflow_admin은 초안을 쓰지만 게시는 admin만. 변경 내용은 필수
    UUID designer = user("designer", "workflow_admin");
    String token = login(designer);
    saveDraftAs(token, wf, noteFlow("ok"), 1);
    assertThat(
            send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", "try"), token)
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    assertThat(
            send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", " "), admin)
                .getResponse()
                .getStatus())
        .isEqualTo(400);
    // 일반 사용자는 워크플로우 API를 쓸 수 없다
    assertThat(
            send("GET", "/api/v1/workflow/" + wf + "/draft", null, login(user("nobody", "itil")))
                .getResponse()
                .getStatus())
        .isEqualTo(403);
  }

  // ------------------------------------------------------------------ 수동·API·스크립트 시작

  @Test
  void manualAndApiStarts() {
    allowRead("itil");
    String manual = workflow(null);
    publish(
        manual,
        """
        {"trigger": {"type": "manual", "table": "%s", "condition": "priority=1", "roles": ["itil"]},
         "variables": [{"name": "reason", "type": "string", "mandatory": true}],
         "stages": [{"id": "s", "steps": [
           {"id": "set", "type": "action", "action": "update_record", "run_as_system": true,
            "inputs": {"values": {"note": "{{variables.reason}} ({{run.started_by}})"}}}]}]}
        """
            .formatted(table));
    UUID itilUser = user("starter", "itil");
    String itil = login(itilUser);
    String doc = create(table, Map.of("title", "M", "priority", 1));
    String other = create(table, Map.of("title", "N", "priority", 2));

    MvcTestResult status = send("GET", "/api/v1/workflow/record/" + table + "/" + doc, null, itil);
    assertThat(status).as(body(status)).hasStatusOk();
    assertThat(JsonPath.<List<String>>read(body(status), "$.result.manual[*].name"))
        .containsExactly(name(manual));
    MvcTestResult none = send("GET", "/api/v1/workflow/record/" + table + "/" + other, null, itil);
    assertThat(JsonPath.<List<String>>read(body(none), "$.result.manual")).isEmpty();

    assertThat(start(manual, itil, Map.of("table", table, "sys_id", doc)).getResponse().getStatus())
        .isEqualTo(400); // 필수 입력
    assertThat(
            start(
                    manual,
                    itil,
                    Map.of("table", table, "sys_id", other, "inputs", Map.of("reason", "r")))
                .getResponse()
                .getStatus())
        .isEqualTo(409);
    assertThat(
            start(
                    manual,
                    itil,
                    Map.of(
                        "table", table, "sys_id", doc, "inputs", Map.of("reason", "r", "extra", 1)))
                .getResponse()
                .getStatus())
        .isEqualTo(400);
    String noRole = login(user("norole", null));
    assertThat(
            start(
                    manual,
                    noRole,
                    Map.of("table", table, "sys_id", doc, "inputs", Map.of("reason", "r")))
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    MvcTestResult ok =
        start(
            manual,
            itil,
            Map.of("table", table, "sys_id", doc, "inputs", Map.of("reason", "needed")));
    assertThat(ok).as(body(ok)).hasStatus(org.springframework.http.HttpStatus.CREATED);
    assertThat(
            start(
                    manual,
                    itil,
                    Map.of("table", table, "sys_id", doc, "inputs", Map.of("reason", "again")))
                .getResponse()
                .getStatus())
        .isEqualTo(409); // 진행 중
    runJobs();
    assertThat(value(doc, "note")).isEqualTo("needed (" + itilUser + ")");

    // API 트리거: Role을 비우면 admin만
    String api = workflow(null);
    publish(
        api,
        """
        {"trigger": {"type": "api"},
         "variables": [{"name": "title", "type": "string"}, {"name": "priority", "type": "integer"}],
         "stages": [{"id": "s", "steps": [
           {"id": "make", "type": "action", "action": "create_record",
            "inputs": {"table": "%s", "values": {"title": "{{variables.title}}", "priority": "{{variables.priority}}"}}}]}]}
        """
            .formatted(table));
    assertThat(start(api, itil, Map.of("inputs", Map.of("title", "x"))).getResponse().getStatus())
        .isEqualTo(403);
    assertThat(
            start(api, admin, Map.of("inputs", Map.of("priority", "high")))
                .getResponse()
                .getStatus())
        .isEqualTo(400);
    assertThat(start(api, admin, Map.of("table", table, "sys_id", doc)).getResponse().getStatus())
        .isEqualTo(400);
    assertThat(
            start(api, admin, Map.of("inputs", Map.of("title", "from api", "priority", 7)))
                .getResponse()
                .getStatus())
        .isEqualTo(201);
    // 기록 시작 트리거는 API로 시작할 수 없다
    String recordWf = recordWorkflow("record_created", null, "");
    assertThat(start(recordWf, admin, Map.of()).getResponse().getStatus()).isEqualTo(400);
    runJobs();
    assertThat(count(table + " WHERE title = 'from api' AND priority = 7")).isEqualTo(1);

    // 스크립트: gs.startWorkflow
    MvcTestResult script =
        send(
            "POST",
            "/api/v1/script/background",
            Map.of(
                "script",
                "gs.startWorkflow('"
                    + name(api)
                    + "', null, {title: 'from script', priority: 8});"),
            admin);
    assertThat(script).as(body(script)).hasStatusOk();
    runJobs();
    assertThat(count(table + " WHERE title = 'from script' AND priority = 8")).isEqualTo(1);
  }

  @Test
  void otherTenantsCannotSeeWorkflows() {
    String wf = recordWorkflow("record_created", null, "");
    String other = TestLogin.bearer(mvc, OTHER, "admin", OTHER_PASSWORD);
    assertThat(
            send("GET", "/api/v1/workflow/" + wf + "/draft", null, other).getResponse().getStatus())
        .isEqualTo(404);
    assertThat(start(wf, other, Map.of()).getResponse().getStatus()).isEqualTo(409);
    assertThat(
            send("GET", "/api/v1/table/sys_workflow/" + wf, null, other).getResponse().getStatus())
        .isEqualTo(404);
  }

  // ------------------------------------------------------------------ 설계 화면 (M8.4b)

  @Test
  void simulationRunsTheDraftAndRollsEverythingBack() {
    // 같은 테이블의 게시한 워크플로우는 모의 실행의 저장으로 시작하지 않는다
    String other = recordWorkflow("record_created", null, "");
    String wf = workflow(null);
    String draft =
        """
        {"trigger": {"type": "record_created_or_updated", "table": "%s", "condition": "priority=1"},
         "stages": [{"id": "main", "steps": [
           {"id": "find", "type": "action", "action": "lookup_record",
            "inputs": {"table": "sys_user", "query": "user_name=admin"}},
           {"id": "set", "type": "action", "action": "update_record",
            "inputs": {"values": {"note": "sim {{record.title}}"}}},
           {"id": "make", "type": "action", "action": "create_record",
            "inputs": {"table": "%s", "values": {"title": "made by {{steps.find.values.user_name}}"}}}]}]}
        """
            .formatted(table, table);
    saveDraft(wf, draft, 0);
    long rows = count(table);
    long stepRuns = count("sys_workflow_step_run");

    MvcTestResult r =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/simulate",
            Map.of("values", Map.of("title", "T", "priority", 1)),
            admin);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(200);
    String b = body(r);
    assertThat((Boolean) JsonPath.read(b, "$.result.started")).isTrue();
    assertThat((String) JsonPath.read(b, "$.result.status")).isEqualTo("completed");
    assertThat((List<String>) JsonPath.read(b, "$.result.steps[?(@.step_type != 'stage')].step_id"))
        .containsExactly("find", "set", "make");
    assertThat((List<String>) JsonPath.read(b, "$.result.changes[*].operation"))
        .containsExactly("insert", "insert");
    assertThat((String) JsonPath.read(b, "$.result.changes[0].fields.note")).isEqualTo("sim T");
    assertThat((String) JsonPath.read(b, "$.result.changes[1].fields.title"))
        .isEqualTo("made by admin");
    // 롤백: 레코드·실행·스텝 기록·다른 워크플로우의 실행이 없다
    assertThat(count(table)).isEqualTo(rows);
    assertThat(runCount(wf)).isZero();
    assertThat(runCount(other)).isZero();
    assertThat(count("sys_workflow_step_run")).isEqualTo(stepRuns);

    // 조건에 맞지 않으면 시작하지 않는다
    r =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/simulate",
            Map.of("values", Map.of("title", "T", "priority", 2)),
            admin);
    assertThat((Boolean) JsonPath.read(body(r), "$.result.started")).isFalse();

    // 기존 레코드로 시작해도 레코드는 그대로다
    String doc = create(table, Map.of("title", "kept", "priority", 1));
    r =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/simulate",
            Map.of("sys_id", doc, "values", Map.of("title", "changed")),
            admin);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(200);
    assertThat((String) JsonPath.read(body(r), "$.result.changes[0].fields.note"))
        .isEqualTo("sim changed");
    assertThat(value(doc, "title")).isEqualTo("kept");
    assertThat(value(doc, "note")).isNull();

    // 검사에 실패한 초안은 400
    r =
        send(
            "POST",
            "/api/v1/workflow/" + wf + "/simulate",
            Map.of(
                "definition",
                JSON.readTree(
                    "{\"trigger\": {\"type\": \"record_created\", \"table\": \"no_such_table\"}}")),
            admin);
    assertThat(r.getResponse().getStatus()).isEqualTo(400);
    assertThat(body(r)).contains("WORKFLOW_INVALID");
  }

  @Test
  void simulationUsesTheTestersRights() {
    UUID tester = user("tester", "workflow_admin");
    allowRead("workflow_admin");
    // note는 admin만 읽는다
    UUID noteAcl =
        records
            .insert(
                SYSTEM,
                "sys_security_acl",
                Map.of("name", table + ".note", "type", "field", "operation", "read"))
            .sysId();
    records.insert(
        SYSTEM, "sys_security_acl_role", Map.of("acl", noteAcl, "role", roleId("admin")));
    String token = login(tester);
    String wf = workflow(null);
    saveDraft(
        wf,
        """
        {"trigger": {"type": "record_created", "table": "%s"},
         "stages": [{"id": "s", "steps": [
           {"id": "set", "type": "action", "action": "update_record", "run_as_system": true,
            "inputs": {"values": {"title": "as system {{trigger.record.note}}"}}}]}]}
        """
            .formatted(table),
        0);
    String doc = create(table, Map.of("title", "rights", "note", "hidden-note"));
    MvcTestResult r =
        send("POST", "/api/v1/workflow/" + wf + "/simulate", Map.of("sys_id", doc), token);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(200);
    // run_as_system은 무시하고 시험하는 사람(쓰기 권한 없음)으로 실행한다
    assertThat((String) JsonPath.read(body(r), "$.result.status")).isEqualTo("error");
    assertThat((String) JsonPath.read(body(r), "$.result.error")).startsWith("ACCESS_DENIED");
    assertThat((List<String>) JsonPath.read(body(r), "$.result.system_steps"))
        .containsExactly("set");
    // 시험하는 사람이 읽을 수 없는 필드 값은 결과에 나오지 않는다
    assertThat(body(r)).doesNotContain("hidden-note");
    assertThat((String) JsonPath.read(body(r), "$.result.steps[1].inputs.values.title"))
        .isEqualTo("as system ");
    assertThat(value(doc, "title")).isEqualTo("rights");

    // workflow_admin이 아니면 403, 다른 테넌트는 404
    String plain = login(user("plain", null));
    assertThat(
            send("POST", "/api/v1/workflow/" + wf + "/simulate", Map.of(), plain)
                .getResponse()
                .getStatus())
        .isEqualTo(403);
    String otherTenant = TestLogin.bearer(mvc, OTHER, "admin", OTHER_PASSWORD);
    assertThat(
            send("POST", "/api/v1/workflow/" + wf + "/simulate", Map.of(), otherTenant)
                .getResponse()
                .getStatus())
        .isEqualTo(404);
  }

  @Test
  void listCopyAndValuePicker() {
    field("secret", "password2");
    String wf =
        workflowWith(
            """
            {"trigger": {"type": "record_updated", "table": "%s"},
             "variables": [{"name": "reason", "type": "string"}],
             "stages": [{"id": "s", "steps": [
               {"id": "find", "type": "action", "action": "lookup_record",
                "inputs": {"table": "sys_user", "query": "user_name=admin"}},
               {"id": "set", "type": "action", "action": "update_record",
                "inputs": {"values": {"note": "x"}}}]}]}
            """
                .formatted(table));
    String name = name(wf);
    MvcTestResult r = send("GET", "/api/v1/workflow", null, admin);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(200);
    String row = "$.result.workflows[?(@.sys_id == '" + wf + "')]";
    assertThat((List<String>) JsonPath.read(body(r), row + ".status")).containsExactly("published");
    assertThat((List<Integer>) JsonPath.read(body(r), row + ".version")).containsExactly(1);
    assertThat((List<String>) JsonPath.read(body(r), row + ".trigger"))
        .containsExactly("record_updated");

    r = send("POST", "/api/v1/workflow/" + wf + "/copy", Map.of("name", name + "-copy"), admin);
    assertThat(r).as(body(r)).hasStatus(org.springframework.http.HttpStatus.CREATED);
    String copy = JsonPath.read(body(r), "$.result.sys_id");
    r = send("GET", "/api/v1/workflow", null, admin);
    String copyRow = "$.result.workflows[?(@.sys_id == '" + copy + "')]";
    assertThat((List<String>) JsonPath.read(body(r), copyRow + ".status")).containsExactly("draft");
    assertThat((List<Boolean>) JsonPath.read(body(r), copyRow + ".has_draft"))
        .containsExactly(true);
    r = send("GET", "/api/v1/workflow/" + copy + "/draft", null, admin);
    assertThat((String) JsonPath.read(body(r), "$.result.definition.stages[0].steps[1].id"))
        .isEqualTo("set");
    assertThat(
            send("POST", "/api/v1/workflow/" + wf + "/copy", Map.of("name", " "), admin)
                .getResponse()
                .getStatus())
        .isEqualTo(400);

    // 값 선택기: 그 스텝 앞의 값만, 비밀 필드 없이
    r = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    Map<String, Object> in = new LinkedHashMap<>();
    in.put("definition", JSON.readTree(body(r)).path("result").path("definition"));
    in.put("step", "set");
    r = send("POST", "/api/v1/workflow/" + wf + "/values", in, admin);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(200);
    List<String> paths = JsonPath.read(body(r), "$.result.values[*].path");
    assertThat(paths)
        .contains(
            "record.title",
            "trigger.previous.priority",
            "variables.reason",
            "run.started_by",
            "steps.find.found",
            "steps.find.values.user_name")
        .doesNotContain("record.secret", "steps.set.sys_id");
    in.put("step", "find");
    r = send("POST", "/api/v1/workflow/" + wf + "/values", in, admin);
    assertThat((List<String>) JsonPath.read(body(r), "$.result.values[*].path"))
        .doesNotContain("steps.find.found");
  }

  // ------------------------------------------------------------------ 도움

  /** 레코드 트리거 워크플로우: note를 바꾸지 않는 조회 스텝 하나 */
  private String recordWorkflow(String type, String condition, String extra) {
    return workflowWith(
        """
        {"trigger": {"type": "%s", "table": "%s"%s%s},
         "stages": [{"id": "s", "steps": [
           {"id": "look", "type": "action", "action": "lookup_record", "inputs": {"table": "sys_user", "query": "user_name=admin"}}]}]}
        """
            .formatted(
                type,
                table,
                condition == null ? "" : ", \"condition\": \"" + condition + "\"",
                extra.isEmpty() ? "" : ", " + extra));
  }

  private String noteFlow(String note) {
    return """
    {"trigger": {"type": "record_created", "table": "%s"},
     "stages": [{"id": "s", "steps": [
       {"id": "set", "type": "action", "action": "update_record", "inputs": {"values": {"note": "%s"}}}]}]}
    """
        .formatted(table, note);
  }

  private String workflowWith(String definition) {
    String wf = workflow(null);
    publish(wf, definition);
    return wf;
  }

  private String workflow(String runAs) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", "wf-" + UUID.randomUUID().toString().substring(0, 8));
    v.put("table_name", table);
    if (runAs != null) {
      v.put("run_as", runAs);
    }
    return create("sys_workflow", v);
  }

  private void publish(String wf, String definition) {
    MvcTestResult d = send("GET", "/api/v1/workflow/" + wf + "/draft", null, admin);
    saveDraft(wf, definition, JsonPath.read(body(d), "$.result.mod_count"));
    publishDraft(wf, "publish");
  }

  private void publishDraft(String wf, String notes) {
    MvcTestResult r =
        send("POST", "/api/v1/workflow/" + wf + "/publish", Map.of("notes", notes), admin);
    assertThat(r).as(body(r)).hasStatus(org.springframework.http.HttpStatus.CREATED);
  }

  private void saveDraft(String wf, String definition, int modCount) {
    saveDraftAs(admin, wf, definition, modCount);
  }

  private void saveDraftAs(String token, String wf, String definition, int modCount) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("definition", JSON.readTree(definition));
    body.put("mod_count", modCount);
    MvcTestResult r = send("PUT", "/api/v1/workflow/" + wf + "/draft", body, token);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(200);
  }

  private MvcTestResult start(String wf, String token, Map<String, Object> body) {
    return send("POST", "/api/v1/workflow/" + wf + "/start", body, token);
  }

  /** 테스트에는 작업 실행기가 돌지 않으므로 워크플로우 작업을 순서대로 직접 실행한다 */
  private void runJobs() {
    JobHandler handler =
        handlers.stream()
            .filter(h -> h.type().equals(WorkflowEngine.TYPE))
            .findFirst()
            .orElseThrow();
    for (int guard = 0; guard < 500; guard++) {
      List<Map<String, Object>> ready =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql(
                          "SELECT sys_id, payload::text AS payload, sys_created_by AS actor FROM sys_job"
                              + " WHERE state = 'ready' AND type = ? ORDER BY sequence LIMIT 1")
                      .param(WorkflowEngine.TYPE)
                      .query()
                      .listOfRows());
      if (ready.isEmpty()) {
        return;
      }
      Map<String, Object> row = ready.getFirst();
      Job job =
          new Job(
              (UUID) row.get("sys_id"),
              WorkflowEngine.TYPE,
              WorkflowEngine.TYPE,
              (String) row.get("payload"),
              UUID.randomUUID(),
              1,
              1,
              null,
              (String) row.get("actor"),
              null,
              0,
              null);
      tenantJdbc.inTenant(
          TENANT,
          j -> {
            handler.run(RecordContext.system(TENANT, (String) row.get("actor")), job);
            j.sql("UPDATE sys_job SET state = 'done' WHERE sys_id = ?")
                .param(row.get("sys_id"))
                .update();
            return null;
          });
    }
    throw new AssertionError("workflow jobs did not finish");
  }

  /** 테스트 테이블 읽기를 Role에 연다 (ACL 설정은 system으로) */
  private void allowRead(String role) {
    UUID roleId = roleId(role);
    for (String name : List.of(table, table + ".*")) {
      UUID acl =
          records
              .insert(
                  SYSTEM,
                  "sys_security_acl",
                  Map.of(
                      "name",
                      name,
                      "type",
                      name.endsWith("*") ? "field" : "record",
                      "operation",
                      "read"))
              .sysId();
      records.insert(SYSTEM, "sys_security_acl_role", Map.of("acl", acl, "role", roleId));
    }
  }

  private List<String> runStates(String wf) {
    return list(
        "SELECT status FROM sys_workflow_run WHERE workflow = '" + wf + "' ORDER BY started_on");
  }

  private long runCount(String wf) {
    return count("sys_workflow_run WHERE workflow = '" + wf + "'");
  }

  private String name(String wf) {
    return text("SELECT name FROM sys_workflow WHERE sys_id = '" + wf + "'");
  }

  private String value(String doc, String field) {
    return text("SELECT " + field + "::text FROM " + table + " WHERE sys_id = '" + doc + "'");
  }

  private void field(String element, String type) {
    field(element, type, Map.of());
  }

  private void field(String element, String type, Map<String, Object> extra) {
    Map<String, Object> v = new LinkedHashMap<>(extra);
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    create("sys_dictionary", v);
  }

  private UUID user(String prefix, String role) {
    String name = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    Map<String, Object> v = new HashMap<>();
    v.put("user_name", name);
    v.put("name", prefix);
    v.put("password_hash", PASSWORD);
    v.put("email", name + "@example.com");
    UUID id = records.insert(SYSTEM, "sys_user", v).sysId();
    if (role != null) {
      records.insert(SYSTEM, "sys_user_has_role", Map.of("user", id, "role", roleId(role)));
    }
    return id;
  }

  private UUID roleId(String role) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT sys_id FROM sys_user_role WHERE name = ?")
                .param(role)
                .query(UUID.class)
                .single());
  }

  private UUID userId(String userName) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT sys_id FROM sys_user WHERE user_name = ?")
                .param(userName)
                .query(UUID.class)
                .single());
  }

  private RecordContext context(UUID user) {
    return new RecordContext(
        TENANT,
        user,
        text("SELECT user_name FROM sys_user WHERE sys_id = '" + user + "'"),
        Set.of("admin", "workflow_admin"),
        false,
        CaptureMode.CURRENT,
        false,
        null,
        "en",
        null);
  }

  private String login(UUID user) {
    return TestLogin.bearer(
        mvc, DEMO, text("SELECT user_name FROM sys_user WHERE sys_id = '" + user + "'"), PASSWORD);
  }

  private String create(String t, Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/" + t, values, admin);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(201);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private void patch(String doc, Map<String, Object> values) {
    patchRecord(table + "/" + doc, values);
  }

  private void patchRecord(String path, Map<String, Object> values) {
    MvcTestResult r = send("PATCH", "/api/v1/table/" + path, values, admin);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(200);
  }

  private MvcTestResult send(String method, String uri, Object payload, String token) {
    return mvc.method(HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(payload == null ? "" : JSON.writeValueAsString(payload))
        .exchange();
  }

  private long count(String from) {
    return tenantJdbc.inTenant(
        TENANT, j -> j.sql("SELECT count(*) FROM " + from).query(Long.class).single());
  }

  private String text(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).optional().orElse(null));
  }

  private List<String> list(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).list());
  }

  private static String body(MvcTestResult r) {
    return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }
}
