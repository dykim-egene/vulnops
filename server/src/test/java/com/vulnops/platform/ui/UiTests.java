package com.vulnops.platform.ui;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-08 §12 / P-09 §6 M5.1 인수 조건 (서버). */
class UiTests extends AbstractIntegrationTest {

  private static final String PASSWORD = "ui-user-pw-1";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired TenantProvisioner provisioner;

  private String admin;
  private String secAdmin;

  @BeforeEach
  void login() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
  }

  // ---------------------------------------------------------------- 범용 렌더러

  @Test
  void newTableWithModuleRendersAutoListAndFormWithoutCode() {
    String table = fiveFieldTable();
    String app = create(admin, "sys_app_application", Map.of("title", "UI test " + table));
    create(
        admin,
        "sys_app_module",
        Map.of(
            "title",
            "목록",
            "application",
            app,
            "link_type",
            "LIST",
            "name",
            table,
            "filter",
            "flag=true"));

    MvcTestResult nav = get("/api/v1/ui/navigator", admin);
    assertThat(nav).hasStatusOk();
    List<String> urls = JsonPath.read(body(nav), "$.result.applications[*].modules[*].url");
    assertThat(urls).contains("/app/" + table + "/list?query=flag%3Dtrue");

    MvcTestResult list = get("/api/v1/ui/list/" + table, admin);
    assertThat(list).hasStatusOk();
    List<String> columns = JsonPath.read(body(list), "$.result.columns[*].field");
    assertThat(columns).containsExactly("title", "flag", "owner", "state", "due", "sys_updated_on");
    assertThat((String) JsonPath.read(body(list), "$.result.view")).isEqualTo("default");
    assertThat((String) JsonPath.read(body(list), "$.result.default_order"))
        .isEqualTo("ORDERBYDESCsys_updated_on");
    assertThat((Boolean) JsonPath.read(body(list), "$.result.permissions.create")).isTrue();
    List<String> filterFields = JsonPath.read(body(list), "$.result.filter_fields[*].field");
    assertThat(filterFields).contains("title", "state", "owner");

    MvcTestResult form = get("/api/v1/ui/form/" + table, admin);
    assertThat(form).hasStatusOk();
    assertThat((String) JsonPath.read(body(form), "$.result.resolved_from")).isEqualTo("auto");
    List<String> main = JsonPath.read(body(form), "$.result.layout.sections[0].elements[*].field");
    assertThat(main).containsExactly("due", "flag", "owner", "state", "title");
    List<String> sys = JsonPath.read(body(form), "$.result.layout.sections[1].elements[*].field");
    assertThat(sys)
        .containsExactly("sys_created_on", "sys_created_by", "sys_updated_on", "sys_updated_by");
    assertThat((String) JsonPath.read(body(form), "$.result.fields.state.type"))
        .isEqualTo("choice");
    List<String> choiceValues = JsonPath.read(body(form), "$.result.fields.state.choices[*].value");
    assertThat(choiceValues).containsExactly("open", "closed");
    assertThat((String) JsonPath.read(body(form), "$.result.fields.owner.reference"))
        .isEqualTo("sys_user");
    assertThat((String) JsonPath.read(body(form), "$.result.fields.owner.reference_display"))
        .isEqualTo("user_name");
    assertThat((Boolean) JsonPath.read(body(form), "$.result.fields.sys_created_on.read_only"))
        .isTrue();
    assertThat((Boolean) JsonPath.read(body(form), "$.result.permissions.write")).isFalse();
    assertThat((Boolean) JsonPath.read(body(form), "$.result.tabs.history")).isFalse();

    String id = create(admin, table, Map.of("title", "a", "state", "open", "flag", true));
    MvcTestResult edit = get("/api/v1/ui/form/" + table + "?sys_id=" + id, admin);
    assertThat((Boolean) JsonPath.read(body(edit), "$.result.permissions.write")).isTrue();
    assertThat((Boolean) JsonPath.read(body(edit), "$.result.permissions.delete")).isTrue();
    assertThat((Boolean) JsonPath.read(body(edit), "$.result.tabs.history")).isTrue();
    assertThat(get("/api/v1/ui/form/" + table + "?sys_id=" + UUID.randomUUID(), admin))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(get("/api/v1/ui/form/x_missing_table", admin)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void formLayoutFallsBackToDefaultViewAndParentTable() {
    String parent = uniqueName("c_uip");
    create(
        admin, "sys_db_object", Map.of("name", parent, "label", "Parent", "is_extendable", true));
    addField(parent, "title", "string");
    addField(parent, "note", "string");
    String child = uniqueName("c_uic");
    create(
        admin,
        "sys_db_object",
        Map.of(
            "name",
            child,
            "label",
            "Child",
            "super_class",
            sysIdOf("sys_db_object", "name=" + parent)));
    create(
        admin,
        "sys_ui_form",
        Map.of(
            "table", parent,
            "view", defaultView(),
            "layout", layout(List.of(Map.of("field", "note")))));

    MvcTestResult form = get("/api/v1/ui/form/" + child + "?view=no_such_view", admin);
    assertThat(form).hasStatusOk();
    assertThat((String) JsonPath.read(body(form), "$.result.view")).isEqualTo("default");
    assertThat((String) JsonPath.read(body(form), "$.result.resolved_from"))
        .isEqualTo(parent + "/default");
    List<String> fields =
        JsonPath.read(body(form), "$.result.layout.sections[0].elements[*].field");
    assertThat(fields).containsExactly("note");

    // 다른 뷰에 자기 레이아웃이 생기면 그 뷰에서만 쓴다
    String view = create(admin, "sys_ui_view", Map.of("name", uniqueName("v")));
    String viewName =
        JsonPath.read(body(get("/api/v1/table/sys_ui_view/" + view, admin)), "$.result.name");
    create(
        admin,
        "sys_ui_form",
        Map.of("table", child, "view", view, "layout", layout(List.of(Map.of("field", "title")))));
    MvcTestResult own = get("/api/v1/ui/form/" + child + "?view=" + viewName, admin);
    assertThat((String) JsonPath.read(body(own), "$.result.resolved_from"))
        .isEqualTo(child + "/" + viewName);
  }

  @Test
  void invalidUiMetadataIsRejected() {
    String table = fiveFieldTable();
    MvcTestResult unknownField =
        post(
            "/api/v1/table/sys_ui_form",
            admin,
            Map.of(
                "table",
                table,
                "view",
                defaultView(),
                "layout",
                layout(
                    List.of(
                        Map.of("field", "nope"),
                        Map.of("field", "title"),
                        Map.of("field", "title")))));
    assertThat(unknownField).hasStatus(HttpStatus.BAD_REQUEST);
    List<String> errorFields = JsonPath.read(body(unknownField), "$.errors[*].field");
    assertThat(errorFields).containsOnly("layout").hasSize(2);
    assertThat(body(unknownField))
        .contains("sections[0].elements[0]")
        .contains("sections[0].elements[2]");

    Map<String, Object> badKey = new LinkedHashMap<>();
    badKey.put("version", 1);
    badKey.put("sections", List.of(Map.of("id", "main", "columns", 3, "elements", List.of())));
    badKey.put("onload", "alert(1)");
    assertThat(
            post(
                "/api/v1/table/sys_ui_form",
                admin,
                Map.of("table", table, "view", defaultView(), "layout", badKey)))
        .hasStatus(HttpStatus.BAD_REQUEST);

    assertThat(
            post(
                "/api/v1/table/sys_ui_list",
                admin,
                Map.of(
                    "table",
                    table,
                    "view",
                    defaultView(),
                    "columns",
                    List.of(Map.of("field", "owner.nope")))))
        .hasStatus(HttpStatus.BAD_REQUEST);
    String app = create(admin, "sys_app_application", Map.of("title", "bad"));
    assertThat(
            post(
                "/api/v1/table/sys_app_module",
                admin,
                Map.of(
                    "title", "x", "application", app, "link_type", "LIST", "name", "x_no_table")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(
            post(
                "/api/v1/table/sys_app_module",
                admin,
                Map.of(
                    "title",
                    "x",
                    "application",
                    app,
                    "link_type",
                    "URL",
                    "query",
                    "javascript:alert(1)")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    // 호스트 없는 URL은 메뉴에 나타나지 않으므로 저장 단계에서 막는다
    assertThat(
            post(
                "/api/v1/table/sys_app_module",
                admin,
                Map.of("title", "x", "application", app, "link_type", "URL", "query", "https://")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    // 정렬 필드 오타·정렬 불가 필드는 거부, 여러 키·dot-walk는 허용
    String orderTable = fiveFieldTable();
    for (String bad : List.of("ORDERBYDESCtitlee", "ORDERBYtitle^ORDERBYowner.password_hash")) {
      MvcTestResult badOrder =
          (post(
              "/api/v1/table/sys_ui_list",
              admin,
              Map.of(
                  "table",
                  orderTable,
                  "view",
                  defaultView(),
                  "columns",
                  List.of(Map.of("field", "title")),
                  "default_order",
                  bad)));
      assertThat(badOrder.getResponse().getStatus()).as(bad).isEqualTo(400);
      List<String> badFields = JsonPath.read(body(badOrder), "$.errors[*].field");
      assertThat(badFields).as(bad).containsExactly("default_order");
    }
    MvcTestResult goodOrder =
        post(
            "/api/v1/table/sys_ui_list",
            admin,
            Map.of(
                "table",
                orderTable,
                "view",
                defaultView(),
                "columns",
                List.of(Map.of("field", "title")),
                "default_order",
                "ORDERBYstate^ORDERBYDESCowner.user_name"));
    assertThat(goodOrder).hasStatus(HttpStatus.CREATED);
    // 클라이언트 /\s/와 같은 공백 범위
    assertThat(UserDataWriteHook.isAppPath("/app/x\u00A0list")).isFalse();
    assertThat(UserDataWriteHook.isAppPath("/app/x\uFEFFlist")).isFalse();
    assertThat(UserDataWriteHook.isAppPath("/app/x/list")).isTrue();
    // UI 페이지 (P-20 §3)
    assertThat(UserDataWriteHook.isAppPath("/p/notice?id=1")).isTrue();
    for (String bad : List.of("/p", "/page/x", "/p//evil.example", "/p/a b", "/p/a\\b", "/login")) {
      assertThat(UserDataWriteHook.isAppPath(bad)).as(bad).isFalse();
    }
    // 포털 (P-15 §B.3)
    for (String good : List.of("/portal", "/portal/requests", "/portal?x=1")) {
      assertThat(UserDataWriteHook.isAppPath(good)).as(good).isTrue();
    }
    for (String bad : List.of("/portalx", "/portal//evil.example", "/portal/a b")) {
      assertThat(UserDataWriteHook.isAppPath(bad)).as(bad).isFalse();
    }
    create(
        admin,
        "sys_app_module",
        Map.of("title", "page", "application", app, "link_type", "URL", "query", "/p/notice?id=1"));
    create(admin, "sys_ui_bookmark", Map.of("title", "page", "url", "/p/notice?id=1"));
    // LIST인데 테이블 이름이 없으면 500이 아니라 400 + name 필드 오류
    MvcTestResult noName =
        post(
            "/api/v1/table/sys_app_module",
            admin,
            Map.of("title", "x", "application", app, "link_type", "LIST"));
    assertThat(noName).hasStatus(HttpStatus.BAD_REQUEST);
    List<String> noNameErrors = JsonPath.read(body(noName), "$.errors[*].field");
    assertThat(noNameErrors).contains("name");
    assertThat(post("/api/v1/table/sys_ui_view", admin, Map.of("name", "Bad-Name")))
        .hasStatus(HttpStatus.BAD_REQUEST);

    Map<String, Object> field = fieldValues(table, "extra", "string");
    field.put("attributes", "widget=table_name,onclick=x");
    MvcTestResult attr = post("/api/v1/table/sys_dictionary", admin, field);
    assertThat(attr).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(attr), "$.errors[0].field")).isEqualTo("attributes");
    field.put("attributes", "widget=table_name");
    create(admin, "sys_dictionary", field);
    MvcTestResult form = get("/api/v1/ui/form/" + table, admin);
    assertThat((String) JsonPath.read(body(form), "$.result.fields.extra.attributes.widget"))
        .isEqualTo("table_name");
  }

  @Test
  void fieldAclShapesBundleAndDeleteButton() {
    String table = fiveFieldTable();
    acl(table, "record", "read", List.of("itil"), null);
    acl(table, "record", "write", List.of("itil"), null);
    acl(table + ".due", "field", "write", List.of("admin"), null);
    acl(table + ".owner", "field", "read", List.of("admin"), null);
    String id = create(admin, table, Map.of("title", "r"));
    String itil = itilUser();

    MvcTestResult form = get("/api/v1/ui/form/" + table + "?sys_id=" + id, itil);
    assertThat(form).hasStatusOk();
    assertThat((Boolean) JsonPath.read(body(form), "$.result.fields.due.read_only")).isTrue();
    assertThat((Boolean) JsonPath.read(body(form), "$.result.fields.due.can_write")).isFalse();
    assertThat((Boolean) JsonPath.read(body(form), "$.result.fields.title.can_write")).isTrue();
    assertThat(body(form)).doesNotContain("\"owner\"");
    assertThat((Boolean) JsonPath.read(body(form), "$.result.permissions.write")).isTrue();
    assertThat((Boolean) JsonPath.read(body(form), "$.result.permissions.delete")).isFalse();

    MvcTestResult list = get("/api/v1/ui/list/" + table, itil);
    List<String> columns = JsonPath.read(body(list), "$.result.columns[*].field");
    assertThat(columns).doesNotContain("owner");
    List<String> filters = JsonPath.read(body(list), "$.result.filter_fields[*].field");
    assertThat(filters).doesNotContain("owner");
    assertThat((Boolean) JsonPath.read(body(list), "$.result.permissions.delete")).isFalse();

    // 읽을 수 없는 필드는 기본 정렬에서도 빠진다 (그대로면 행 조회가 400)
    create(
        admin,
        "sys_ui_list",
        Map.of(
            "table",
            table,
            "view",
            defaultView(),
            "columns",
            List.of(Map.of("field", "title")),
            "default_order",
            "ORDERBYowner^ORDERBYDESCtitle"));
    MvcTestResult ordered = get("/api/v1/ui/list/" + table, itil);
    assertThat((String) JsonPath.read(body(ordered), "$.result.default_order"))
        .isEqualTo("ORDERBYDESCtitle");
    assertThat(
            (String)
                JsonPath.read(
                    body(get("/api/v1/ui/list/" + table, admin)), "$.result.default_order"))
        .isEqualTo("ORDERBYowner^ORDERBYDESCtitle");
    assertThat(get("/api/v1/table/" + table + "?query=ORDERBYDESCtitle", itil)).hasStatusOk();

    // 읽기 권한이 없는 테이블은 403
    String other = fiveFieldTable();
    assertThat(get("/api/v1/ui/form/" + other, itil)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(get("/api/v1/ui/list/" + other, itil)).hasStatus(HttpStatus.FORBIDDEN);
  }

  @Test
  void tableApiViewReturnsLayoutFieldsOnlyAndDotWalk() {
    String table = fiveFieldTable();
    String adminId = sysIdOf("sys_user", "user_name=admin");
    String id = create(admin, table, Map.of("title", "v", "owner", adminId, "flag", true));
    create(
        admin,
        "sys_ui_list",
        Map.of(
            "table",
            table,
            "view",
            defaultView(),
            "columns",
            List.of(Map.of("field", "title"), Map.of("field", "owner.user_name"))));
    create(
        admin,
        "sys_ui_form",
        Map.of(
            "table",
            table,
            "view",
            defaultView(),
            "layout",
            layout(List.of(Map.of("field", "flag")))));

    MvcTestResult list = get("/api/v1/table/" + table + "?view=default", admin);
    assertThat(list).hasStatusOk();
    Map<String, Object> row = JsonPath.read(body(list), "$.result[0]");
    assertThat(row).containsOnlyKeys("title", "owner.user_name", "sys_id");
    assertThat(row.get("owner.user_name")).isEqualTo("admin");

    MvcTestResult one = get("/api/v1/table/" + table + "/" + id + "?view=default", admin);
    Map<String, Object> rec = JsonPath.read(body(one), "$.result");
    // sys_class_name은 상속 테이블에만 있다
    assertThat(rec).containsOnlyKeys("flag", "sys_id", "sys_mod_count");

    MvcTestResult walk =
        get("/api/v1/table/" + table + "/" + id + "?fields=owner.name&display_value=all", admin);
    assertThat((String) JsonPath.read(body(walk), "$.result['owner.name'].value")).isNotNull();

    // 끝이 참조인 dot-walk도 직접 필드와 같은 모양 (link 포함). 여러 행은 단계마다 일괄 조회
    Map<String, Object> parentRef = fieldValues(table, "parent", "reference");
    parentRef.put("reference", table);
    create(admin, "sys_dictionary", parentRef);
    String child1 = create(admin, table, Map.of("title", "c1", "parent", id));
    create(admin, table, Map.of("title", "c2", "parent", child1));
    MvcTestResult refWalk =
        get(
            "/api/v1/table/"
                + table
                + "?fields=title,parent.owner,parent.parent.title&display_value=all"
                + "&query=parentISNOTEMPTY^ORDERBYtitle",
            admin);
    assertThat(refWalk).hasStatusOk();
    assertThat((String) JsonPath.read(body(refWalk), "$.result[0]['parent.owner'].link"))
        .isEqualTo("/api/v1/table/sys_user/" + adminId);
    assertThat((String) JsonPath.read(body(refWalk), "$.result[0]['parent.owner'].value"))
        .isEqualTo(adminId);
    Map<String, Object> first = JsonPath.read(body(refWalk), "$.result[0]");
    assertThat(first).doesNotContainKey("parent.parent.title");
    assertThat((String) JsonPath.read(body(refWalk), "$.result[1]['parent.parent.title'].value"))
        .isEqualTo("v");

    // 한 페이지에서 서로 다른 참조 대상이 많아도(일괄 조회 여러 번) Encoded Query 길이 제한에 걸리지 않는다
    String prev = id;
    for (int i = 0; i < 230; i++) {
      prev = create(admin, table, Map.of("title", "chain" + i, "parent", prev));
    }
    MvcTestResult many =
        get(
            "/api/v1/table/"
                + table
                + "?fields=title,parent.title&limit=1000&query=titleSTARTSWITHchain",
            admin);
    assertThat(many).hasStatusOk();
    List<String> parents = JsonPath.read(body(many), "$.result[*]['parent.title']");
    assertThat(parents).hasSize(230).contains("v", "chain228");

    assertThat(get("/api/v1/table/" + table + "?fields=owner.password_hash", admin))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(get("/api/v1/table/" + table + "?fields=title.x", admin))
        .hasStatus(HttpStatus.BAD_REQUEST);

    // 리스트 번들: sys_ui_list 컬럼, dot-walk 라벨
    MvcTestResult bundle = get("/api/v1/ui/list/" + table, admin);
    List<String> columns = JsonPath.read(body(bundle), "$.result.columns[*].field");
    assertThat(columns).containsExactly("title", "owner.user_name");
  }

  @Test
  void personalListLayoutOverridesViewLayoutForOwnerOnly() {
    String table = fiveFieldTable();
    acl(table, "record", "read", List.of("itil"), null);
    String itil = itilUser();
    String other = itilUser();
    String personal =
        create(
            itil,
            "sys_ui_list_user",
            Map.of(
                "table",
                table,
                "view",
                defaultView(),
                "columns",
                List.of(Map.of("field", "state")),
                "page_size",
                50));
    MvcTestResult mine = get("/api/v1/ui/list/" + table, itil);
    List<String> columns = JsonPath.read(body(mine), "$.result.columns[*].field");
    assertThat(columns).containsExactly("state");
    assertThat((Integer) JsonPath.read(body(mine), "$.result.page_size")).isEqualTo(50);
    assertThat((Boolean) JsonPath.read(body(mine), "$.result.personalized")).isTrue();

    MvcTestResult theirs = get("/api/v1/ui/list/" + table, other);
    assertThat((Boolean) JsonPath.read(body(theirs), "$.result.personalized")).isFalse();
    // Table API view는 개인 설정을 보지 않는다
    MvcTestResult view = get("/api/v1/table/" + table + "?view=default", itil);
    assertThat(view).hasStatusOk();
    assertThat(get("/api/v1/table/sys_ui_list_user/" + personal, other))
        .hasStatus(HttpStatus.NOT_FOUND);

    // 저장 뒤 비활성화된 필드가 컬럼에 남아 있어도, 다른 값만 바꾸는 수정은 막지 않는다
    create(
        admin,
        "sys_ui_list",
        Map.of(
            "table",
            table,
            "view",
            defaultView(),
            "columns",
            List.of(Map.of("field", "title")),
            "default_order",
            "ORDERBYstate^ORDERBYtitle"));
    String stateField = sysIdOf("sys_dictionary", "name=" + table + "^element=state");
    assertThat(patch("sys_dictionary/" + stateField, admin, Map.of("active", false))).hasStatusOk();
    assertThat(patch("sys_ui_list_user/" + personal, itil, Map.of("page_size", 30))).hasStatusOk();
    // 비활성화된 필드는 기본 정렬에서도 빠진다 (그대로 보내면 그 리스트의 모든 행 조회가 400)
    assertThat(
            (String)
                JsonPath.read(
                    body(get("/api/v1/ui/list/" + table, other)), "$.result.default_order"))
        .isEqualTo("ORDERBYtitle");
    // 컬럼을 바꾸는 수정은 여전히 검사한다
    assertThat(
            patch(
                "sys_ui_list_user/" + personal,
                itil,
                Map.of("columns", List.of(Map.of("field", "state")))))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  // ---------------------------------------------------------------- 메뉴

  @Test
  void navigatorAppliesRoleRulesAndHidesEmptyApplications() {
    String app =
        create(admin, "sys_app_application", Map.of("title", "Role app", "roles", "admin"));
    create(
        admin,
        "sys_app_module",
        Map.of("title", "Admin only", "application", app, "link_type", "HOMEPAGE"));
    String overrideId =
        create(
            admin,
            "sys_app_module",
            Map.of(
                "title",
                "For itil",
                "application",
                app,
                "link_type",
                "HOMEPAGE",
                "roles",
                "itil",
                "override_menu_roles",
                true));
    String open = create(admin, "sys_app_application", Map.of("title", "Open app"));
    create(
        admin,
        "sys_app_module",
        Map.of("title", "Sep", "application", open, "link_type", "SEPARATOR"));
    create(
        admin,
        "sys_app_module",
        Map.of("title", "Inactive", "application", open, "link_type", "HOMEPAGE", "active", false));
    String itil = itilUser();

    String forItil = body(get("/api/v1/ui/navigator", itil));
    List<String> moduleIds = JsonPath.read(forItil, "$.result.applications[*].modules[*].sys_id");
    assertThat(moduleIds).contains(overrideId);
    List<String> titles = JsonPath.read(forItil, "$.result.applications[*].modules[*].title");
    assertThat(titles).doesNotContain("Admin only", "Inactive", "Tables");
    List<String> apps = JsonPath.read(forItil, "$.result.applications[*].title");
    assertThat(apps).doesNotContain("Open app", "System Definition");

    String forAdmin = body(get("/api/v1/ui/navigator", admin));
    List<String> adminTitles = JsonPath.read(forAdmin, "$.result.applications[*].modules[*].title");
    assertThat(adminTitles).contains("Admin only", "For itil", "Tables");
  }

  @Test
  void menuChangesAreCapturedButUserDataIsNot() {
    long before = updateEntries();
    String app = create(admin, "sys_app_application", Map.of("title", "Captured"));
    assertThat(updateEntries()).isEqualTo(before + 1);
    long afterMenu = updateEntries();
    create(admin, "sys_ui_bookmark", Map.of("title", "b", "url", "/app/home"));
    create(
        admin,
        "sys_ui_navigator_history",
        Map.of("title", "h", "url", "/app/home", "visited_on", "2026-12-02T00:00:00Z"));
    assertThat(updateEntries()).isEqualTo(afterMenu);
    assertThat(app).isNotNull();
  }

  @Test
  void menuIsIsolatedPerTenant() {
    String other = "ui" + UUID.randomUUID().toString().substring(0, 8);
    provisioner.provision(TenantKey.of(other), "UI other", "ui-other-admin-pw-1");
    String otherAdmin = TestLogin.bearer(mvc, other, "admin", "ui-other-admin-pw-1");
    String app = create(admin, "sys_app_application", Map.of("title", "Demo only menu"));
    create(
        admin,
        "sys_app_module",
        Map.of("title", "Demo only", "application", app, "link_type", "HOMEPAGE"));
    assertThat(body(get("/api/v1/ui/navigator", admin))).contains("Demo only menu");
    assertThat(body(get("/api/v1/ui/navigator", otherAdmin)))
        .doesNotContain("Demo only menu")
        .contains("System Definition");
  }

  // ---------------------------------------------------------------- 사용자 데이터

  @Test
  void bookmarksAreForcedToOwnerAndHiddenFromOthers() {
    String itil = itilUser();
    String other = itilUser();
    String otherId = userId(other);
    String b =
        create(
            itil, "sys_ui_bookmark", Map.of("title", "mine", "url", "/app/home", "user", otherId));
    MvcTestResult read = get("/api/v1/table/sys_ui_bookmark/" + b, itil);
    assertThat(read).hasStatusOk();
    assertThat((String) JsonPath.read(body(read), "$.result.user")).isEqualTo(userId(itil));
    assertThat(get("/api/v1/table/sys_ui_bookmark/" + b, other)).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(total(get("/api/v1/table/sys_ui_bookmark", other))).isZero();
    assertThat(patch("sys_ui_bookmark/" + b, other, Map.of("title", "x")))
        .hasStatus(HttpStatus.FORBIDDEN);

    MvcTestResult handOver = patch("sys_ui_bookmark/" + b, itil, Map.of("user", otherId));
    assertThat(handOver).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat((String) JsonPath.read(body(handOver), "$.errors[0].field")).isEqualTo("user");

    for (String url :
        List.of(
            "https://evil.example",
            "//evil.example/app/",
            "/app/a\\b",
            "javascript:alert(1)",
            "/app/x y")) {
      MvcTestResult bad =
          post("/api/v1/table/sys_ui_bookmark", itil, Map.of("title", "bad", "url", url));
      assertThat(bad).as(url).hasStatus(HttpStatus.BAD_REQUEST);
      assertThat((String) JsonPath.read(body(bad), "$.errors[0].field")).isEqualTo("url");
    }
    assertThat(delete("sys_ui_bookmark/" + b, itil)).hasStatus(HttpStatus.NO_CONTENT);
  }

  @Test
  void historyKeepsLatestHundredPerUser() {
    String itil = itilUser();
    for (int i = 0; i < UserDataWriteHook.HISTORY_LIMIT + 2; i++) {
      create(
          itil,
          "sys_ui_navigator_history",
          Map.of(
              "title",
              "p" + i,
              "url",
              "/app/home?i=" + i,
              "visited_on",
              String.format("2026-12-02T00:%02d:%02dZ", i / 60, i % 60)));
    }
    MvcTestResult all =
        get("/api/v1/table/sys_ui_navigator_history?limit=200&query=ORDERBYvisited_on", itil);
    assertThat(total(all)).isEqualTo(UserDataWriteHook.HISTORY_LIMIT);
    assertThat((String) JsonPath.read(body(all), "$.result[0].title")).isEqualTo("p2");
  }

  @Test
  void usersCanOnlyWriteTheirOwnUiPreferences() {
    String itil = itilUser();
    String pref =
        create(
            itil,
            "sys_user_preference",
            Map.of("name", "vulnops.ui.navigator.pinned", "value", "true"));
    assertThat(get("/api/v1/table/sys_user_preference/" + pref, itil)).hasStatusOk();
    assertThat(
            post(
                "/api/v1/table/sys_user_preference",
                itil,
                Map.of("name", "sys_update_set", "value", UUID.randomUUID().toString())))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(patch("sys_user_preference/" + pref, itil, Map.of("name", "sys_update_set")))
        .hasStatus(HttpStatus.FORBIDDEN);
    // 본인 것이라도 UI 외 설정은 삭제할 수 없다 (현재 Update Set 설정 보호)
    UUID updateSetPref =
        records
            .insert(
                RecordContext.system(TenantKey.of(DEMO)),
                "sys_user_preference",
                Map.of(
                    "user",
                    userId(itil),
                    "name",
                    "sys_update_set",
                    "value",
                    UUID.randomUUID().toString()))
            .sysId();
    assertThat(delete("sys_user_preference/" + updateSetPref, itil))
        .hasStatus(HttpStatus.FORBIDDEN);
    assertThat(delete("sys_user_preference/" + pref, itil)).hasStatus(HttpStatus.NO_CONTENT);
    pref =
        create(
            itil,
            "sys_user_preference",
            Map.of("name", "vulnops.ui.navigator.pinned", "value", "true"));
    assertThat(get("/api/v1/table/sys_user_preference/" + pref, itilUser()))
        .hasStatus(HttpStatus.NOT_FOUND);

    // 공개 UI 속성과 날짜·시간 설정만 읽을 수 있다 (P-09 §2.4, P-19 §4.1)
    Set<String> dateSettings =
        Set.of(
            "vulnops.sys.default_time_zone",
            "vulnops.sys.date_format",
            "vulnops.sys.time_format",
            "vulnops.sys.first_day_of_week");
    MvcTestResult props = get("/api/v1/table/sys_properties?limit=100", itil);
    List<String> names = JsonPath.read(body(props), "$.result[*].name");
    assertThat(names)
        .contains("vulnops.ui.home_page")
        .allMatch(n -> n.startsWith("vulnops.ui.") || dateSettings.contains(n));
  }

  // ---------------------------------------------------------------- helpers

  /** string·choice·reference·boolean·glide_date_time 5종 필드 테이블 */
  private String fiveFieldTable() {
    String table = uniqueName("c_ui");
    create(admin, "sys_db_object", Map.of("name", table, "label", "UI test"));
    addField(table, "title", "string");
    addField(table, "flag", "boolean");
    Map<String, Object> ref = fieldValues(table, "owner", "reference");
    ref.put("reference", "sys_user");
    create(admin, "sys_dictionary", ref);
    Map<String, Object> state = fieldValues(table, "state", "choice");
    create(admin, "sys_dictionary", state);
    create(
        admin,
        "sys_choice",
        Map.of(
            "name",
            table,
            "element",
            "state",
            "value",
            "open",
            "label",
            "Open",
            "sequence",
            10,
            "language",
            "en"));
    create(
        admin,
        "sys_choice",
        Map.of(
            "name",
            table,
            "element",
            "state",
            "value",
            "closed",
            "label",
            "Closed",
            "sequence",
            20,
            "language",
            "en"));
    addField(table, "due", "glide_date_time");
    // 표시 필드
    String titleId = sysIdOf("sys_dictionary", "name=" + table + "^element=title");
    assertThat(patch("sys_dictionary/" + titleId, admin, Map.of("display", true))).hasStatusOk();
    return table;
  }

  private void addField(String table, String element, String type) {
    create(admin, "sys_dictionary", fieldValues(table, element, type));
  }

  private static Map<String, Object> fieldValues(String table, String element, String type) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    if ("string".equals(type)) {
      v.put("max_length", 100);
    }
    return v;
  }

  private static Map<String, Object> layout(List<Map<String, Object>> elements) {
    Map<String, Object> section = new LinkedHashMap<>();
    section.put("id", "main");
    section.put("title", null);
    section.put("columns", 2);
    section.put("elements", elements);
    return Map.of("version", 1, "sections", List.of(section));
  }

  private String defaultView() {
    return sysIdOf("sys_ui_view", "name=default");
  }

  private String acl(String name, String type, String op, List<String> roles, String condition) {
    if (secAdmin == null) {
      secAdmin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
      assertThat(post("/api/v1/auth/elevate", secAdmin, Map.of("roles", List.of("security_admin"))))
          .hasStatus(HttpStatus.NO_CONTENT);
    }
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", name);
    v.put("type", type);
    v.put("operation", op);
    v.put("admin_overrides", true);
    if (condition != null) {
      v.put("condition", condition);
    }
    String id = create(secAdmin, "sys_security_acl", v);
    for (String role : roles) {
      create(
          secAdmin,
          "sys_security_acl_role",
          Map.of("acl", id, "role", sysIdOf("sys_user_role", "name=" + role)));
    }
    return id;
  }

  private final Map<String, String> userIds = new LinkedHashMap<>();

  private String itilUser() {
    String name = uniqueName("u");
    String id =
        create(
            admin, "sys_user", Map.of("user_name", name, "name", name, "password_hash", PASSWORD));
    create(
        admin,
        "sys_user_has_role",
        Map.of("user", id, "role", sysIdOf("sys_user_role", "name=itil")));
    String token = TestLogin.bearer(mvc, DEMO, name, PASSWORD);
    userIds.put(token, id);
    return token;
  }

  private String userId(String token) {
    return userIds.get(token);
  }

  private String sysIdOf(String table, String query) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=" + query, admin)), "$.result[0].sys_id");
  }

  private long updateEntries() {
    return tenantJdbc.inTenant(
        TenantKey.of(DEMO),
        j -> j.sql("SELECT count(*) FROM sys_update_entry").query(Long.class).single());
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = post("/api/v1/table/" + table, token, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private static String uniqueName(String prefix) {
    return prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
  }

  private static long total(MvcTestResult r) {
    assertThat(r).hasStatusOk();
    return Long.parseLong(r.getResponse().getHeader("X-Total-Count"));
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult delete(String path, String token) {
    return mvc.delete().uri("/api/v1/table/" + path).header("Authorization", token).exchange();
  }

  private MvcTestResult post(String uri, String token, Object payload) {
    return mvc.post()
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private MvcTestResult patch(String path, String token, Object payload) {
    return mvc.patch()
        .uri("/api/v1/table/" + path)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
