package com.vulnops.platform.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.updateset.pkg.PackageApplyResult;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import jakarta.servlet.http.Cookie;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-19 M7.5 1단계: 언어 결정, 라벨·Choice·메뉴·폼·메시지 번역, 사용자 언어 저장, 번역의 ACL·정제·격리. 전용 테넌트를 쓴다. */
class I18nTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PW = "i18n-user-password-1";

  /** 테스트 클래스 전체가 공유하는 테넌트 (기본 언어·언어 레코드를 바꾸므로 demo를 쓰지 않는다) */
  private static String tenant;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;

  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    if (tenant == null) {
      String key = newTenant();
      admin = TestLogin.bearer(mvc, key, "admin", PW);
      // 기본 언어가 영어가 아닌 테넌트의 대체 순서까지 확인한다
      String property =
          JsonPath.read(
              ok(
                  get(
                      "/api/v1/table/sys_properties?query=name=vulnops.sys.default_language",
                      admin)),
              "$.result[0].sys_id");
      assertThat(patch("/api/v1/table/sys_properties/" + property, admin, Map.of("value", "ko")))
          .hasStatusOk();
      tenant = key;
    }
    admin = TestLogin.bearer(mvc, tenant, "admin", PW);
    table = unique("c_i18n_");
    create("sys_db_object", Map.of("name", table, "label", "Ticket"));
    field("title", "string", "Title");
    field("category", "translated_field", "Category");
    field("note", "translated_text", "Note");
    field("body", "translated_html", "Body");
  }

  // ---------------------------------------------------------------- 라벨·표시값

  @Test
  void labelsFollowEachUsersLanguage() {
    create("sys_documentation", doc("", "티켓"));
    create("sys_documentation", doc("title", "제목"));
    allowRead();
    String ko = user("ko");
    String en = user("en");

    for (String kind : List.of("form", "list")) {
      String koBundle = ok(get("/api/v1/ui/" + kind + "/" + table, ko));
      String enBundle = ok(get("/api/v1/ui/" + kind + "/" + table, en));
      assertThat((String) JsonPath.read(koBundle, "$.result.label")).isEqualTo("티켓");
      // 기본 언어가 ko여도 영어 사용자는 영어 원문을 본다
      assertThat((String) JsonPath.read(enBundle, "$.result.label")).isEqualTo("Ticket");
    }
    String koForm = ok(get("/api/v1/ui/form/" + table, ko));
    assertThat((String) JsonPath.read(koForm, "$.result.fields.title.label")).isEqualTo("제목");
    // 번역이 없는 필드는 원문
    assertThat((String) JsonPath.read(koForm, "$.result.fields.note.label")).isEqualTo("Note");
  }

  @Test
  void choiceAndTranslatedValuesFollowUserLanguage() {
    field("state", "choice", "State");
    for (Map<String, String> c :
        List.of(
            Map.of("language", "en", "label", "Open"), Map.of("language", "ko", "label", "열림"))) {
      Map<String, Object> v = new LinkedHashMap<>(c);
      v.putAll(Map.of("name", table, "element", "state", "value", "open"));
      create("sys_choice", v);
    }
    create(
        "sys_translated",
        Map.of(
            "name",
            table,
            "element",
            "category",
            "value",
            "Network",
            "language",
            "ko",
            "label",
            "네트워크"));
    String id =
        create(
            table, Map.of("title", "t", "state", "open", "category", "Network", "note", "Hello"));
    create("sys_translated_text", text("note", id, "안녕하세요"));
    allowRead();
    String path = "/api/v1/table/" + table + "/" + id + "?display_value=all";

    String ko = ok(get(path, user("ko")));
    assertThat(display(ko, "state")).isEqualTo("열림");
    assertThat(display(ko, "category")).isEqualTo("네트워크");
    assertThat(display(ko, "note")).isEqualTo("안녕하세요");
    // 원본 값은 바뀌지 않는다
    assertThat((String) JsonPath.read(ko, "$.result.category.value")).isEqualTo("Network");
    assertThat((String) JsonPath.read(ko, "$.result.note.value")).isEqualTo("Hello");

    String en = ok(get(path, user("en")));
    assertThat(display(en, "state")).isEqualTo("Open");
    assertThat(display(en, "category")).isEqualTo("Network");
    assertThat(display(en, "note")).isEqualTo("Hello");

    String koForm = ok(get("/api/v1/ui/form/" + table, user("ko")));
    assertThat((String) JsonPath.read(koForm, "$.result.fields.state.choices[0].label"))
        .isEqualTo("열림");
  }

  @Test
  void unreadableFieldDoesNotLeakThroughTranslation() {
    String id = create(table, Map.of("title", "t", "note", "Secret"));
    create("sys_translated_text", text("note", id, "비밀"));
    allowRead();
    acl(table + ".note", "field", "read", "admin");

    String viewer = user("ko");
    String body = ok(get("/api/v1/table/" + table + "/" + id + "?display_value=all", viewer));
    assertThat(body).contains("\"title\"").doesNotContain("Secret", "비밀");
    // 번역 테이블 직접 조회·쓰기도 일반 사용자에게는 막힌다
    String list = ok(get("/api/v1/table/sys_translated_text", viewer));
    assertThat((List<?>) JsonPath.read(list, "$.result")).isEmpty();
    assertThat(post("/api/v1/table/sys_ui_message", viewer, message("k", "ko", "v")))
        .hasStatus(HttpStatus.FORBIDDEN);
  }

  // ---------------------------------------------------------------- 번역 관리 (§7)

  @Test
  void formBundleTellsWhichTableOwnsAnInheritedField() {
    table = unique("c_i18np_");
    String parent =
        create("sys_db_object", Map.of("name", table, "label", "Parent", "is_extendable", true));
    field("note", "translated_text", "Note");
    String child = unique("c_i18nc_");
    create("sys_db_object", Map.of("name", child, "label", "Child", "super_class", parent));
    String form = ok(get("/api/v1/ui/form/" + child, admin));
    String owner = JsonPath.read(form, "$.result.fields.note.table");
    assertThat(owner).isEqualTo(table);

    // 화면은 이 이름으로 번역을 저장하고, 자식 레코드의 표시값에 적용된다
    String id = create(child, Map.of("note", "Hello"));
    create("sys_translated_text", text("note", id, "안녕하세요"));
    String body = ok(get("/api/v1/table/" + child + "/" + id + "?display_value=all", admin));
    assertThat(display(body, "note")).isEqualTo("안녕하세요");
  }

  @Test
  void localizationMenuIsForAdminsAndFollowsLanguage() {
    String path = "/api/v1/ui/navigator";
    assertThat(ok(get(path, user("ko")))).doesNotContain("시스템 다국어");
    String nav = ok(get(path, admin));
    assertThat(nav).contains("시스템 다국어", "UI 메시지", "필드 라벨", "번역된 값", "번역된 텍스트");
    for (String t :
        List.of(
            "sys_language",
            "sys_ui_message",
            "sys_documentation",
            "sys_translated",
            "sys_translated_text")) {
      assertThat(get("/api/v1/ui/form/" + t, admin)).hasStatusOk();
      String list = ok(get("/api/v1/ui/list/" + t, admin));
      assertThat((List<?>) JsonPath.read(list, "$.result.columns[*].field")).hasSizeGreaterThan(3);
    }
  }

  // ---------------------------------------------------------------- 날짜·시간 형식 (§4.1)

  @Test
  void datesFollowTenantFormatUserTimeZoneAndLanguage() {
    field("due", "glide_date_time", "Due");
    field("day", "glide_date", "Day");
    String id =
        create(table, Map.of("title", "t", "due", "2026-12-08T15:05:09Z", "day", "2026-12-08"));
    allowRead();
    String path = "/api/v1/table/" + table + "/" + id + "?display_value=all";
    String seoul = user("ko");
    String name = createUser("en");
    assertThat(
            patch(
                "/api/v1/table/sys_user/" + userId(name),
                admin,
                Map.of("time_zone", "America/New_York")))
        .hasStatusOk();
    String newYork = TestLogin.bearer(mvc, tenant, name, PW);

    // 사용자 시간대가 없으면 테넌트 기본 시간대(Asia/Seoul)
    assertThat(display(ok(get(path, seoul)), "due")).isEqualTo("2026-12-09 00:05:09");
    try {
      property("vulnops.sys.date_format", "dd MMM yyyy");
      property("vulnops.sys.time_format", "hh:mm a");
      String ko = ok(get(path, seoul));
      assertThat(display(ko, "due")).isEqualTo("09 12월 2026 12:05 오전");
      // 날짜만 있는 값은 시간대를 바꾸지 않는다
      assertThat(display(ko, "day")).isEqualTo("08 12월 2026");
      // 원본 값은 항상 ISO UTC
      assertThat((String) JsonPath.read(ko, "$.result.due.value"))
          .isEqualTo("2026-12-08T15:05:09Z");
      String en = ok(get(path, newYork));
      assertThat(display(en, "due")).isEqualTo("08 Dec 2026 10:05 AM");
      assertThat(display(en, "day")).isEqualTo("08 Dec 2026");

      // 감사 이력의 이전·새 값도 같은 형식
      assertThat(patch("/api/v1/table/" + table + "/" + id, admin, Map.of("day", "2026-12-25")))
          .hasStatusOk();
      String audit = ok(get("/api/v1/audit/" + table + "/" + id, newYork));
      assertThat((List<?>) JsonPath.read(audit, "$.result[0].changes[*].new_display"))
          .isEqualTo(List.of("25 Dec 2026"));

      // 목록에 없는 형식은 기본 형식으로
      property("vulnops.sys.date_format", "'x'");
      property("vulnops.sys.time_format", "HH:mm:ss");
      assertThat(display(ok(get(path, seoul)), "due")).isEqualTo("2026-12-09 00:05:09");
    } finally {
      property("vulnops.sys.date_format", "yyyy-MM-dd");
      property("vulnops.sys.time_format", "HH:mm:ss");
    }
  }

  @Test
  void scriptDisplayValueUsesTheSameDateFormat() {
    field("due", "glide_date_time", "Due");
    String id = create(table, Map.of("title", "t", "due", "2026-12-08T15:05:09Z"));
    String script =
        "var r = new Record('"
            + table
            + "'); r.get('"
            + id
            + "'); var a = r.getDisplayValue('due'); r.setValue('due', '2026-12-31T00:00:00Z');"
            + " a + '|' + r.getDisplayValue('due') + '|' + r.getValue('due')";
    MvcTestResult r = post("/api/v1/script/background", admin, Map.of("script", script));
    assertThat((String) JsonPath.read(ok(r), "$.result.result"))
        .startsWith("2026-12-09 00:05:09|2026-12-31 09:00:00|2026-12-31T00:00");
  }

  @Test
  void everyUserReadsDateSettings() {
    String names =
        "vulnops.sys.date_format,vulnops.sys.time_format,vulnops.sys.first_day_of_week,"
            + "vulnops.sys.default_language";
    String body =
        ok(get("/api/v1/table/sys_properties?fields=name&query=nameIN" + names, user("en")));
    assertThat((List<?>) JsonPath.read(body, "$.result[*].name"))
        .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(String.class))
        .containsExactlyInAnyOrder(
            "vulnops.sys.date_format", "vulnops.sys.time_format", "vulnops.sys.first_day_of_week");
  }

  private void property(String name, String value) {
    String id =
        JsonPath.read(
            ok(get("/api/v1/table/sys_properties?query=name=" + name, admin)),
            "$.result[0].sys_id");
    assertThat(patch("/api/v1/table/sys_properties/" + id, admin, Map.of("value", value)))
        .hasStatusOk();
  }

  // ---------------------------------------------------------------- 메뉴·폼 레이아웃

  @Test
  void menuTitleAndLayoutTextsAreTranslated() {
    String title = unique("Menu ");
    String app = create("sys_app_application", Map.of("title", title, "active", true));
    create(
        "sys_app_module",
        Map.of(
            "title",
            "Tickets",
            "application",
            app,
            "link_type",
            "LIST",
            "name",
            table,
            "active",
            true));
    create(
        "sys_translated",
        Map.of(
            "name",
            "sys_app_application",
            "element",
            "title",
            "value",
            title,
            "language",
            "ko",
            "label",
            "메뉴 " + title));
    assertThat(ok(get("/api/v1/ui/navigator", user("ko")))).contains("메뉴 " + title);
    assertThat(ok(get("/api/v1/ui/navigator", user("en"))))
        .contains(title)
        .doesNotContain("메뉴 " + title);

    String section = unique("Details ");
    create("sys_ui_message", message(section, "ko", "상세"));
    String view =
        JsonPath.read(
            ok(get("/api/v1/table/sys_ui_view?query=name=default", admin)), "$.result[0].sys_id");
    Map<String, Object> layout =
        Map.of(
            "version",
            1,
            "sections",
            List.of(
                Map.of(
                    "id",
                    "main",
                    "title",
                    section,
                    "columns",
                    1,
                    "elements",
                    List.of(
                        Map.of("field", "title"), Map.of("type", "annotation", "text", section)))),
            "related_lists",
            List.of());
    create("sys_ui_form", Map.of("table", table, "view", view, "layout", layout, "active", true));
    allowRead();
    String ko = user("ko");
    String path = "$.result.layout.sections[0].title";
    assertThat((String) JsonPath.read(ok(get("/api/v1/ui/form/" + table, ko)), path))
        .isEqualTo("상세");
    assertThat(
            (String)
                JsonPath.read(
                    ok(get("/api/v1/ui/form/" + table, ko)),
                    "$.result.layout.sections[0].elements[1].text"))
        .isEqualTo("상세");
    // 폼 디자이너용: 번역문을 원문으로 저장하지 않도록 원문을 준다
    assertThat(
            (String)
                JsonPath.read(
                    ok(get("/api/v1/ui/form/" + table + "?source_layout=true", ko)), path))
        .isEqualTo(section);
  }

  // ---------------------------------------------------------------- 메시지

  @Test
  void clientMessagesUseUserLanguageAndRevalidate() {
    String key = unique("msg.");
    create("sys_ui_message", message(key, "ko", "안녕"));
    String ko = user("ko");
    MvcTestResult first = get("/api/v1/i18n/messages", ko);
    String body = ok(first);
    assertThat((String) JsonPath.read(body, "$.result.language")).isEqualTo("ko");
    assertThat((List<String>) JsonPath.read(body, "$.result.languages[*].id")).contains("en", "ko");
    assertThat(body).contains(key);
    assertThat(first.getResponse().getHeader("Cache-Control")).contains("private", "no-cache");
    assertThat(ok(get("/api/v1/i18n/messages", user("en")))).doesNotContain(key);

    String etag = first.getResponse().getHeader("ETag");
    assertThat(revalidate(ko, etag)).hasStatus(HttpStatus.NOT_MODIFIED);
    create("sys_ui_message", message(unique("msg."), "ko", "새 문구"));
    assertThat(revalidate(ko, etag)).hasStatusOk();

    assertThat(mvc.get().uri("/api/v1/i18n/messages").exchange())
        .hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void scriptMessagesUseExecutingUsersLanguage() {
    String key = unique("script.");
    create("sys_ui_message", message(key, "ko", "{0}건 중 {1}건"));
    create("sys_ui_message", message(key, "en", "{1} of {0}"));
    String script =
        "gs.info(gs.getMessage('%s', [10, 3]) + '|' + gs.getMessage('no.such.key'));"
            .formatted(key);
    language(admin, "ko");
    assertThat(ok(post("/api/v1/script/background", admin, Map.of("script", script))))
        .contains("10건 중 3건|no.such.key");
    // 세션을 다시 열지 않아도 다음 요청부터 새 언어
    language(admin, "en");
    assertThat(ok(post("/api/v1/script/background", admin, Map.of("script", script))))
        .contains("3 of 10|no.such.key");
  }

  @Test
  void missingTranslationFallsBackToDefaultLanguageThenEnglish() {
    if (JsonPath.<List<?>>read(ok(get("/api/v1/table/sys_language?query=id=fr", admin)), "$.result")
        .isEmpty()) {
      create("sys_language", Map.of("id", "fr", "name", "French", "native_name", "Français"));
    }
    String key = unique("fallback.");
    create("sys_ui_message", message(key, "ko", "기본 언어 문구"));
    String fr = user("fr");
    // fr 번역 없음 → 테넌트 기본 언어 ko
    String body = ok(get("/api/v1/i18n/messages", fr));
    assertThat(body).contains("기본 언어 문구");
    assertThat((String) JsonPath.read(body, "$.result.language")).isEqualTo("fr");

    // fr을 끄면 테넌트 기본 언어로 넘어간다
    String frId =
        JsonPath.read(
            ok(get("/api/v1/table/sys_language?query=id=fr", admin)), "$.result[0].sys_id");
    assertThat(patch("/api/v1/table/sys_language/" + frId, admin, Map.of("active", false)))
        .hasStatusOk();
    assertThat((String) JsonPath.read(ok(get("/api/v1/i18n/messages", fr)), "$.result.language"))
        .isEqualTo("ko");
    assertThat(patch("/api/v1/table/sys_language/" + frId, admin, Map.of("active", true)))
        .hasStatusOk();
  }

  // ---------------------------------------------------------------- 사용자 언어

  @Test
  void profileLanguageAppliesToCurrentSession() {
    String token = user(null);
    assertThat(language(token, "ko")).isEqualTo("ko");
    assertThat(language(token, "en")).isEqualTo("en");
    assertThat((String) JsonPath.read(ok(get("/api/v1/i18n/messages", token)), "$.result.language"))
        .isEqualTo("en");
    MvcTestResult bad = patch("/api/v1/auth/me", token, Map.of("language", "xx"));
    assertThat(bad).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(bad)).contains("INVALID_LANGUAGE", "Language is not active: xx");
    // 언어 말고 다른 필드는 바꿀 수 없다
    MvcTestResult other =
        patch("/api/v1/auth/me", token, Map.of("language", "ko", "name", "hacked"));
    assertThat(body(get("/api/v1/auth/me", token))).doesNotContain("hacked");
    assertThat(other.getResponse().getStatus()).isLessThan(500);
  }

  @Test
  void loginStoresOnlyActiveLanguage() {
    String name = createUser(null);
    assertThat(login(name, "ko")).isEqualTo("ko");
    assertThat(login(name, "xx")).isEqualTo("ko");
    assertThat(login(name, null)).isEqualTo("ko");
    assertThat(login(name, "en")).isEqualTo("en");
    // 비밀번호가 틀리면 저장하지 않는다
    assertThat(loginRequest(name, "wrong-password", "ko")).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(login(name, null)).isEqualTo("en");
  }

  /** 가장 중에 고른 언어는 그 가장 세션에만 적용되고 두 사용자의 저장된 언어는 바뀌지 않는다 */
  @Test
  void impersonationLanguageIsLimitedToTheImpersonation() {
    String name = createUser("en");
    String id = userId(name);
    MvcTestResult login = loginRequest("admin", PW, "ko");
    String real = "Bearer " + JsonPath.read(ok(login), "$.result.access_token");
    Cookie refresh = login.getResponse().getCookie("vulnops_refresh");

    String token = impersonate(real, id);
    assertThat(appliedLanguage(token)).isEqualTo("en");
    assertThat(language(token, "ko")).isEqualTo("ko");
    assertThat(appliedLanguage(token)).isEqualTo("ko");
    assertThat((String) JsonPath.read(ok(get("/api/v1/auth/me", token)), "$.result.user.language"))
        .isEqualTo("ko");
    assertThat(storedLanguage(id)).isEqualTo("en");
    assertThat(patch("/api/v1/auth/me", token, Map.of("language", "xx")))
        .hasStatus(HttpStatus.BAD_REQUEST);

    // 새로고침(refresh) 후에도 가장과 고른 언어가 유지된다
    MvcTestResult refreshed = mvc.post().uri("/api/v1/auth/refresh").cookie(refresh).exchange();
    assertThat((String) JsonPath.read(ok(refreshed), "$.result.user.language")).isEqualTo("ko");

    // null이면 가장한 사용자의 언어로 돌아간다
    assertThat(patch("/api/v1/auth/me", token, Collections.singletonMap("language", null)))
        .hasStatusOk();
    assertThat(appliedLanguage(token)).isEqualTo("en");

    // 끝내면 실제 사용자의 언어, 다시 가장하면 대상의 언어에서 시작한다
    language(token, "ko");
    String back =
        "Bearer "
            + JsonPath.read(
                ok(post("/api/v1/auth/impersonate/end", token, Map.of())), "$.result.access_token");
    assertThat(appliedLanguage(back)).isEqualTo("ko");
    assertThat(storedLanguage(userId("admin"))).isEqualTo("ko");
    assertThat(appliedLanguage(impersonate(back, id))).isEqualTo("en");
  }

  // ---------------------------------------------------------------- 기본 언어·언어팩·Client Script

  @Test
  void newTenantIsEnglishWithKoreanPackInstalled() {
    String fresh = TestLogin.bearer(mvc, newTenant(), "admin", PW);
    String en = ok(get("/api/v1/i18n/messages", fresh));
    assertThat((String) JsonPath.read(en, "$.result.language")).isEqualTo("en");
    assertThat((Map<?, ?>) JsonPath.read(en, "$.result.messages")).isEmpty();
    assertThat(language(fresh, "ko")).isEqualTo("ko");
    String ko = ok(get("/api/v1/i18n/messages", fresh));
    assertThat((String) JsonPath.read(ko, "$.result.messages['form.save']")).isEqualTo("저장");
  }

  /** 관리자가 먼저 만든 언어·문구가 있어도 업그레이드가 실패하지 않고 그 값을 유지한다 */
  @Test
  void languagePackKeepsTranslationsTheTenantAlreadyMade() {
    TenantKey key = TenantKey.of(newTenant());
    // 언어팩이 설치되기 전 상태로 되돌린 뒤 관리자가 직접 만든 레코드를 넣는다
    tenantJdbc.inTenant(
        key,
        j -> {
          j.sql("UPDATE sys_language SET sys_policy = '' WHERE id = 'ko'").update();
          j.sql(
                  "UPDATE sys_ui_message SET sys_policy = ''"
                      + " WHERE key IN ('form.save', 'form.delete')")
              .update();
          j.sql("DELETE FROM sys_package_history WHERE package = 'lang-ko'").update();
          j.sql("UPDATE sys_language SET sys_id = gen_random_uuid(), name = 'Mine' WHERE id = 'ko'")
              .update();
          j.sql(
                  "UPDATE sys_ui_message SET sys_id = gen_random_uuid(), message = '저장하기'"
                      + " WHERE key = 'form.save'")
              .update();
          j.sql("DELETE FROM sys_ui_message WHERE key = 'form.delete'").update();
          return null;
        });
    PackageApplyResult pack =
        provisioner.upgrade(key).stream()
            .filter(r -> r.packageName().equals("lang-ko"))
            .findFirst()
            .orElseThrow();
    assertThat(pack.inserted()).isEqualTo(1);
    assertThat(pack.skipped())
        .extracting(PackageApplyResult.Skipped::table)
        .containsExactlyInAnyOrder("sys_language", "sys_ui_message");
    assertThat(
            tenantJdbc.<String>inTenant(
                key,
                j ->
                    j.sql("SELECT message FROM sys_ui_message WHERE key = 'form.save'")
                        .query(String.class)
                        .single()))
        .isEqualTo("저장하기");
  }

  @Test
  void clientScriptGetsOnlyListedMessagesInUserLanguage() {
    String listed = unique("client.");
    String hidden = unique("client.");
    create("sys_ui_message", message(listed, "ko", "{0}건 남음"));
    create("sys_ui_message", message(listed, "en", "{0} left"));
    create("sys_ui_message", message(hidden, "ko", "보내지 않는 문구"));
    create(
        "sys_client_script",
        Map.of(
            "name",
            unique("s"),
            "table",
            table,
            "type",
            "onLoad",
            "script",
            "function onLoad() {}",
            "messages",
            "  " + listed + "  \r\n\nno.such.key\n" + listed));
    allowRead();
    String path = "$.result.client_scripts[0].messages";
    String form = "/api/v1/ui/form/" + table;
    assertThat((Map<String, String>) JsonPath.read(ok(get(form, user("ko"))), path))
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(listed, "{0}건 남음", "no.such.key", "no.such.key"));
    assertThat((Map<String, String>) JsonPath.read(ok(get(form, user("en"))), path))
        .containsEntry(listed, "{0} left");
  }

  // ---------------------------------------------------------------- 저장 검사

  @Test
  void translatedHtmlIsSanitized() {
    String dirty = "<p onclick=\"alert(1)\">본문<script>alert(2)</script></p>";
    String id = create(table, Map.of("title", "t", "note", "n", "body", dirty));
    String saved = ok(get("/api/v1/table/" + table + "/" + id, admin));
    assertThat((String) JsonPath.read(saved, "$.result.body")).isEqualTo("<p>본문</p>");

    String text = create("sys_translated_text", text("body", id, dirty));
    assertThat(textValue(text)).isEqualTo("<p>본문</p>");
    // 일반 텍스트 번역으로 저장한 뒤 대상만 HTML 필드로 바꿔도 정리된다
    String moved = create("sys_translated_text", text("note", id, dirty));
    assertThat(textValue(moved)).isEqualTo(dirty);
    assertThat(
            patch(
                "/api/v1/table/sys_translated_text/" + moved,
                admin,
                Map.of("fieldname", "body", "language", "en")))
        .hasStatusOk();
    assertThat(textValue(moved)).isEqualTo("<p>본문</p>");
  }

  @Test
  void invalidTranslationsAreRejected() {
    String id = create(table, Map.of("title", "t"));
    assertThat(post("/api/v1/table/sys_translated_text", admin, text("title", id, "x")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(post("/api/v1/table/sys_ui_message", admin, message("k", "KO_kr", "x")))
        .hasStatus(HttpStatus.BAD_REQUEST);

    String en =
        JsonPath.read(
            ok(get("/api/v1/table/sys_language?query=id=en", admin)), "$.result[0].sys_id");
    String path = "/api/v1/table/sys_language/" + en;
    assertThat(patch(path, admin, Map.of("active", false))).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(patch(path, admin, Map.of("id", "de"))).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(mvc.delete().uri(path).header("Authorization", admin).exchange())
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void translationsAreCapturedInUpdateSet() {
    String id = create("sys_ui_message", message(unique("cap."), "ko", "캡처"));
    long captured =
        tenantJdbc.inTenant(
            TenantKey.of(tenant),
            j ->
                j.sql("SELECT count(*) FROM sys_update_entry WHERE name = ?")
                    .param("sys_ui_message_" + id)
                    .query(Long.class)
                    .single());
    assertThat(captured).isEqualTo(1);
  }

  @Test
  void translationsAreIsolatedPerTenant() {
    String key = unique("iso.");
    create("sys_ui_message", message(key, "ko", "격리"));
    String other = newTenant();
    String otherAdmin = TestLogin.bearer(mvc, other, "admin", PW);
    String body = ok(get("/api/v1/i18n/messages", otherAdmin));
    assertThat(body).doesNotContain(key);
    assertThat((List<String>) JsonPath.read(body, "$.result.languages[*].id"))
        .containsExactly("en", "ko");
  }

  /** 언어팩의 선택 항목이 관리자가 만든 항목과 겹치면 건너뛴다 */
  @Test
  void languagePackKeepsChoicesTheTenantAlreadyMade() {
    TenantKey key = TenantKey.of(newTenant());
    tenantJdbc.inTenant(
        key,
        j -> {
          j.sql(
                  "UPDATE sys_choice SET sys_id = gen_random_uuid(), label = '새 작업'"
                      + " WHERE name = 'task' AND element = 'state' AND value = '1'"
                      + " AND language = 'ko'")
              .update();
          return j.sql("DELETE FROM sys_package_history WHERE package = 'lang-ko'").update();
        });
    PackageApplyResult pack =
        provisioner.upgrade(key).stream()
            .filter(r -> r.packageName().equals("lang-ko"))
            .findFirst()
            .orElseThrow();
    assertThat(pack.skipped()).hasSize(1);
    List<String> labels =
        tenantJdbc.inTenant(
            key,
            j ->
                j.sql(
                        "SELECT label FROM sys_choice WHERE name = 'task' AND element = 'state'"
                            + " AND value = '1' AND language = 'ko'")
                    .query(String.class)
                    .list());
    assertThat(labels).containsExactly("새 작업");
  }

  /** 관리자가 영어 항목을 끄면 한국어 항목이 켜져 있어도 쓸 수 없다 */
  @Test
  void choiceIsInactiveWhenAnyLanguageRowIsInactive() {
    field("level", "choice", "Level");
    String en = create("sys_choice", choice("a", "en", "A"));
    create("sys_choice", choice("a", "ko", "가"));
    create("sys_choice", choice("b", "en", "B"));
    create("sys_choice", choice("b", "ko", "나"));
    assertThat(post("/api/v1/table/" + table, admin, Map.of("level", "a")))
        .hasStatus(HttpStatus.CREATED);
    assertThat(patch("/api/v1/table/sys_choice/" + en, admin, Map.of("inactive", true)))
        .hasStatusOk();
    assertThat(post("/api/v1/table/" + table, admin, Map.of("level", "a")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(post("/api/v1/table/" + table, admin, Map.of("level", "b")))
        .hasStatus(HttpStatus.CREATED);
    String form = ok(get("/api/v1/ui/form/" + table, admin));
    assertThat(
            (List<Boolean>)
                JsonPath.read(form, "$.result.fields.level.choices[?(@.value=='a')].inactive"))
        .containsExactly(true);
  }

  /** 고객이 만든 테이블에도 표준 컬럼 번역이 적용되고, 그 테이블 전용 번역이 우선한다 */
  @Test
  void standardColumnsAreTranslatedOnEveryTable() {
    allowRead();
    String ko = user("ko");
    String url = "/api/v1/ui/form/" + table;
    assertThat((String) JsonPath.read(ok(get(url, ko)), "$.result.fields.sys_created_on.label"))
        .isEqualTo("생성 일시");
    assertThat(
            (String)
                JsonPath.read(ok(get(url, user("en"))), "$.result.fields.sys_created_on.label"))
        .isEqualTo("Created");
    create("sys_documentation", doc("sys_created_on", "접수 일시"));
    assertThat((String) JsonPath.read(ok(get(url, ko)), "$.result.fields.sys_created_on.label"))
        .isEqualTo("접수 일시");
  }

  private Map<String, Object> choice(String value, String language, String label) {
    return Map.of(
        "name", table, "element", "level", "value", value, "language", language, "label", label);
  }

  // ---------------------------------------------------------------- 서버 오류 문구

  @Test
  void apiErrorsFollowTheUserLanguageAndKeepTheCode() {
    allowRead();
    String en = user("en");
    String ko = user("ko");
    String missing = "/api/v1/table/" + table + "/" + UUID.randomUUID();
    assertError(get(missing, en), "RECORD_NOT_FOUND", "Record not found");
    assertError(get(missing, ko), "RECORD_NOT_FOUND", "레코드를 찾을 수 없습니다");
    // 인자가 있는 문구
    String query = "/api/v1/table/" + table + "?query=nope=1";
    assertError(get(query, en), "INVALID_QUERY", "nope: unknown field");
    assertError(get(query, ko), "INVALID_QUERY", "nope: 알 수 없는 필드입니다");
    // 문구 안의 문구
    String nested = "/api/v1/table/" + table + "?query=sys_id=abc";
    assertError(get(nested, en), "INVALID_QUERY", "sys_id: Not a sys_id (UUID)");
    assertError(get(nested, ko), "INVALID_QUERY", "sys_id: sys_id(UUID) 형식이 아닙니다");
  }

  /** 값 변환 오류는 종류별 문구를 유지한다 */
  @Test
  void fieldErrorsFollowTheUserLanguage() {
    Map<String, Object> bad = Map.of("name", "c_x", "label", "X", "is_extendable", "maybe");
    language(admin, "en");
    MvcTestResult en = post("/api/v1/table/sys_db_object", admin, bad);
    assertError(en, "VALIDATION_FAILED", "Validation failed");
    assertThat((List<String>) JsonPath.read(content(en), "$.errors[*].message"))
        .containsExactly("Must be true or false");
    language(admin, "ko");
    MvcTestResult ko = post("/api/v1/table/sys_db_object", admin, bad);
    assertError(ko, "VALIDATION_FAILED", "입력값을 확인하세요");
    assertThat((List<String>) JsonPath.read(content(ko), "$.errors[*].field"))
        .containsExactly("is_extendable");
    assertThat((List<String>) JsonPath.read(content(ko), "$.errors[*].message"))
        .containsExactly("true 또는 false여야 합니다");
  }

  /** 테넌트 기본 언어가 ko여도 로그인 전에는 영어다 */
  @Test
  void errorsBeforeLoginAreEnglish() {
    MvcTestResult r = loginRequest("nobody", "wrong-password", "ko");
    assertError(r, "INVALID_CREDENTIALS", "Invalid credentials");
  }

  @Test
  void serverMessagesAreNotSentToTheClient() {
    String body = ok(get("/api/v1/i18n/messages", user("ko")));
    assertThat(((Map<String, String>) JsonPath.read(body, "$.result.messages")).keySet())
        .contains("form.save")
        .noneMatch(k -> k.startsWith("server."));
  }

  private static void assertError(MvcTestResult r, String code, String detail) {
    assertThat((String) JsonPath.read(content(r), "$.code")).isEqualTo(code);
    assertThat((String) JsonPath.read(content(r), "$.detail")).isEqualTo(detail);
  }

  private static String content(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }

  // ---------------------------------------------------------------- 도우미

  private String newTenant() {
    String key = "i18n" + UUID.randomUUID().toString().substring(0, 6);
    provisioner.provision(TenantKey.of(key), "I18n", PW);
    return key;
  }

  private String userId(String name) {
    return JsonPath.read(
        ok(get("/api/v1/table/sys_user?query=user_name=" + name, admin)), "$.result[0].sys_id");
  }

  private String impersonate(String token, String id) {
    return "Bearer "
        + JsonPath.read(
            ok(post("/api/v1/auth/impersonate", token, Map.of("user", id))),
            "$.result.access_token");
  }

  private String appliedLanguage(String token) {
    return JsonPath.read(ok(get("/api/v1/i18n/messages", token)), "$.result.language");
  }

  private String storedLanguage(String id) {
    return JsonPath.read(ok(get("/api/v1/table/sys_user/" + id, admin)), "$.result.language");
  }

  private static String unique(String prefix) {
    return prefix + UUID.randomUUID().toString().substring(0, 8);
  }

  private Map<String, Object> doc(String element, String label) {
    return Map.of("name", table, "element", element, "language", "ko", "label", label);
  }

  private Map<String, Object> text(String field, String id, String value) {
    return Map.of(
        "tablename",
        table,
        "fieldname",
        field,
        "documentkey",
        id,
        "language",
        "ko",
        "value",
        value);
  }

  private static Map<String, Object> message(String key, String language, String message) {
    return Map.of("key", key, "language", language, "message", message);
  }

  private void field(String element, String type, String label) {
    create(
        "sys_dictionary",
        Map.of("name", table, "element", element, "column_label", label, "internal_type", type));
  }

  /** 모든 로그인 사용자가 테스트 테이블을 읽을 수 있게 한다 */
  private void allowRead() {
    acl(table, "record", "read", null);
  }

  private void acl(String name, String type, String operation, String role) {
    String secAdmin = admin;
    assertThat(post("/api/v1/auth/elevate", secAdmin, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    String acl =
        create(
            "sys_security_acl",
            Map.of("name", name, "type", type, "operation", operation, "active", true));
    if (role != null) {
      String roleId =
          JsonPath.read(
              ok(get("/api/v1/table/sys_user_role?query=name=" + role, admin)),
              "$.result[0].sys_id");
      create("sys_security_acl_role", Map.of("acl", acl, "role", roleId));
    }
  }

  private String createUser(String language) {
    String name = unique("u_");
    Map<String, Object> v =
        new LinkedHashMap<>(Map.of("user_name", name, "name", name, "password_hash", PW));
    if (language != null) {
      v.put("language", language);
    }
    create("sys_user", v);
    return name;
  }

  private String user(String language) {
    return TestLogin.bearer(mvc, tenant, createUser(language), PW);
  }

  private String login(String name, String language) {
    return JsonPath.read(ok(loginRequest(name, PW, language)), "$.result.user.language");
  }

  private MvcTestResult loginRequest(String name, String password, String language) {
    Map<String, Object> v =
        new LinkedHashMap<>(Map.of("tenant", tenant, "user_name", name, "password", password));
    if (language != null) {
      v.put("language", language);
    }
    return mvc.post()
        .uri("/api/v1/auth/login")
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(v))
        .exchange();
  }

  private String language(String token, String language) {
    return JsonPath.read(
        ok(patch("/api/v1/auth/me", token, Map.of("language", language))), "$.result.language");
  }

  private String textValue(String id) {
    return JsonPath.read(
        ok(get("/api/v1/table/sys_translated_text/" + id, admin)), "$.result.value");
  }

  private static String display(String body, String field) {
    return JsonPath.read(body, "$.result." + field + ".display_value");
  }

  private String create(String t, Map<String, ?> values) {
    MvcTestResult r = post("/api/v1/table/" + t, admin, values);
    assertThat(r).as(t + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult revalidate(String token, String etag) {
    return mvc.get()
        .uri("/api/v1/i18n/messages")
        .header("Authorization", token)
        .header("If-None-Match", etag)
        .exchange();
  }

  private MvcTestResult post(String uri, String token, Object payload) {
    return mvc.post()
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private MvcTestResult patch(String uri, String token, Object payload) {
    return mvc.patch()
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private static String ok(MvcTestResult r) {
    assertThat(r).as(body(r)).hasStatusOk();
    return body(r);
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
