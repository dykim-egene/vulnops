package com.vulnops.platform.rest.outbound;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.security.oauth.ApiLogWriter;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * P-10 §6 M7.3 인수 조건: password2 암호화·비노출, RestMessage(allowlist·자격증명·호출 로그·호출 상한), Update Set 이관 후
 * alias로 인증, 원격 Update Set 가져오기(원본 Export API를 연계 토큰으로). 원격 원본은 이 서버의 demo 테넌트이고, 테스트용 HTTP 서버가 받은
 * 요청을 MockMvc로 넘긴다 (실제 HTTP 경로·SSRF 검사·OAuth 필터를 모두 거친다).
 */
class OutboundTests extends AbstractIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TARGET = "outtgt";
  private static final String TARGET_PASSWORD = "out-target-password-1";
  private static boolean provisioned;

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired TenantProvisioner provisioner;
  @Autowired ApiLogWriter apiLog;

  private String admin;
  private String secAdmin;
  private HttpServer server;
  private String base;
  private final List<Map<String, String>> received = new CopyOnWriteArrayList<>();

  @BeforeEach
  void setUp() throws IOException {
    if (!provisioned) {
      provisioner.provision(TenantKey.of(TARGET), "Outbound target", TARGET_PASSWORD);
      provisioned = true;
    }
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    secAdmin = elevated(DEMO, ADMIN_PASSWORD);
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/echo", this::echo);
    server.createContext("/oauth/token", this::forward);
    server.createContext("/api/v1/updateset/source", this::forward);
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  void tearDown() {
    server.stop(0);
    for (String t : List.of(DEMO, TARGET)) {
      tenantJdbc.inTenant(
          TenantKey.of(t),
          j ->
              j.sql(
                      "DELETE FROM sys_user_preference WHERE name LIKE 'sys_update_set%' OR name = 'vulnops.current_scope'")
                  .update());
    }
    setProperty(admin, RestMessageService.PROP_ALLOWLIST, "");
    setProperty(admin, RestMessageService.PROP_MAX_CALLS, "10");
  }

  // ---------------------------------------------------------------- password2

  @Test
  void credentialSecretIsEncryptedAndNeverExposed() {
    String plain = "pw-" + UUID.randomUUID();
    Map<String, Object> cred =
        credential("basic", alias(), Map.of("user_name", "svc", "secret", plain));
    // secret 쓰기는 security_admin(elevated) 필요
    assertThat(post("/api/v1/table/sys_credential", admin, cred)).hasStatus(HttpStatus.FORBIDDEN);
    String id = create(secAdmin, "sys_credential", cred);

    String read = body(get("/api/v1/table/sys_credential/" + id, admin));
    assertThat(read).doesNotContain(plain).doesNotContain("\"secret\"");
    assertThat(body(get("/api/v1/table/sys_credential?query=sys_id=" + id, admin)))
        .doesNotContain(plain);
    assertThat(get("/api/v1/table/sys_credential?query=secret=" + plain, admin))
        .hasStatus(HttpStatus.BAD_REQUEST);

    String stored =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql("SELECT secret FROM sys_credential WHERE sys_id = ?")
                    .param(UUID.fromString(id))
                    .query(String.class)
                    .single());
    assertThat(stored).startsWith("v1:").doesNotContain(plain);
    long leaked =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql(
                        "SELECT count(*) FROM sys_audit WHERE documentkey = ?"
                            + " AND (coalesce(newvalue, '') LIKE ? OR coalesce(oldvalue, '') LIKE ?)")
                    .param(UUID.fromString(id))
                    .param("%" + plain + "%")
                    .param("%" + plain + "%")
                    .query(Long.class)
                    .single());
    assertThat(leaked).isZero();

    // 비밀 필드 없이 다른 필드만 바꾸면 기존 secret 유지
    assertThat(patch("sys_credential/" + id, admin, Map.of("name", "renamed"))).hasStatusOk();

    // rekey: admin만으로는 403, security_admin 활성화 후 실행 (같은 키라 바뀌는 값 없음)
    assertThat(post("/api/v1/credentials/rekey", admin, Map.of())).hasStatus(HttpStatus.FORBIDDEN);
    MvcTestResult rekey = post("/api/v1/credentials/rekey", secAdmin, Map.of());
    assertThat(rekey).as(body(rekey)).hasStatusOk();
    assertThat((Integer) JsonPath.read(body(rekey), "$.result.unchanged")).isPositive();
    assertThat((Integer) JsonPath.read(body(rekey), "$.result.failed")).isZero();
  }

  @Test
  void credentialRulesAreValidated() {
    MvcTestResult badAlias =
        post(
            "/api/v1/table/sys_credential",
            secAdmin,
            credential("basic", "Bad Alias", Map.of("user_name", "u")));
    assertThat(badAlias).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(badAlias)).contains("\"field\":\"alias\"");
    MvcTestResult cookie =
        post(
            "/api/v1/table/sys_credential",
            secAdmin,
            credential("api_key", alias(), Map.of("header_name", "Cookie")));
    assertThat(cookie).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(cookie)).contains("\"field\":\"header_name\"");
    MvcTestResult userInfo =
        post(
            "/api/v1/table/sys_rest_message",
            admin,
            Map.of("name", "m_" + suffix(), "endpoint", "https://u:p@api.example.com"));
    assertThat(userInfo).hasStatus(HttpStatus.BAD_REQUEST);
    String msg =
        create(admin, "sys_rest_message", Map.of("name", "m_" + suffix(), "endpoint", base));
    MvcTestResult hostHeader =
        post(
            "/api/v1/table/sys_rest_message_fn",
            admin,
            Map.of("rest_message", msg, "name", "f", "headers", "{\"Host\":\"x\"}"));
    assertThat(hostHeader).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(hostHeader)).contains("\"field\":\"headers\"");
  }

  // ---------------------------------------------------------------- RestMessage

  @Test
  void restMessageCallsAllowedHostWithCredentialAndLogsWithoutSecrets() {
    String plain = "pw-" + UUID.randomUUID();
    String alias = alias();
    create(
        secAdmin,
        "sys_credential",
        credential("basic", alias, Map.of("user_name", "svc", "secret", plain)));
    String name = "Echo_" + suffix();
    message(admin, name, alias);
    setProperty(admin, RestMessageService.PROP_ALLOWLIST, "127.0.0.1");

    Map<String, Object> result =
        background(
            "var r = new RestMessage('global."
                + name
                + "', 'get').setParam('id', 'a b/c').setParam('trace', 't-1')"
                + ".setQueryParameter('extra', 'x&y').execute();"
                + " JSON.stringify({s: r.getStatusCode(), b: r.getBody(), h: r.getHeader('X-Reply'),"
                + " e: r.haveError()})");
    String out = (String) result.get("result");
    assertThat(out)
        .as(String.valueOf(result))
        .contains("\"s\":200", "\"e\":false", "\"h\":\"echo\"");
    assertThat(out).doesNotContain(plain);
    Map<String, String> req = received.getLast();
    assertThat(req.get("path")).isEqualTo("/echo/a%20b%2Fc");
    assertThat(req.get("query")).isEqualTo("q=a%20b%2Fc&extra=x%26y");
    assertThat(req.get("x-trace")).isEqualTo("t-1");
    assertThat(req.get("authorization"))
        .isEqualTo(
            "Basic "
                + Base64.getEncoder()
                    .encodeToString(("svc:" + plain).getBytes(StandardCharsets.UTF_8)));

    apiLog.flush();
    long logged =
        tenantJdbc.inTenant(
            TenantKey.of(DEMO),
            j ->
                j.sql(
                        "SELECT count(*) FROM sys_api_log WHERE api_type = 'outbound'"
                            + " AND path = '127.0.0.1/echo/a%20b%2Fc' AND status = 200")
                    .query(Long.class)
                    .single());
    assertThat(logged).isEqualTo(1);
  }

  @Test
  void credentialIsSentOnlyToItsAllowedHostsAndFormCanEnterSecret() {
    // 다른 호스트용 credential을 alias로 가져다 써도 붙지 않는다 (secret 유출 방지)
    String alias = alias();
    create(
        secAdmin,
        "sys_credential",
        credential(
            "basic",
            alias,
            Map.of(
                "user_name",
                "svc",
                "secret",
                "other-host-secret",
                "allowed_hosts",
                "api.nvd.test")));
    String name = "Stolen_" + suffix();
    message(admin, name, alias);
    setProperty(admin, RestMessageService.PROP_ALLOWLIST, "127.0.0.1");
    String out =
        (String)
            background(
                    "var r = new RestMessage('global."
                        + name
                        + "', 'get').execute();"
                        + " r.getErrorCode() + '|' + r.getBody()")
                .get("result");
    assertThat(out).startsWith("CREDENTIAL|").doesNotContain("other-host-secret");
    assertThat(received).isEmpty();

    MvcTestResult noHosts =
        post(
            "/api/v1/table/sys_credential",
            secAdmin,
            credential("basic", alias(), Map.of("user_name", "u", "allowed_hosts", "")));
    assertThat(noHosts).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(noHosts)).contains("\"field\":\"allowed_hosts\"");

    // 폼 번들에 쓰기 전용 secret 입력이 있어야 화면에서 값을 넣을 수 있다
    String bundle = body(get("/api/v1/ui/form/sys_credential", admin));
    assertThat(bundle).contains("\"secret\"", "password2", "allowed_hosts");
  }

  @Test
  void blockedWhenHostIsNotInAllowlistAndCallLimitApplies() {
    String name = "Blocked_" + suffix();
    message(admin, name, null);
    setProperty(admin, RestMessageService.PROP_ALLOWLIST, "");
    String out =
        (String)
            background(
                    "var r = new RestMessage('global."
                        + name
                        + "', 'get').execute();"
                        + " r.haveError() + '|' + r.getErrorCode() + '|' + r.getStatusCode()")
                .get("result");
    assertThat(out).isEqualTo("true|BLOCKED_HOST|0");
    assertThat(received).isEmpty();

    setProperty(admin, RestMessageService.PROP_ALLOWLIST, "127.0.0.1");
    setProperty(admin, RestMessageService.PROP_MAX_CALLS, "2");
    String limited =
        (String)
            background(
                    "var codes = [];"
                        + " for (var i = 0; i < 3; i++) {"
                        + "   codes.push(new RestMessage('global."
                        + name
                        + "', 'get').execute().getErrorCode()); }"
                        + " codes.join(',')")
                .get("result");
    assertThat(limited).isEqualTo(",,CALL_LIMIT");
  }

  // ---------------------------------------------------------------- 원격 Update Set

  @Test
  void remoteUpdateSetIsRetrievedWithOAuthAndMessageUsesTargetCredentialByAlias() {
    String sfx = suffix();
    String alias = "remote_echo_" + sfx;
    // 원본의 연계 client: update_set_source 있는 것과 없는 것 (현재 세트를 정하기 전에 만든다)
    String[] withRole = oauthClient(admin, secAdmin, "update_set_source");
    String[] withoutRole = oauthClient(admin, secAdmin);
    // 원본(demo): REST 메시지를 Update Set에 담아 완료. credential은 캡처되지 않는다
    String set = create(admin, "sys_update_set", Map.of("name", "Outbound " + sfx));
    assertThat(put("/api/v1/updateset/current", admin, Map.of("sysId", set))).hasStatusOk();
    String name = "Moved_" + sfx;
    message(admin, name, alias);
    create(
        secAdmin,
        "sys_credential",
        credential("basic", alias, Map.of("user_name", "src", "secret", "src-secret-1")));
    assertThat(post("/api/v1/updateset/" + set + "/complete", admin, Map.of())).hasStatusOk();
    MvcTestResult exported = get("/api/v1/updateset/" + set + "/export", admin);
    assertThat(body(exported))
        .contains("sys_rest_message")
        .doesNotContain("sys_credential", "src-secret-1");

    // 대상(outtgt)
    String tgtAdmin = TestLogin.bearer(mvc, TARGET, "admin", TARGET_PASSWORD);
    String tgtSec = elevated(TARGET, TARGET_PASSWORD);
    String srcAlias = "src_" + sfx;
    String noRoleAlias = "src_norole_" + sfx;
    create(
        tgtSec,
        "sys_credential",
        credential(
            "oauth_client_credentials",
            srcAlias,
            Map.of(
                "client_id",
                withRole[0],
                "secret",
                withRole[1],
                "token_url",
                base + "/oauth/token")));
    create(
        tgtSec,
        "sys_credential",
        credential(
            "oauth_client_credentials",
            noRoleAlias,
            Map.of(
                "client_id",
                withoutRole[0],
                "secret",
                withoutRole[1],
                "token_url",
                base + "/oauth/token")));
    String inst =
        create(
            tgtAdmin,
            "sys_remote_instance",
            Map.of("name", "demo-src", "url", base, "credential_alias", srcAlias));
    String denied =
        create(
            tgtAdmin,
            "sys_remote_instance",
            Map.of("name", "demo-norole", "url", base, "credential_alias", noRoleAlias));

    // allowlist 밖이면 연결하지 않는다
    setProperty(tgtAdmin, RestMessageService.PROP_ALLOWLIST, "");
    MvcTestResult blocked =
        post("/api/v1/updateset/remote-instances/" + inst + "/test", tgtAdmin, Map.of());
    assertThat(blocked).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(body(blocked)).contains("REMOTE_BLOCKED_HOST");
    setProperty(tgtAdmin, RestMessageService.PROP_ALLOWLIST, "127.0.0.1");

    MvcTestResult noRole =
        post("/api/v1/updateset/remote-instances/" + denied + "/test", tgtAdmin, Map.of());
    assertThat(noRole).hasStatus(HttpStatus.BAD_GATEWAY);
    assertThat(body(noRole)).contains("update_set_source");

    assertThat(post("/api/v1/updateset/remote-instances/" + inst + "/test", tgtAdmin, Map.of()))
        .hasStatusOk();
    MvcTestResult sets = get("/api/v1/updateset/remote-instances/" + inst + "/sets", tgtAdmin);
    assertThat(sets).hasStatusOk();
    assertThat(body(sets)).contains(set);

    MvcTestResult retrieved =
        post(
            "/api/v1/updateset/remote-instances/" + inst + "/retrieve",
            tgtAdmin,
            Map.of("setId", set));
    assertThat(retrieved).as(body(retrieved)).hasStatus(HttpStatus.CREATED);
    String remote = JsonPath.read(body(retrieved), "$.result.sysId");
    MvcTestResult preview =
        post("/api/v1/updateset/remote/" + remote + "/preview", tgtAdmin, Map.of());
    assertThat(preview).hasStatusOk();
    List<String> problems = JsonPath.read(body(preview), "$.result.problems[*].sysId");
    for (String pid : problems) {
      assertThat(
              patch2(
                  "/api/v1/updateset/remote/" + remote + "/problems/" + pid,
                  tgtAdmin,
                  Map.of("resolution", "accept")))
          .hasStatusOk();
    }
    assertThat(post("/api/v1/updateset/remote/" + remote + "/commit", tgtAdmin, Map.of()))
        .hasStatusOk();

    // 대상에 같은 alias로 대상 환경의 credential을 등록하면 이관된 메시지가 그것으로 인증한다
    create(
        tgtSec,
        "sys_credential",
        credential("basic", alias, Map.of("user_name", "tgt", "secret", "tgt-secret-1")));
    received.clear();
    MvcTestResult run =
        post(
            "/api/v1/script/background",
            tgtAdmin,
            Map.of(
                "script",
                "new RestMessage('global."
                    + name
                    + "', 'get').setParam('id', '1').execute().getStatusCode()"));
    assertThat(run).as(body(run)).hasStatusOk();
    assertThat(String.valueOf((Object) JsonPath.read(body(run), "$.result.result")))
        .as(body(run))
        .isIn("200", "200.0");
    assertThat(received.getLast().get("authorization"))
        .isEqualTo(
            "Basic "
                + Base64.getEncoder()
                    .encodeToString("tgt:tgt-secret-1".getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void sourceApiIsOpenToIntegrationTokensOnlyWithRole() {
    String[] withRole = oauthClient(admin, secAdmin, "update_set_source");
    String[] withoutRole = oauthClient(admin, secAdmin);
    assertThat(get("/api/v1/updateset/source/sets", bearer(withRole))).hasStatusOk();
    assertThat(get("/api/v1/updateset/source/sets", bearer(withoutRole)))
        .hasStatus(HttpStatus.FORBIDDEN);
    // 원본 역할이 있어도 다른 Update Set API는 연계 토큰에 닫혀 있다
    assertThat(get("/api/v1/updateset/current", bearer(withRole))).hasStatus(HttpStatus.FORBIDDEN);
  }

  // ---------------------------------------------------------------- 테스트 HTTP 서버

  private void echo(HttpExchange ex) throws IOException {
    Map<String, String> req = new LinkedHashMap<>();
    req.put("path", ex.getRequestURI().getRawPath());
    req.put("query", ex.getRequestURI().getRawQuery());
    ex.getRequestHeaders().forEach((k, v) -> req.put(k.toLowerCase(), String.join(",", v)));
    received.add(req);
    byte[] b = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().add("X-Reply", "echo");
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(200, b.length);
    try (OutputStream o = ex.getResponseBody()) {
      o.write(b);
    }
  }

  /** 원격 원본 흉내: 받은 요청을 같은 서버의 MockMvc로 넘긴다 (OAuth·IntegrationApiFilter를 그대로 거친다) */
  private void forward(HttpExchange ex) throws IOException {
    String auth = ex.getRequestHeaders().getFirst("Authorization");
    String uri = ex.getRequestURI().toString();
    MvcTestResult r;
    if ("POST".equals(ex.getRequestMethod())) {
      String form = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      var req =
          mvc.post()
              .uri(uri)
              .header("Authorization", auth)
              .contentType(MediaType.APPLICATION_FORM_URLENCODED);
      for (String pair : form.split("&")) {
        int eq = pair.indexOf('=');
        if (eq > 0) {
          req =
              req.param(
                  URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                  URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
      }
      r = req.exchange();
    } else {
      r = mvc.get().uri(uri).header("Authorization", auth).exchange();
    }
    byte[] b = body(r).getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(r.getResponse().getStatus(), b.length == 0 ? -1 : b.length);
    if (b.length > 0) {
      try (OutputStream o = ex.getResponseBody()) {
        o.write(b);
      }
    }
    ex.close();
  }

  // ---------------------------------------------------------------- 헬퍼

  private void message(String token, String name, String alias) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("name", name);
    m.put("endpoint", base + "/");
    if (alias != null) {
      m.put("credential_alias", alias);
    }
    String id = create(token, "sys_rest_message", m);
    create(
        token,
        "sys_rest_message_fn",
        Map.of(
            "rest_message", id,
            "name", "get",
            "http_method", "GET",
            "path", "/echo/${id}",
            "query", "{\"q\": \"${id}\"}",
            "headers", "{\"X-Trace\": \"${trace}\"}"));
  }

  private static Map<String, Object> credential(
      String type, String alias, Map<String, Object> extra) {
    Map<String, Object> m = new LinkedHashMap<>(extra);
    m.putIfAbsent("allowed_hosts", "127.0.0.1");
    m.put("name", "cred " + alias);
    m.put("alias", alias);
    m.put("type", type);
    return m;
  }

  /** 원본(demo) OAuth client → {client_id, secret} */
  private String[] oauthClient(String token, String sec, String... roles) {
    String userName = "int_" + suffix();
    String user =
        create(
            token,
            "sys_user",
            Map.of("user_name", userName, "name", userName, "user_type", "integration"));
    for (String role : roles) {
      create(
          token,
          "sys_user_has_role",
          Map.of("user", user, "role", sysIdOf(token, "sys_user_role", "name=" + role)));
    }
    String id = create(token, "sys_oauth_client", Map.of("name", "c_" + suffix(), "user", user));
    MvcTestResult s = post("/api/v1/oauth/clients/" + id + "/secret", sec, Map.of());
    assertThat(s).as(body(s)).hasStatusOk();
    return new String[] {
      JsonPath.read(body(s), "$.result.client_id"), JsonPath.read(body(s), "$.result.client_secret")
    };
  }

  private String bearer(String[] client) {
    MvcTestResult r =
        mvc.post()
            .uri("/oauth/token")
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("grant_type", "client_credentials")
            .param("client_id", client[0])
            .param("client_secret", client[1])
            .exchange();
    assertThat(r).as(body(r)).hasStatusOk();
    return "Bearer " + JsonPath.read(body(r), "$.access_token");
  }

  private String elevated(String tenant, String password) {
    String t = TestLogin.bearer(mvc, tenant, "admin", password);
    assertThat(post("/api/v1/auth/elevate", t, Map.of("roles", List.of("security_admin"))))
        .hasStatus(HttpStatus.NO_CONTENT);
    return t;
  }

  private void setProperty(String token, String name, String value) {
    String id = sysIdOf(token, "sys_properties", "name=" + name);
    assertThat(patch("sys_properties/" + id, token, Map.of("value", value))).hasStatusOk();
  }

  private Map<String, Object> background(String script) {
    MvcTestResult r = post("/api/v1/script/background", admin, Map.of("script", script));
    assertThat(r).as(body(r)).hasStatusOk();
    return JsonPath.read(body(r), "$.result");
  }

  private static String alias() {
    return "test_" + suffix();
  }

  private static String suffix() {
    return UUID.randomUUID().toString().substring(0, 8);
  }

  private String sysIdOf(String token, String table, String query) {
    return JsonPath.read(
        body(get("/api/v1/table/" + table + "?query=" + query, token)), "$.result[0].sys_id");
  }

  private String create(String token, String table, Map<String, Object> values) {
    MvcTestResult r = post("/api/v1/table/" + table, token, values);
    assertThat(r).as(table + " " + body(r)).hasStatus(HttpStatus.CREATED);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  private MvcTestResult get(String uri, String token) {
    return mvc.get().uri(uri).header("Authorization", token).exchange();
  }

  private MvcTestResult post(String uri, String token, Object payload) {
    return mvc.post()
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private MvcTestResult put(String uri, String token, Object payload) {
    return mvc.put()
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private MvcTestResult patch(String path, String token, Object payload) {
    return patch2("/api/v1/table/" + path, token, payload);
  }

  private MvcTestResult patch2(String uri, String token, Object payload) {
    return mvc.patch()
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(JSON.writeValueAsString(payload))
        .exchange();
  }

  private static String body(MvcTestResult r) {
    try {
      return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
