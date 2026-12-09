package com.vulnops.platform.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.job.RetentionJob;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.security.crypto.FieldCipher;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/** P-12 §B.1·B.2·B.5·B.7 메일 설정, 발송, 발송 로그 */
class EmailTests extends AbstractIntegrationTest {

  private static final FakeSmtpServer SMTP = new FakeSmtpServer(null, false);
  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @DynamicPropertySource
  static void mail(DynamicPropertyRegistry r) {
    r.add("vulnops.mail.mode", () -> "on");
    r.add("vulnops.mail.host", () -> "127.0.0.1");
    r.add("vulnops.mail.port", SMTP::port);
    r.add("vulnops.mail.security", () -> "none");
    r.add("vulnops.mail.from", () -> "no-reply@platform.example");
    r.add("vulnops.jobs.poll-interval", () -> "200ms");
  }

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired EmailService emails;
  @Autowired RecordService records;
  @Autowired RetentionJob retention;
  @Autowired FieldCipher cipher;

  private String admin;
  private String account;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    account = text("SELECT sys_id::text FROM sys_email_account");
  }

  @AfterEach
  void resetAccount() {
    sql(
        "UPDATE sys_email_account SET mode = 'on', server = 'platform', test_address = NULL, host ="
            + " NULL, port = NULL, username = NULL, password = NULL, from_address = NULL, from_name"
            + " = NULL");
  }

  @Test
  void sentMailIsLoggedAndItsBodyIsRemoved() {
    String to = address("ok");
    UUID id = queue(to);
    await(() -> "sent".equals(state(id)));
    assertThat(SMTP.to(to))
        .singleElement()
        .satisfies(m -> assertThat(m.data()).contains("no-reply@platform.example"));
    assertThat(log(id)).containsExactly("queued:null:0", "sent:null:1");
    assertThat(
            text(
                "SELECT coalesce(body_html, '-') || coalesce(body_text, '-') FROM sys_email WHERE"
                    + " sys_id = '"
                    + id
                    + "'"))
        .isEqualTo("--");
    assertThat(
            count(
                "sys_email_log WHERE email = '"
                    + id
                    + "' AND address = '"
                    + to
                    + "' AND subject = 'Subject Bcc: x' AND server = 'platform'"))
        .isEqualTo(1); // 등록할 때는 서버가 정해지지 않았다
  }

  @Test
  void rolledBackSaveLeavesNoMail() {
    String to = address("rollback");
    assertThatThrownBy(() ->
            tenantJdbc.inTenant(
                TENANT,
                j -> {
                  queue(to);
                  throw new IllegalStateException("rollback");
                }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(count("sys_email WHERE address = '" + to + "'")).isZero();
    assertThat(count("sys_email_log WHERE address = '" + to + "'")).isZero();
  }

  @Test
  void temporaryErrorsAreRetriedAndPermanentOnesAreNot() {
    UUID temp = queue(address("temp"));
    await(() -> log(temp).contains("retry:temporary:1"));
    await(() -> count("sys_job WHERE " + job(temp) + " AND state = 'ready' AND attempts = 1") == 1);
    sql("UPDATE sys_job SET run_at = now() WHERE " + job(temp));
    await(() -> "sent".equals(state(temp)));
    assertThat(log(temp)).containsExactly("queued:null:0", "retry:temporary:1", "sent:null:2");

    UUID rejected = queue(address("reject"));
    await(() -> "failed".equals(state(rejected)));
    assertThat(log(rejected)).containsExactly("queued:null:0", "failed:rejected:1");
    // 메일 서버의 응답 문장(주소 포함)은 남기지 않는다
    await(() -> count("sys_job WHERE " + job(rejected) + " AND state = 'failed'") == 1);
    assertThat(text("SELECT last_error FROM sys_job WHERE " + job(rejected)))
        .isEqualTo("Mail was not sent: rejected (550)");
  }

  @Test
  void unconfirmedMailNeedsCheckingAndCanBeSentAgainByAdmin() {
    String to = address("drop");
    UUID id = queue(to);
    await(() -> "needs_check".equals(state(id)));
    assertThat(SMTP.to(to)).hasSize(1);
    await(() -> count("sys_job WHERE " + job(id) + " AND state = 'failed'") == 1);
    assertThat(send("POST", "/api/v1/email/" + id + "/resend", admin, null))
        .hasStatus(HttpStatus.NO_CONTENT);
    await(() -> SMTP.to(to).size() == 2 && "needs_check".equals(state(id)));
    assertThat(log(id))
        .containsExactly(
            "queued:null:0",
            "needs_check:no_response:1",
            "resend:null:1",
            "needs_check:no_response:2");
    assertThat(
            count(
                "sys_email_log WHERE email = '"
                    + id
                    + "' AND event = 'resend' AND sys_created_by"
                    + " = 'admin'"))
        .isEqualTo(1);
    assertThat(count("sys_audit WHERE tablename = 'sys_email' AND documentkey = '" + id + "'"))
        .isEqualTo(1);

    UUID sent = queue(address("ok"));
    await(() -> "sent".equals(state(sent)));
    assertThat(send("POST", "/api/v1/email/" + sent + "/resend", admin, null))
        .hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void interruptedSendingIsNotRepeated() {
    String to = address("ok");
    UUID id = queue(to);
    await(() -> count("sys_job WHERE " + job(id) + " AND state = 'done'") == 1);
    // 보낸 뒤 결과를 저장하지 못하고 서버가 꺼진 상태
    sql(
        "UPDATE sys_job SET state = 'running', lease_until = now() - interval '1 minute' WHERE "
            + job(id));
    sql("UPDATE sys_email SET state = 'sending' WHERE sys_id = '" + id + "'");
    await(() -> "needs_check".equals(state(id)));
    assertThat(log(id)).endsWith("needs_check:interrupted:1");
    assertThat(SMTP.to(to)).hasSize(1);
  }

  @Test
  void modesDecideWhoReceivesMail() {
    patch(Map.of("mode", "off"));
    String off = address("ok");
    UUID skipped = queue(off);
    await(() -> "skipped".equals(state(skipped)));
    assertThat(log(skipped)).containsExactly("queued:null:0", "skipped:mode_off:0");
    assertThat(SMTP.to(off)).isEmpty();

    String test = address("inbox");
    patch(Map.of("mode", "test", "test_address", test));
    String real = address("ok");
    UUID id = queue(real);
    await(() -> "sent".equals(state(id)));
    assertThat(SMTP.to(real)).isEmpty();
    assertThat(SMTP.to(test))
        .singleElement()
        .satisfies(m -> assertThat(m.data()).contains("[local] Subject").contains(real));
    assertThat(text("SELECT delivered_to FROM sys_email WHERE sys_id = '" + id + "'"))
        .isEqualTo(test);
  }

  @Test
  void environmentLimitsTheCustomerEvenWithAnOwnServer() {
    patch(ownServer("smtp.customer.example", "first-secret"));
    for (MailMode limit : new MailMode[] {MailMode.OFF, MailMode.TEST}) {
      MailSettings.Effective s =
          new MailSettings(environment(limit), tenantJdbc, cipher).load(TENANT);
      assertThat(s.mode()).isEqualTo(limit);
      assertThat(s.limitedByEnvironment()).isTrue();
      assertThat(s.server().platform()).isFalse();
    }
    assertThat(new MailSettings(environment(MailMode.ON), tenantJdbc, cipher).load(TENANT).mode())
        .isEqualTo(MailMode.ON);
  }

  @Test
  void hourlyLimitDelaysMailWithoutLosingIt() {
    String marker = address("limit");
    sql(
        "INSERT INTO sys_email_log (sys_id, sys_created_by, sys_updated_by, email, event, source,"
            + " address, subject, server) SELECT gen_random_uuid(), 'x', 'x', gen_random_uuid(),"
            + " 'sent', 'test', '"
            + marker
            + "', 's', 'platform' FROM generate_series(1, 1000)");
    UUID id;
    try {
      id = queue(address("ok"));
      await(() ->
          count(
                  "sys_job WHERE "
                      + job(id)
                      + " AND state = 'ready' AND attempts = 0 AND run_at > now() + interval '30"
                      + " minutes'")
              == 1);
      assertThat(state(id)).isEqualTo("ready");
    } finally {
      sql("DELETE FROM sys_email_log WHERE address = '" + marker + "'");
    }
    sql("UPDATE sys_job SET run_at = now() WHERE " + job(id));
    await(() -> "sent".equals(state(id)));
  }

  @Test
  void testMailGoesOnlyToTheLoggedInAdmin() {
    sql("UPDATE sys_user SET email = NULL WHERE user_name = 'admin'");
    assertThat(send("POST", "/api/v1/email/test", admin, null)).hasStatus(HttpStatus.BAD_REQUEST);
    String mine = address("me");
    sql("UPDATE sys_user SET email = '" + mine + "' WHERE user_name = 'admin'");
    MvcTestResult r = send("POST", "/api/v1/email/test", admin, Map.of("to", address("other")));
    assertThat(r).as(body(r)).hasStatusOk();
    UUID id = UUID.fromString(JsonPath.read(body(r), "$.result.sysId"));
    await(() -> "sent".equals(state(id)));
    assertThat(SMTP.to(mine)).hasSize(1);

    MvcTestResult status = send("GET", "/api/v1/email/status", admin, null);
    assertThat((String) JsonPath.read(body(status), "$.result.mode")).isEqualTo("on");
    assertThat((Boolean) JsonPath.read(body(status), "$.result.serverReady")).isTrue();
  }

  @Test
  void onlyAdminsUseMailAndNobodyEditsTheLog() {
    String user = "u" + UUID.randomUUID().toString().substring(0, 8);
    MvcTestResult created =
        send(
            "POST",
            "/api/v1/table/sys_user",
            admin,
            Map.of("user_name", user, "name", user, "password_hash", "mail-user-pw-1"));
    assertThat(created).as(body(created)).hasStatus(HttpStatus.CREATED);
    String token = TestLogin.bearer(mvc, DEMO, user, "mail-user-pw-1");
    assertThat(send("GET", "/api/v1/email/status", token, null)).hasStatus(HttpStatus.FORBIDDEN);
    assertThat(send("POST", "/api/v1/email/test", token, null)).hasStatus(HttpStatus.FORBIDDEN);
    UUID id = queue(address("reject"));
    await(() -> "failed".equals(state(id)));
    assertThat(send("POST", "/api/v1/email/" + id + "/resend", token, null))
        .hasStatus(HttpStatus.FORBIDDEN);
    for (String table : List.of("sys_email", "sys_email_log", "sys_email_account")) {
      MvcTestResult list = send("GET", "/api/v1/table/" + table, token, null);
      assertThat(list.getResponse().getStatus() == 403 || body(list).contains("\"result\":[]"))
          .as(table + body(list))
          .isTrue();
    }

    String row = text("SELECT sys_id::text FROM sys_email_log WHERE email = '" + id + "' LIMIT 1");
    for (String path : List.of("sys_email/" + id, "sys_email_log/" + row)) {
      assertThat(send("PATCH", "/api/v1/table/" + path, admin, Map.of("subject", "x")))
          .hasStatus(HttpStatus.FORBIDDEN);
      assertThat(send("DELETE", "/api/v1/table/" + path, admin, null))
          .hasStatus(HttpStatus.FORBIDDEN);
    }
    // system으로 실행되는 코드도 레코드 엔진으로는 바꿀 수 없다
    assertThatThrownBy(() -> records.delete(SYSTEM, "sys_email_log", UUID.fromString(row), null))
        .isInstanceOf(com.vulnops.common.ApiException.class);
    assertThat(count("sys_email_log WHERE sys_id = '" + row + "'")).isEqualTo(1);
    // 본문은 실패한 메일에도 API로 나오지 않는다
    assertThat(body(send("GET", "/api/v1/table/sys_email/" + id, admin, null)))
        .contains("rejected")
        .doesNotContain("body_html")
        .doesNotContain("secret-body");
  }

  @Test
  void accountIsSingleAndAsksForThePasswordWhenTheServerChanges() {
    assertThat(send("POST", "/api/v1/table/sys_email_account", admin, Map.of("mode", "on")))
        .hasStatus4xxClientError();
    assertThat(count("sys_email_account")).isEqualTo(1);
    assertThat(send("DELETE", "/api/v1/table/sys_email_account/" + account, admin, null))
        .hasStatus(HttpStatus.CONFLICT);

    patch(ownServer("smtp.customer.example", "first-secret"));
    for (Map<String, Object> change :
        List.<Map<String, Object>>of(
            Map.of("host", "evil.example"),
            Map.of("port", 465),
            Map.of("security", "tls"),
            Map.of("username", "other"))) {
      MvcTestResult r = tryPatch(change);
      assertThat(r).as(change + body(r)).hasStatus(HttpStatus.BAD_REQUEST);
      assertThat(body(r)).contains("\"password\"");
    }
    patch(Map.of("from_name", "Customer"));
    patch(Map.of("host", "smtp2.customer.example", "password", "second-secret"));
    assertThat(
            new MailSettings(environment(MailMode.ON), tenantJdbc, cipher)
                .load(TENANT)
                .server()
                .password())
        .isEqualTo("second-secret");

    for (Map<String, Object> bad :
        List.<Map<String, Object>>of(
            Map.of("reply_to", "a@x.io,b@x.io"),
            Map.of("from_name", "a\nBcc: b"),
            Map.of("host", "http://x.io", "password", "p"),
            Map.of("from_address", ""))) {
      assertThat(tryPatch(bad)).as(bad.toString()).hasStatus(HttpStatus.BAD_REQUEST);
    }
    // 비밀번호는 응답·감사·DB에 평문으로 없고 설정은 캡처되지 않는다
    assertThat(body(send("GET", "/api/v1/table/sys_email_account/" + account, admin, null)))
        .doesNotContain("second-secret");
    assertThat(count("sys_email_account WHERE password LIKE '%secret%'")).isZero();
    assertThat(
            count("sys_audit a WHERE tablename = 'sys_email_account' AND a::text LIKE '%-secret%'"))
        .isZero();
    assertThat(count("sys_update_entry WHERE name LIKE 'sys\\_email%'")).isZero();
  }

  @Test
  void mailAndLogHaveTheirOwnRetention() {
    UUID id = queue(address("ok"));
    await(() -> "sent".equals(state(id)));
    UUID recent = queue(address("ok"));
    await(() -> "sent".equals(state(recent)));
    sql(
        "UPDATE sys_email SET sys_created_on = now() - interval '91 days' WHERE sys_id = '"
            + id
            + "'");
    sql(
        "UPDATE sys_email_log SET sys_created_on = now() - interval '91 days' WHERE email = '"
            + id
            + "'");
    retention.run(SYSTEM, null);
    assertThat(count("sys_email WHERE sys_id = '" + id + "'")).isZero();
    assertThat(log(id)).hasSize(2);
    assertThat(count("sys_email WHERE sys_id = '" + recent + "'")).isEqualTo(1);
    sql(
        "UPDATE sys_email_log SET sys_created_on = now() - interval '366 days' WHERE email = '"
            + id
            + "'");
    retention.run(SYSTEM, null);
    assertThat(log(id)).isEmpty();
    assertThat(log(recent)).hasSize(2);
  }

  // ---------------------------------------------------------------- 도우미

  private static MailProperties environment(MailMode mode) {
    return new MailProperties(
        mode, "", "", 587, MailServer.Security.STARTTLS, "", "", "", "VulnOps", 1000, false);
  }

  private static Map<String, Object> ownServer(String host, String password) {
    Map<String, Object> v = new HashMap<>();
    v.put("server", "own");
    v.put("host", host);
    v.put("port", 587);
    v.put("username", "mailer");
    v.put("password", password);
    v.put("from_address", "it@customer.example");
    return v;
  }

  private UUID queue(String to) {
    return emails.queue(
        SYSTEM,
        new EmailRequest(
            "test",
            null,
            null,
            null,
            null,
            to,
            "Subject\r\nBcc: x",
            "<p>secret-body</p>",
            "secret-body"));
  }

  private static String address(String prefix) {
    return prefix + UUID.randomUUID().toString().substring(0, 8) + "@x.io";
  }

  private static String job(UUID email) {
    return "group_key = 'email:" + email + "'";
  }

  private String state(UUID id) {
    return text("SELECT state FROM sys_email WHERE sys_id = '" + id + "'");
  }

  /** {@code 결과:사유:시도} (쌓인 순서) */
  private List<String> log(UUID id) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "SELECT event || ':' || coalesce(reason, 'null') || ':' || attempt FROM"
                        + " sys_email_log WHERE email = ? ORDER BY sys_created_on, sys_id")
                .param(id)
                .query(String.class)
                .list());
  }

  private long count(String from) {
    return tenantJdbc.inTenant(
        TENANT, j -> j.sql("SELECT count(*) FROM " + from).query(Long.class).single());
  }

  private String text(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).single());
  }

  private void sql(String sql) {
    tenantJdbc.inTenant(TENANT, j -> j.sql(sql).update());
  }

  private void patch(Map<String, Object> values) {
    MvcTestResult r = tryPatch(values);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private MvcTestResult tryPatch(Map<String, Object> values) {
    return send("PATCH", "/api/v1/table/sys_email_account/" + account, admin, values);
  }

  private MvcTestResult send(String method, String uri, String token, Object payload) {
    return mvc.method(HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(payload == null ? "" : JSON.writeValueAsString(payload))
        .exchange();
  }

  private static String body(MvcTestResult r) {
    return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }

  private static void await(BooleanSupplier done) {
    long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (!done.getAsBoolean()) {
      assertThat(System.nanoTime()).as("timed out").isLessThan(deadline);
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
