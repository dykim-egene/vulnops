package com.vulnops.platform.record;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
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

/** P-08 §6.6 / M7.1a 인수: html 필드는 저장 경로(Table API·스크립트 Record API)와 무관하게 정리되어 저장·감사된다. */
class HtmlFieldSanitizeTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String DIRTY =
      "<p onclick=\"alert(1)\">조치<script>alert(2)</script>"
          + "<img src=\"data:image/png;base64,AAAA\"><a href=\"javascript:alert(3)\">링크</a></p>";

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;

  private String admin;
  private String table;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    table = "c_html_" + UUID.randomUUID().toString().substring(0, 8);
    create("sys_db_object", Map.of("name", table, "label", "Html test"));
    addField("title", "string");
    addField("body", "html");
  }

  @Test
  void tableApiInsertAndUpdateAreSanitized() {
    String id = create(table, Map.of("title", "t1", "body", DIRTY));
    assertClean(bodyOf(id));
    assertClean(auditNewValue(id, "insert"));

    MvcTestResult r =
        patch(table + "/" + id, Map.of("body", "<p>수정 <strong>굵게</strong><iframe></iframe></p>"));
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat(bodyOf(id)).isEqualTo("<p>수정 <strong>굵게</strong></p>");
    assertThat(auditNewValue(id, "update")).isEqualTo("<p>수정 <strong>굵게</strong></p>");
  }

  @Test
  void scriptRecordApiIsSanitized() {
    String script =
        "const r = new Record('"
            + table
            + "'); r.setValue('title', 'from-script'); r.setValue('body', "
            + JSON.writeValueAsString(DIRTY)
            + "); r.insert();";
    MvcTestResult r = post("/api/v1/script/background", Map.of("script", script));
    assertThat(r).as(body(r)).hasStatusOk();
    MvcTestResult list = get("/api/v1/table/" + table + "?query=title=from-script");
    assertThat(list).hasStatusOk();
    String id = JsonPath.read(body(list), "$.result[0].sys_id");
    assertClean(bodyOf(id));
  }

  @Test
  void cleanHtmlIsStoredUnchanged() {
    String html =
        "<h3>제목</h3><ul><li><p>항목</p></li></ul><p><a href=\"https://example.com\""
            + " rel=\"noopener noreferrer nofollow\" target=\"_blank\">링크</a></p>";
    String id = create(table, Map.of("title", "t2", "body", html));
    assertThat(bodyOf(id)).isEqualTo(html);
  }

  private static void assertClean(String html) {
    assertThat(html)
        .contains("조치", "링크")
        .doesNotContain("script", "onclick", "img", "javascript", "alert");
  }

  private String bodyOf(String id) {
    MvcTestResult r = get("/api/v1/table/" + table + "/" + id);
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result.body");
  }

  private String auditNewValue(String id, String operation) {
    List<String> values =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql(
                        "SELECT newvalue FROM sys_audit WHERE documentkey = CAST(? AS uuid)"
                            + " AND fieldname = 'body' AND operation = ? ORDER BY sys_created_on")
                    .params(id, operation)
                    .query(String.class)
                    .list());
    assertThat(values).isNotEmpty();
    return values.getLast();
  }

  private void addField(String element, String type) {
    Map<String, Object> v = new LinkedHashMap<>();
    v.put("name", table);
    v.put("element", element);
    v.put("column_label", element);
    v.put("internal_type", type);
    if ("string".equals(type)) {
      v.put("max_length", 100);
    }
    create("sys_dictionary", v);
  }

  private String create(String t, Map<String, Object> values) {
    MvcTestResult r = post("/api/v1/table/" + t, values);
    assertThat(r).as(t + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult get(String uri) {
    return mvc.get().uri(uri).header("Authorization", admin).exchange();
  }

  private MvcTestResult post(String uri, Object payload) {
    return mvc.post()
        .uri(uri)
        .header("Authorization", admin)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private MvcTestResult patch(String path, Object payload) {
    return mvc.patch()
        .uri("/api/v1/table/" + path)
        .header("Authorization", admin)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
