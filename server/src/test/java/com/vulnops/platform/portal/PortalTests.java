package com.vulnops.platform.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-15 §B·§C 1단계: 요청 양식 저장 검사·보이기·제출(제출자 권한)·제출 스크립트·내 요청·한 건 보기·포털 홈 */
class PortalTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final String OTHER = "portaliso";
  private static final String OTHER_PASSWORD = "portal-other-admin-pw-1";
  private static final String PASSWORD = "portal-user-password-1";
  private static boolean provisioned;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;

  private String admin;
  private String table;
  private String formId;
  private String form;

  @BeforeEach
  void setUp() {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(OTHER), "Portal isolation", OTHER_PASSWORD);
      provisioned = true;
    }
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_req_" + suffix();
    create(admin, "sys_db_object", Map.of("name", table, "label", "Request " + table));
    field(table, "number", "string", Map.of("max_length", 40, "display", true));
    field(table, "requester", "reference", Map.of("reference", "sys_user"));
    field(table, "short_description", "string", Map.of("max_length", 80));
    field(table, "description", "string", Map.of("max_length", 4000));
    field(table, "urgency", "choice", Map.of("max_length", 20));
    field(table, "state", "choice", Map.of("max_length", 20, "default_value", "new"));
    field(table, "due", "glide_date", Map.of());
    field(table, "hours", "integer", Map.of());
    for (String v : List.of("new", "closed")) {
      create(
          admin, "sys_choice", Map.of("name", table, "element", "state", "value", v, "label", v));
    }
    for (String v : List.of("1", "2")) {
      create(
          admin, "sys_choice", Map.of("name", table, "element", "urgency", "value", v, "label", v));
    }
    // 앱이 정하는 요청자 ACL (§B.8): 누구나 만들고, 자기 요청만 읽는다
    String sec = securityAdmin();
    acl(sec, table, "create", null);
    acl(sec, table, "read", "requester=javascript:gs.getUserID()");

    formId = "req_" + suffix();
    form =
        create(
            admin,
            "sys_request_form",
            map(
                "form_id", formId,
                "title", "Report something",
                "target_table", table,
                "requester_field", "requester",
                "closed_states", "closed"));
    question(
        form,
        "summary",
        "string",
        10,
        map("field", "short_description", "mandatory", true, "max_length", 20));
    question(
        form,
        "urgency",
        "choice",
        20,
        map(
            "field",
            "urgency",
            "choices",
            JSON.writeValueAsString(
                List.of(
                    Map.of("value", "1", "label", "High"), Map.of("value", "2", "label", "Low")))));
    question(form, "when", "date", 30, map("field", "due"));
    question(form, "note", "text", 40, map());
    question(form, "intro", "label", 5, map());
  }

  @AfterEach
  void clearCurrentSet() {
    tenantJdbc.inTenant(
        TENANT,
        j -> j.sql("DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%'").update());
  }

  // ---------------------------------------------------------------- 제출·내 요청

  @Test
  void submitCreatesARecordForTheRequesterAndShowsItInMyRequests() {
    String[] u = user(null);
    String token = u[1];

    MvcTestResult list = call(token, "GET", "/api/v1/portal/forms", null);
    assertThat(list).as(body(list)).hasStatusOk();
    assertThat((List<String>) JsonPath.read(body(list), "$.result[*].form_id")).contains(formId);

    MvcTestResult def = call(token, "GET", "/api/v1/portal/forms/" + formId, null);
    assertThat(def).as(body(def)).hasStatusOk();
    assertThat((List<String>) JsonPath.read(body(def), "$.result.questions[*].name"))
        .containsExactly("intro", "summary", "urgency", "when", "note");
    assertThat((List<String>) JsonPath.read(body(def), "$.result.questions[2].choices[*].label"))
        .containsExactly("High", "Low");
    assertThat((Integer) JsonPath.read(body(def), "$.result.questions[1].max_length"))
        .isEqualTo(20);

    MvcTestResult r =
        submit(
            token, Map.of("summary", "Printer", "urgency", "1", "when", "2027-01-05", "note", "x"));
    assertThat(r).as(body(r)).hasStatusOk();
    String id = JsonPath.read(body(r), "$.result.sys_id");
    assertThat((String) JsonPath.read(body(r), "$.result.table")).isEqualTo(table);
    assertThat((String) JsonPath.read(body(r), "$.result.message")).isNotBlank();
    assertThat(
            sql(
                "SELECT requester::text || '|' || short_description || '|' || urgency || '|' || due::text FROM "
                    + table
                    + " WHERE sys_id = '"
                    + id
                    + "'"))
        .containsExactly(u[0] + "|Printer|1|2027-01-05");

    MvcTestResult mine = call(token, "GET", "/api/v1/portal/requests", null);
    assertThat(mine).as(body(mine)).hasStatusOk();
    assertThat((List<String>) JsonPath.read(body(mine), "$.result.rows[*].sys_id"))
        .containsExactly(id);
    assertThat((Boolean) JsonPath.read(body(mine), "$.result.rows[0].closed")).isFalse();
    assertThat((String) JsonPath.read(body(mine), "$.result.rows[0].title"))
        .isEqualTo("Report something");
    assertThat(rows(token, "?state=closed")).isEmpty();
    assertThat(rows(token, "?state=open")).containsExactly(id);
    assertThat(call(token, "GET", "/api/v1/portal/requests?state=other", null))
        .hasStatus(HttpStatus.BAD_REQUEST);

    // 한 건 보기: 요청자만
    MvcTestResult detail = call(token, "GET", "/api/v1/portal/requests/" + table + "/" + id, null);
    assertThat(detail).as(body(detail)).hasStatusOk();
    assertThat((String) JsonPath.read(body(detail), "$.result.record.short_description.value"))
        .isEqualTo("Printer");
    assertThat((List<?>) JsonPath.read(body(detail), "$.result.form.client_scripts")).isEmpty();
    assertThat((Boolean) JsonPath.read(body(detail), "$.result.form.permissions.write")).isFalse();

    String other = user(null)[1];
    assertThat(rows(other, "")).isEmpty();
    assertThat(call(other, "GET", "/api/v1/portal/requests/" + table + "/" + id, null))
        .hasStatus(HttpStatus.NOT_FOUND);
    // 관리자도 자기 요청이 아니면 포털로는 보지 않는다 (Table API로 본다)
    assertThat(call(admin, "GET", "/api/v1/portal/requests/" + table + "/" + id, null))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(call(token, "GET", "/api/v1/portal/requests/sys_user/" + u[0], null))
        .hasStatus(HttpStatus.NOT_FOUND);

    // 완료 상태가 되면 closed
    call(admin, "PATCH", "/api/v1/table/" + table + "/" + id, Map.of("state", "closed"));
    assertThat(rows(token, "?state=closed")).containsExactly(id);
  }

  @Test
  void referenceQuestionCarriesDisplayFieldAndDefaultDisplay() {
    question(
        form,
        "who",
        "reference",
        50,
        map("reference_table", "sys_user", "default_value", "javascript:gs.getUserID()"));
    MvcTestResult def = call(admin, "GET", "/api/v1/portal/forms/" + formId, null);
    assertThat(def).as(body(def)).hasStatusOk();
    String who = "$.result.questions[?(@.name == 'who')]";
    assertThat((List<String>) JsonPath.read(body(def), who + ".reference_display"))
        .containsExactly("user_name");
    assertThat((List<String>) JsonPath.read(body(def), who + ".default_display"))
        .containsExactly("admin");
    // 참조가 아닌 질문에는 없다
    assertThat((Object) JsonPath.read(body(def), "$.result.questions[1].reference_display"))
        .isNull();
  }

  @Test
  void previewIsAdminOnlyIgnoresActiveAndUsesTheChosenLanguage() {
    call(
        admin,
        "PATCH",
        "/api/v1/table/sys_request_form/" + form,
        Map.of("active", false, "roles", "itil"));
    create(
        admin,
        "sys_translated",
        Map.of(
            "name", "sys_request_form",
            "element", "title",
            "value", "Report something",
            "language", "ko",
            "label", "신고하기"));
    String path = "/api/v1/portal/forms/preview/" + form;

    MvcTestResult en = call(admin, "GET", path + "?lang=en", null);
    assertThat(en).as(body(en)).hasStatusOk();
    assertThat((String) JsonPath.read(body(en), "$.result.title")).isEqualTo("Report something");
    assertThat((List<String>) JsonPath.read(body(en), "$.result.questions[*].name"))
        .containsExactly("intro", "summary", "urgency", "when", "note");
    MvcTestResult ko = call(admin, "GET", path + "?lang=ko", null);
    assertThat((String) JsonPath.read(body(ko), "$.result.title")).isEqualTo("신고하기");
    // 활성 언어가 아니면 기본 언어
    MvcTestResult other = call(admin, "GET", path + "?lang=zz", null);
    assertThat(other).as(body(other)).hasStatusOk();

    // 비활성 양식은 포털에 없고, admin이 아니면 미리보기도 404
    assertThat(call(admin, "GET", "/api/v1/portal/forms/" + formId, null))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(call(user("itil")[1], "GET", path, null)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(call(admin, "GET", "/api/v1/portal/forms/preview/not-a-uuid", null))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void answersAreCheckedAndNothingIsSavedOnError() {
    String token = user(null)[1];
    MvcTestResult r =
        submit(
            token,
            Map.of(
                "summary", "this is far too long for the question",
                "urgency", "9",
                "when", "tomorrow",
                "nope", "x"));
    assertThat(r).as(body(r)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(r), "$.code")).isEqualTo("VALIDATION_FAILED");
    assertThat((List<String>) JsonPath.read(body(r), "$.errors[*].field"))
        .containsExactlyInAnyOrder("summary", "urgency", "when", "nope");

    MvcTestResult missing = submit(token, Map.of("urgency", "1"));
    assertThat(missing).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((List<String>) JsonPath.read(body(missing), "$.errors[*].field"))
        .containsExactly("summary");
    assertThat(count(table)).isZero();
  }

  @Test
  void formsAreShownByRoleAndCreatePermissionComesFromTheTargetTable() {
    call(admin, "PATCH", "/api/v1/table/sys_request_form/" + form, Map.of("roles", "itil"));
    String plain = user(null)[1];
    String itil = user("itil")[1];
    assertThat(call(plain, "GET", "/api/v1/portal/forms/" + formId, null))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(submit(plain, Map.of("summary", "a"))).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(call(plain, "GET", "/api/v1/portal/forms", null).getResponse().getStatus())
        .isEqualTo(200);
    assertThat(submit(itil, Map.of("summary", "a"))).hasStatusOk();
    // 없는 양식·비활성 양식도 같은 404
    assertThat(call(itil, "GET", "/api/v1/portal/forms/no_such_form", null))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(call(itil, "GET", "/api/v1/portal/forms/Bad-Id", null))
        .hasStatus(HttpStatus.NOT_FOUND);

    // 양식이 보여도 대상 테이블에 만들 권한이 없으면 403이고 아무것도 남지 않는다
    String closed = "c_nocreate_" + suffix();
    create(admin, "sys_db_object", Map.of("name", closed, "label", closed));
    field(closed, "requester", "reference", Map.of("reference", "sys_user"));
    String f2 = "nocreate_" + suffix();
    create(
        admin,
        "sys_request_form",
        map(
            "form_id",
            f2,
            "title",
            "No create",
            "target_table",
            closed,
            "requester_field",
            "requester"));
    MvcTestResult denied =
        call(plain, "POST", "/api/v1/portal/forms/" + f2 + "/submit", Map.of("answers", Map.of()));
    assertThat(denied).as(body(denied)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(count(closed)).isZero();
  }

  @Test
  void submitScriptRunsAsTheSubmitterAndCanReject() {
    String script =
        """
        if (answers.note == 'stop') { gs.addErrorMessage('Not now'); current.setAbortAction(true); return; }
        current.setValue('description', form.form_id + ':' + answers.note);
        current.setValue('requester', null);
        if (answers.note == 'escalate') {
          var r = new Record('sys_user_has_role');
          r.setValue('user', gs.getUserID());
          r.setValue('role', '01a22bc4-4dbf-7297-986c-ba67ce52d1a8');
          r.insert();
        }
        """;
    call(admin, "PATCH", "/api/v1/table/sys_request_form/" + form, Map.of("script", script));
    String[] u = user(null);

    MvcTestResult ok = submit(u[1], Map.of("summary", "a", "note", "hello"));
    assertThat(ok).as(body(ok)).hasStatusOk();
    String id = JsonPath.read(body(ok), "$.result.sys_id");
    // 스크립트가 바꾼 값은 저장되고, 요청자는 바꿀 수 없다
    assertThat(
            sql(
                "SELECT description || '|' || requester::text FROM "
                    + table
                    + " WHERE sys_id = '"
                    + id
                    + "'"))
        .containsExactly(formId + ":hello|" + u[0]);

    MvcTestResult stop = submit(u[1], Map.of("summary", "b", "note", "stop"));
    assertThat(stop).as(body(stop)).hasStatus(HttpStatus.CONFLICT);
    assertThat((String) JsonPath.read(body(stop), "$.code")).isEqualTo("RECORD_ABORTED");
    assertThat(body(stop)).contains("Not now");

    // 제출자 권한이라 Role을 스스로 줄 수 없고, 실패하면 아무것도 저장하지 않는다
    MvcTestResult esc = submit(u[1], Map.of("summary", "c", "note", "escalate"));
    assertThat(esc.getResponse().getStatus()).as(body(esc)).isGreaterThanOrEqualTo(400);
    assertThat(count(table)).isEqualTo(1);
    assertThat(sql("SELECT count(*)::text FROM sys_user_has_role WHERE \"user\" = '" + u[0] + "'"))
        .containsExactly("0");
  }

  // ---------------------------------------------------------------- 저장 검사

  @Test
  void definitionsAreCheckedWhenSaved() {
    assertField(
        post(
            admin,
            "sys_request_form",
            map(
                "form_id",
                "f_" + suffix(),
                "title",
                "t",
                "target_table",
                "sys_user",
                "requester_field",
                "manager")),
        "target_table");
    assertField(
        post(
            admin,
            "sys_request_form",
            map(
                "form_id",
                "f_" + suffix(),
                "title",
                "t",
                "target_table",
                table,
                "requester_field",
                "short_description")),
        "requester_field");
    assertField(
        post(
            admin,
            "sys_request_form",
            map(
                "form_id",
                "Bad Id",
                "title",
                "t",
                "target_table",
                table,
                "requester_field",
                "requester")),
        "form_id");
    assertField(
        post(
            admin,
            "sys_request_form",
            map(
                "form_id",
                "f_" + suffix(),
                "title",
                "t",
                "target_table",
                table,
                "requester_field",
                "requester",
                "closed_states",
                "a^b")),
        "closed_states");
    // 질문: 타입이 맞지 않는 필드, 이미 쓰는 필드, 요청자 필드, 안내 문구의 필드, 잘못된 선택지·동적 기본값
    assertField(
        post(admin, "sys_request_question", q(form, "x1", "boolean", map("field", "hours"))),
        "field");
    assertField(
        post(
            admin,
            "sys_request_question",
            q(form, "x2", "string", map("field", "short_description"))),
        "field");
    assertField(
        post(
            admin,
            "sys_request_question",
            q(form, "x3", "reference", map("reference_table", "sys_user", "field", "requester"))),
        "field");
    assertField(
        post(admin, "sys_request_question", q(form, "x4", "label", map("field", "description"))),
        "field");
    assertField(
        post(
            admin,
            "sys_request_question",
            q(form, "x5", "choice", map("choices", "[{\"value\":\"\"}]"))),
        "choices");
    assertField(
        post(
            admin,
            "sys_request_question",
            q(form, "x6", "string", map("default_value", "javascript:gs.getUser()"))),
        "default_value");
    assertThat(post(admin, "sys_request_question", q(form, "x7", "integer", map("field", "hours"))))
        .hasStatus(HttpStatus.CREATED);
    // 바로가기: /portal·/p/만
    for (String bad :
        List.of(
            "https://evil.example",
            "javascript:alert(1)",
            "//evil.example",
            "/app/home",
            "/p//x")) {
      assertField(post(admin, "sys_portal_link", map("title", "t", "url", bad)), "url");
    }
    assertThat(post(admin, "sys_portal_link", map("title", "t", "url", "/p/help_page?x=1")))
        .hasStatus(HttpStatus.CREATED);
    // 제출 스크립트 구문 검사
    MvcTestResult syntax =
        call(admin, "PATCH", "/api/v1/table/sys_request_form/" + form, Map.of("script", "if ("));
    assertThat(syntax.getResponse().getStatus()).as(body(syntax)).isEqualTo(422);
  }

  @Test
  void definitionsAreAdminOnlyAndCapturedButSubmissionsAreNot() {
    String token = user("itil")[1];
    for (String t :
        List.of(
            "sys_request_form",
            "sys_request_question",
            "sys_request_category",
            "sys_portal_link")) {
      MvcTestResult r = call(token, "GET", "/api/v1/table/" + t, null);
      if (r.getResponse().getStatus() == 200) {
        assertThat((List<?>) JsonPath.read(body(r), "$.result")).as(t).isEmpty();
      } else {
        assertThat(r.getResponse().getStatus()).as(t).isEqualTo(403);
      }
      assertThat(
              call(token, "POST", "/api/v1/table/" + t, Map.of("title", "x"))
                  .getResponse()
                  .getStatus())
          .as(t)
          .isIn(403, 400);
    }

    String set = create(admin, "sys_update_set", Map.of("name", "Portal " + suffix()));
    assertThat(call(admin, "PUT", "/api/v1/updateset/current", Map.of("sysId", set))).hasStatusOk();
    String f =
        create(
            admin,
            "sys_request_form",
            map(
                "form_id",
                "cap_" + suffix(),
                "title",
                "Captured",
                "target_table",
                table,
                "requester_field",
                "requester"));
    String record =
        JsonPath.read(
            body(
                call(
                    admin,
                    "POST",
                    "/api/v1/portal/forms/" + formId + "/submit",
                    Map.of("answers", Map.of("summary", "s")))),
            "$.result.sys_id");
    assertThat(
            sql(
                "SELECT target_sys_id::text FROM sys_update_entry WHERE update_set = '"
                    + set
                    + "' AND table_name = 'sys_request_form'"))
        .containsExactly(f);
    assertThat(
            sql(
                "SELECT count(*)::text FROM sys_update_entry WHERE target_sys_id = '"
                    + record
                    + "'"))
        .containsExactly("0");
  }

  // ---------------------------------------------------------------- 홈·격리

  @Test
  void homeShowsVisibleLinksCategoriesAndRecentRequests() {
    String cat =
        create(
            admin, "sys_request_category", map("title", "Hardware " + suffix(), "icon", "laptop"));
    call(admin, "PATCH", "/api/v1/table/sys_request_form/" + form, Map.of("category", cat));
    String open = "Open " + suffix();
    String itilOnly = "Itil " + suffix();
    create(admin, "sys_portal_link", map("title", open, "url", "/portal/requests"));
    create(
        admin, "sys_portal_link", map("title", itilOnly, "url", "/p/itil_page", "roles", "itil"));
    String token = user(null)[1];
    submit(token, Map.of("summary", "home"));

    MvcTestResult home = call(token, "GET", "/api/v1/portal/home", null);
    assertThat(home).as(body(home)).hasStatusOk();
    List<String> links = JsonPath.read(body(home), "$.result.links[*].title");
    assertThat(links).contains(open).doesNotContain(itilOnly);
    assertThat(
            (List<String>)
                JsonPath.read(
                    body(home), "$.result.categories[?(@.sys_id == '" + cat + "')].form_count"))
        .hasSize(1);
    assertThat((List<String>) JsonPath.read(body(home), "$.result.requests[*].number")).hasSize(1);
    assertThat(
            (List<String>)
                JsonPath.read(
                    body(call(token, "GET", "/api/v1/portal/forms?category=" + cat, null)),
                    "$.result[*].form_id"))
        .containsExactly(formId);
  }

  @Test
  void otherTenantsCannotSeeTheForm() {
    String other = TestLogin.bearer(mvc, OTHER, "admin", OTHER_PASSWORD);
    assertThat(call(other, "GET", "/api/v1/portal/forms/" + formId, null))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(
            call(
                other,
                "POST",
                "/api/v1/portal/forms/" + formId + "/submit",
                Map.of("answers", Map.of("summary", "x"))))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(call(mvcAnonymous(), "GET", "/api/v1/portal/home", null))
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  // ---------------------------------------------------------------- 도구

  private MvcTestResult submit(String token, Map<String, Object> answers) {
    return call(
        token, "POST", "/api/v1/portal/forms/" + formId + "/submit", Map.of("answers", answers));
  }

  private List<String> rows(String token, String query) {
    MvcTestResult r = call(token, "GET", "/api/v1/portal/requests" + query, null);
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result.rows[*].sys_id");
  }

  private void question(
      String form, String name, String type, int order, Map<String, Object> extra) {
    Map<String, Object> v = q(form, name, type, extra);
    v.put("order", order);
    create(admin, "sys_request_question", v);
  }

  private static Map<String, Object> q(
      String form, String name, String type, Map<String, Object> extra) {
    Map<String, Object> v = new HashMap<>(extra);
    v.put("form", form);
    v.put("name", name);
    v.put("label", name);
    v.put("type", type);
    return v;
  }

  private void field(String t, String element, String type, Map<String, Object> extra) {
    Map<String, Object> v = new HashMap<>(extra);
    v.put("name", t);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    create(admin, "sys_dictionary", v);
  }

  private void acl(String sec, String t, String op, String condition) {
    Map<String, Object> v = map("name", t, "type", "record", "operation", op, "active", true);
    if (condition != null) {
      v.put("condition", condition);
    }
    create(sec, "sys_security_acl", v);
  }

  private String securityAdmin() {
    String sec = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    assertThat(
            call(sec, "POST", "/api/v1/auth/elevate", Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    return sec;
  }

  /** {sys_id, 토큰} */
  private String[] user(String role) {
    String name = "pu_" + suffix();
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    if (role != null) {
      String roleId =
          sql("SELECT sys_id::text FROM sys_user_role WHERE name = '" + role + "'").getFirst();
      create(admin, "sys_user_has_role", Map.of("user", id, "role", roleId));
    }
    return new String[] {id, TestLogin.bearer(mvc, DEMO, name, PASSWORD)};
  }

  private long count(String t) {
    return Long.parseLong(sql("SELECT count(*)::text FROM " + t).getFirst());
  }

  private List<String> sql(String query) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(query).query(String.class).list());
  }

  private static void assertField(MvcTestResult r, String field) {
    assertThat(r).as(body(r)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((List<String>) JsonPath.read(body(r), "$.errors[*].field"))
        .as(body(r))
        .contains(field);
  }

  private MvcTestResult post(String token, String t, Map<String, Object> values) {
    return call(token, "POST", "/api/v1/table/" + t, values);
  }

  private String create(String token, String t, Map<String, Object> values) {
    MvcTestResult r = post(token, t, values);
    assertThat(r.getResponse().getStatus()).as(t + " " + body(r)).isEqualTo(201);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private static String mvcAnonymous() {
    return null;
  }

  private MvcTestResult call(String token, String method, String uri, Object payload) {
    var request = mvc.method(HttpMethod.valueOf(method)).uri(uri);
    if (token != null) {
      request = request.header("Authorization", token);
    }
    if (payload != null) {
      request =
          request.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(payload));
    }
    return request.exchange();
  }

  private static Map<String, Object> map(Object... kv) {
    Map<String, Object> m = new HashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
