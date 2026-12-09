package com.vulnops.platform.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.jayway.jsonpath.JsonPath;
import com.vulnops.AbstractIntegrationTest;
import com.vulnops.common.ApiException;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.support.TestLogin;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

/** P-12 §B.3~B.5 알림. 실행기를 끄고 작업을 직접 실행해, 발송 전의 메일(본문 포함)을 확인한다. */
class NotificationTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final RecordContext SYSTEM = RecordContext.system(TENANT);
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String PASSWORD = "notification-user-pw-1";

  @DynamicPropertySource
  static void jobs(DynamicPropertyRegistry r) {
    r.add("vulnops.jobs.enabled", () -> "false");
    r.add("vulnops.site.public-url", () -> "https://vulnops.example");
  }

  @Autowired MockMvcTester mvc;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired RecordService records;
  @Autowired NotificationService notifications;
  @Autowired List<JobHandler> handlers;

  private String admin;

  @BeforeEach
  void setUp() {
    admin = TestLogin.bearer(mvc, DEMO, "admin", ADMIN_PASSWORD);
    runJobs(); // 앞 테스트가 남긴 작업
  }

  @Test
  void recordNotificationIsRenderedForEachRecipient() {
    UUID ko = user("ko", "ko", "admin");
    UUID en = user("en", "en", "admin");
    String tag = unique("t");
    String id =
        notification(
            Map.of(
                "name",
                unique("n"),
                "table_name",
                "sys_user_group",
                "condition",
                "descriptionLIKE" + tag,
                "recipient_fields",
                "manager",
                "recipient_users",
                userName(en),
                "subject",
                "New ${name}",
                "body",
                "<p>${description} / ${manager.name} / ${parent.name|default:none} / ${record.link}"
                    + " / ${recipient.name}</p>"));
    translate(id, "subject", "ko", "새 그룹 ${name}");

    UUID group = insertGroup(unique("g") + "\nBcc: x", "<b>" + tag + "</b>", ko);
    runJobs();

    Map<UUID, Map<String, Object>> mails = mails(group);
    assertThat(mails).containsOnlyKeys(ko, en);
    Map<String, Object> toKo = mails.get(ko);
    assertThat((String) toKo.get("subject")).startsWith("새 그룹 ").doesNotContain("\n");
    assertThat((String) toKo.get("body_html"))
        .contains("&lt;b&gt;" + tag + "&lt;/b&gt;")
        .contains(" / none / ")
        .contains("<a href=\"https://vulnops.example/app/sys_user_group/" + group + "\">")
        .contains("/ ko-user</p>");
    assertThat((String) toKo.get("body_text"))
        .contains("(https://vulnops.example/app/sys_user_group/");
    assertThat((String) mails.get(en).get("subject")).startsWith("New ");
    assertThat(
            count("sys_email_log WHERE document = '" + group + "' AND notification = '" + id + "'"))
        .isEqualTo(2);
  }

  @Test
  void recipientsWhoCannotReadTheRecordAreSkipped() {
    UUID plain = user("plain", "en", null);
    UUID boss = user("boss", "en", "admin");
    String id =
        notification(
            Map.of(
                "name",
                unique("n"),
                "table_name",
                "sys_email_account",
                "action_insert",
                false,
                "action_update",
                true,
                "frequency",
                "every",
                "recipient_users",
                userName(plain) + ", " + userName(boss),
                "subject",
                "Mail ${from_name}",
                "body",
                "<p>${from_name}</p>"));
    UUID account =
        tenantJdbc.inTenant(
            TENANT, j -> j.sql("SELECT sys_id FROM sys_email_account").query(UUID.class).single());
    records.update(
        SYSTEM, "sys_email_account", account, Map.of("from_name", "IT " + id), null, false);
    runJobs();
    Map<UUID, Map<String, Object>> mails = mails(account);
    assertThat(mails.get(plain))
        .containsEntry("state", "skipped")
        .containsEntry("reason", "no_access");
    assertThat(mails.get(plain).get("body_html")).isNull();
    assertThat(mails.get(boss)).containsEntry("state", "ready");
    assertThat((String) mails.get(boss).get("body_html")).contains("IT " + id);
    records.update(SYSTEM, "sys_email_account", account, Map.of("from_name", ""), null, false);
    patch(Notification.TABLE + "/" + id, Map.of("active", false));
  }

  @Test
  void frequencyDecidesWhichUpdatesSend() {
    UUID to = user("freq", "en", "admin");
    String tag = unique("open");
    Map<String, Object> base = new HashMap<>();
    base.put("table_name", "sys_user_group");
    base.put("action_insert", false);
    base.put("action_update", true);
    base.put("condition", "description=" + tag);
    base.put("recipient_users", userName(to));
    base.put("subject", "Changed ${name} from ${previous.description}");
    base.put("body", "<p>${changes}</p>");
    String match = notification(with(base, "name", unique("match"), "frequency", "on_match"));
    String change =
        notification(
            with(
                base,
                "name",
                unique("change"),
                "frequency",
                "on_change",
                "change_fields",
                "email"));
    String first = notification(with(base, "name", unique("first"), "frequency", "first_only"));
    String every = notification(with(base, "name", unique("every"), "frequency", "every"));

    UUID group = insertGroup(unique("g"), "draft", null);
    runJobs();
    assertThat(sent(group)).isEmpty(); // insert는 고르지 않았다

    update(group, Map.of("description", tag));
    runJobs();
    assertThat(sent(group)).containsExactlyInAnyOrder(match, first, every);
    String subject =
        text(
            "SELECT subject FROM sys_email WHERE document = '"
                + group
                + "' AND notification = '"
                + match
                + "'");
    assertThat(subject).endsWith("from draft");
    assertThat(
            text(
                "SELECT body_html FROM sys_email WHERE document = '"
                    + group
                    + "' AND notification = '"
                    + match
                    + "'"))
        .contains("<td>draft</td><td>" + tag + "</td>");

    update(group, Map.of("email", "team@x.io"));
    runJobs();
    assertThat(sent(group)).containsExactlyInAnyOrder(match, first, every, change, every);

    update(group, Map.of("description", "closed"));
    update(group, Map.of("description", tag));
    runJobs();
    assertThat(sent(group))
        .containsExactlyInAnyOrder(match, first, every, change, every, match, every);
  }

  @Test
  void heaviestNotificationWinsPerRecipient() {
    UUID to = user("weight", "en", "admin");
    String tag = unique("w");
    Map<String, Object> base = new HashMap<>();
    base.put("table_name", "sys_user_group");
    base.put("condition", "description=" + tag);
    base.put("recipient_users", userName(to));
    base.put("subject", "s");
    base.put("body", "<p>b</p>");
    notification(with(base, "name", "b" + unique("light"), "weight", 5));
    String heavy = notification(with(base, "name", "c" + unique("heavy"), "weight", 10));
    String tie = notification(with(base, "name", "a" + unique("tie"), "weight", 10));
    String always = notification(with(base, "name", unique("zero"), "weight", 0));
    UUID group = insertGroup(unique("g"), tag, null);
    runJobs();
    assertThat(sent(group)).containsExactlyInAnyOrder(tie, always).doesNotContain(heavy);
  }

  @Test
  void eventNotificationUsesParametersAsRecipients() {
    UUID to = user("event", "en", "admin");
    String event = "test." + unique("e");
    create("sysevent_register", Map.of("name", event, "table_name", "sys_user_group"));
    notification(
        Map.of(
            "name", unique("n"),
            "send_when", "event",
            "event_name", event,
            "table_name", "sys_user_group",
            "event_parm1", true,
            "subject", "${event.name} ${event.parm2}",
            "body", "<p>${name}</p>"));
    String group = unique("g");
    MvcTestResult r =
        send(
            "POST",
            "/api/v1/script/background",
            Map.of(
                "script",
                """
                const g = new Record('sys_user_group');
                g.setValue('name', '%s');
                g.insert();
                gs.eventQueue('%s', g, '%s', 'p2');
                """
                    .formatted(group, event, to)));
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat((Object) JsonPath.read(body(r), "$.result.error")).isNull();
    runJobs();
    assertThat(text("SELECT subject FROM sys_email WHERE recipient = '" + to + "'"))
        .isEqualTo(event + " p2");
  }

  @Test
  void calledNotificationMergesRecipientsAndChecksVariables() {
    UUID own = user("own", "en", "admin");
    UUID extra = user("extra", "en", "admin");
    String name = unique("called");
    notification(
        Map.of(
            "name",
            name,
            "send_when",
            "called",
            "table_name",
            "sys_user_group",
            "recipient_users",
            userName(own),
            "variables",
            "[{\"name\":\"ticket_id\",\"type\":\"string\",\"mandatory\":true},"
                + "{\"name\":\"count\",\"type\":\"integer\",\"default\":\"1\"}]",
            "subject",
            "${var.ticket_id} x${var.count}",
            "body",
            "<p>${name}</p>"));
    UUID group = insertGroup(unique("g"), "d", null);
    RecordContext ctx = SYSTEM;
    assertThatThrownBy(() -> call(ctx, name, group, Map.of()))
        .isInstanceOf(ApiException.class)
        .hasFieldOrPropertyWithValue("code", "NOTIFICATION_VARIABLE");
    assertThatThrownBy(() -> call(ctx, name, group, Map.of("ticket_id", "T1", "other", "x")))
        .isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> call(ctx, name, group, Map.of("ticket_id", "T1", "count", "many")))
        .isInstanceOf(ApiException.class);
    assertThatThrownBy(() -> call(ctx, name, null, Map.of("ticket_id", "T1")))
        .isInstanceOf(ApiException.class)
        .hasFieldOrPropertyWithValue("code", "NOTIFICATION_RECORD");

    NotificationService.CallResult result =
        tenantJdbc.inTenant(
            TENANT,
            j ->
                notifications.call(
                    ctx,
                    name,
                    "sys_user_group",
                    group,
                    List.of(extra),
                    List.of(),
                    Map.of("ticket_id", "T1")));
    assertThat(result.sent()).isTrue();
    assertThat(result.emails()).hasSize(2);
    assertThat(mails(group)).containsOnlyKeys(own, extra);
    assertThat(mails(group).get(extra)).containsEntry("subject", "T1 x1");

    // 꺼진 알림은 보내지 않고 흐름은 계속한다
    String id = text("SELECT sys_id::text FROM sysevent_email_action WHERE name = '" + name + "'");
    patch(Notification.TABLE + "/" + id, Map.of("active", false));
    assertThat(call(ctx, name, group, Map.of("ticket_id", "T2")).sent()).isFalse();
  }

  @Test
  void invalidTemplatesAreRejectedWhenSaved() {
    Map<String, Object> base = new HashMap<>();
    base.put("name", unique("bad"));
    base.put("table_name", "sys_user_group");
    base.put("body", "<p>b</p>");
    assertThat(tryNotification(with(base, "subject", "${nothing}"))).contains("${nothing}");
    assertThat(tryNotification(with(base, "subject", "${var.x}"))).contains("${var.x}");
    assertThat(tryNotification(with(base, "subject", "${event.parm1}"))).contains("${event.parm1}");
    assertThat(tryNotification(with(base, "subject", "${unclosed"))).contains("unclosed");
    assertThat(
            tryCreate(
                Notification.TABLE,
                Map.of(
                    "name", unique("pw"),
                    "table_name", "sys_email_account",
                    "subject", "${password}",
                    "body", "<p>b</p>")))
        .contains("${password}");
    assertThat(tryCreate("sys_email_layout", Map.of("name", unique("l"), "body", "<p>no body</p>")))
        .contains("body");

    String layout =
        create("sys_email_layout", Map.of("name", unique("l"), "body", "<div>${body}</div>"));
    String template =
        create(
            "sysevent_email_template",
            Map.of(
                "name",
                unique("t"),
                "subject",
                "${var.ticket}",
                "body",
                "<p>x</p>",
                "layout",
                layout));
    // 템플릿은 연결한 알림의 발송 시점과 변수로 다시 검사한다
    assertThat(tryNotification(with(base, "body", "", "template", template)))
        .contains("${var.ticket}");
    notification(
        Map.of(
            "name",
            unique("uses"),
            "send_when",
            "called",
            "variables",
            "[{\"name\":\"ticket\"}]",
            "template",
            template));
    MvcTestResult r = send("DELETE", "/api/v1/table/sysevent_email_template/" + template, null);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(409);
    r = send("DELETE", "/api/v1/table/sys_email_layout/" + layout, null);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(409);
  }

  @Test
  void importsAndRolledBackSavesDoNotNotify() {
    UUID to = user("quiet", "en", "admin");
    String tag = unique("q");
    notification(
        Map.of(
            "name",
            unique("n"),
            "table_name",
            "sys_user_group",
            "condition",
            "description=" + tag,
            "recipient_users",
            userName(to),
            "subject",
            "s",
            "body",
            "<p>b</p>"));
    RecordContext commit = SYSTEM.withCaptureMode(CaptureMode.NONE);
    records.insert(commit, "sys_user_group", Map.of("name", unique("g"), "description", tag));
    assertThatThrownBy(() ->
            tenantJdbc.inTenant(
                TENANT,
                j -> {
                  records.insert(
                      SYSTEM, "sys_user_group", Map.of("name", unique("g"), "description", tag));
                  throw new IllegalStateException("rollback");
                }))
        .isInstanceOf(IllegalStateException.class);
    runJobs();
    assertThat(count("sys_email WHERE recipient = '" + to + "'")).isZero();
  }

  @Test
  void usersTurnOffTheirOwnNotificationsButNotMandatoryOnes() {
    UUID me = user("pref", "en", "admin");
    UUID other = user("other", "en", "admin");
    String tag = unique("p");
    Map<String, Object> base = new HashMap<>();
    base.put("table_name", "sys_user_group");
    base.put("condition", "description=" + tag);
    base.put("recipient_users", userName(me) + "," + userName(other));
    base.put("subject", "s");
    base.put("body", "<p>b</p>");
    String optional = notification(with(base, "name", unique("optional")));
    String mandatory = notification(with(base, "name", unique("mandatory"), "mandatory", true));

    String token = TestLogin.bearer(mvc, DEMO, userName(me), PASSWORD);
    MvcTestResult r = send("GET", "/api/v1/notifications/preferences", null, token);
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat(
            JsonPath.<List<String>>read(body(r), "$.result[?(@.sysId == '" + optional + "')].name"))
        .hasSize(1);
    r =
        send(
            "PUT",
            "/api/v1/notifications/preferences/" + optional,
            Map.of("enabled", false),
            token);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(204);
    r =
        send(
            "PUT",
            "/api/v1/notifications/preferences/" + mandatory,
            Map.of("enabled", false),
            token);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(409);
    // 테이블은 직접 쓸 수 없다 (다른 사람의 설정을 바꾸지 못하게)
    r =
        send(
            "POST",
            "/api/v1/table/sys_user_notification",
            Map.of("user", other.toString(), "notification", optional),
            token);
    assertThat(r.getResponse().getStatus()).as(body(r)).isIn(400, 403);
    assertThat(count("sys_user_notification WHERE \"user\" = '" + other + "'")).isZero();

    UUID group = insertGroup(unique("g"), tag, null);
    runJobs();
    assertThat(sentTo(group, me)).containsExactly(mandatory);
    assertThat(sentTo(group, other)).containsExactlyInAnyOrder(optional, mandatory);

    r =
        send(
            "PUT", "/api/v1/notifications/preferences/" + optional, Map.of("enabled", true), token);
    assertThat(r.getResponse().getStatus()).isEqualTo(204);
    assertThat(count("sys_user_notification WHERE \"user\" = '" + me + "'")).isZero();
  }

  @Test
  void previewShowsWhatOnePersonWouldReceiveWithoutSending() {
    UUID boss = user("preview", "en", "admin");
    UUID plain = user("noread", "en", null);
    String id =
        notification(
            Map.of(
                "name", unique("n"),
                "send_when", "called",
                "table_name", "sys_user_group",
                "variables", "[{\"name\":\"ticket\",\"example\":\"T-9\"}]",
                "subject", "${var.ticket} ${name}",
                "body", "<p>${description}</p>"));
    UUID group = insertGroup(unique("g"), "<i>desc</i>", null);
    long before = count("sys_email");
    Map<String, Object> input = Map.of("notification", id, "document", group, "recipient", boss);
    MvcTestResult r = send("POST", "/api/v1/notifications/preview", input);
    assertThat(r).as(body(r)).hasStatusOk();
    assertThat(JsonPath.<String>read(body(r), "$.result.subject")).startsWith("T-9 g");
    assertThat(JsonPath.<String>read(body(r), "$.result.html"))
        .contains("&lt;i&gt;desc&lt;/i&gt;")
        .contains("https://vulnops.example/app/my-notifications");
    r = send("POST", "/api/v1/notifications/preview", with(input, "recipient", plain));
    assertThat(JsonPath.<String>read(body(r), "$.result.skipped")).isEqualTo("no_access");
    assertThat(count("sys_email")).isEqualTo(before);

    String token = TestLogin.bearer(mvc, DEMO, userName(plain), PASSWORD);
    r = send("POST", "/api/v1/notifications/preview", input, token);
    assertThat(r.getResponse().getStatus()).isEqualTo(403);
  }

  @Test
  void variablePickerListsOnlyUsableVariables() {
    MvcTestResult r =
        send(
            "GET",
            "/api/v1/notifications/variables?table=sys_email_account&send_when=called&variables=ticket",
            null);
    assertThat(r).as(body(r)).hasStatusOk();
    List<String> vars = JsonPath.read(body(r), "$.result.variables[*].variable");
    assertThat(vars)
        .contains("${from_name}", "${var.ticket}", "${record.link}", "${recipient.name}")
        .doesNotContain("${password}", "${changes}", "${event.name}", "${previous.from_name}");
    r = send("GET", "/api/v1/notifications/variables?layout=true", null);
    assertThat(JsonPath.<List<String>>read(body(r), "$.result.variables[*].variable"))
        .containsExactly("${body}", "${settings.url}");
  }

  // ---------------------------------------------------------------- 도우미

  private NotificationService.CallResult call(
      RecordContext ctx, String name, UUID group, Map<String, Object> variables) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            notifications.call(
                ctx,
                name,
                group == null ? null : "sys_user_group",
                group,
                List.of(),
                List.of(),
                variables));
  }

  /** 실행기 대신 등록된 작업을 차례로 실행한다 (메일 발송 작업은 실행하지 않는다) */
  private void runJobs() {
    for (int round = 0; round < 5; round++) {
      List<Map<String, Object>> ready =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql(
                          "SELECT sys_id, type, name, payload::text AS payload, sys_created_by AS actor, group_key FROM"
                              + " sys_job WHERE state = 'ready' AND type IN ('event', 'notification')"
                              + " ORDER BY sequence")
                      .query()
                      .listOfRows());
      if (ready.isEmpty()) {
        return;
      }
      for (Map<String, Object> row : ready) {
        JobHandler handler =
            handlers.stream()
                .filter(h -> h.type().equals(row.get("type")))
                .findFirst()
                .orElseThrow();
        Job job =
            new Job(
                (UUID) row.get("sys_id"),
                (String) row.get("type"),
                (String) row.get("name"),
                (String) row.get("payload"),
                UUID.randomUUID(),
                1,
                3,
                null,
                (String) row.get("actor"),
                null,
                0,
                (String) row.get("group_key"));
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
    }
  }

  /** 수신자 → 메일 */
  private Map<UUID, Map<String, Object>> mails(UUID document) {
    Map<UUID, Map<String, Object>> out = new HashMap<>();
    tenantJdbc
        .inTenant(
            TENANT,
            j ->
                j.sql(
                        "SELECT recipient, subject, state, reason, body_html, body_text FROM sys_email"
                            + " WHERE document = ?")
                    .param(document)
                    .query()
                    .listOfRows())
        .forEach(r -> out.put((UUID) r.get("recipient"), r));
    return out;
  }

  /** 이 레코드로 만든 메일의 알림 (등록 순서) */
  private List<String> sent(UUID document) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    "SELECT notification::text FROM sys_email WHERE document = ? ORDER BY"
                        + " sys_created_on")
                .param(document)
                .query(String.class)
                .list());
  }

  /** 이 레코드로 이 사람에게 만든 메일의 알림 */
  private List<String> sentTo(UUID document, UUID recipient) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT notification::text FROM sys_email WHERE document = ? AND recipient = ?")
                .param(document)
                .param(recipient)
                .query(String.class)
                .list());
  }

  private UUID user(String prefix, String language, String role) {
    String name = prefix + "-" + unique("u");
    Map<String, Object> v = new HashMap<>();
    v.put("user_name", name);
    v.put("name", prefix + "-user");
    v.put("email", name + "@x.io");
    v.put("language", language);
    v.put("password_hash", PASSWORD);
    UUID id = records.insert(SYSTEM, "sys_user", v).sysId();
    if (role != null) {
      UUID roleId =
          tenantJdbc.inTenant(
              TENANT,
              j ->
                  j.sql("SELECT sys_id FROM sys_user_role WHERE name = ?")
                      .param(role)
                      .query(UUID.class)
                      .single());
      records.insert(SYSTEM, "sys_user_has_role", Map.of("user", id, "role", roleId));
    }
    return id;
  }

  private String userName(UUID id) {
    return text("SELECT user_name FROM sys_user WHERE sys_id = '" + id + "'");
  }

  private UUID insertGroup(String name, String description, UUID manager) {
    Map<String, Object> v = new HashMap<>();
    v.put("name", name.replace("\n", " "));
    v.put("description", description);
    if (manager != null) {
      v.put("manager", manager);
    }
    RecordData r = records.insert(SYSTEM, "sys_user_group", v);
    if (name.contains("\n")) {
      // 줄바꿈이 든 이름 (화면 입력으로는 넣기 어려운 값)
      tenantJdbc.inTenant(
          TENANT,
          j ->
              j.sql("UPDATE sys_user_group SET name = ? WHERE sys_id = ?")
                  .param(name)
                  .param(r.sysId())
                  .update());
    }
    return r.sysId();
  }

  private void update(UUID group, Map<String, Object> values) {
    records.update(SYSTEM, "sys_user_group", group, values, null, false);
  }

  private void translate(String id, String field, String language, String value) {
    create(
        "sys_translated_text",
        Map.of(
            "tablename", Notification.TABLE,
            "fieldname", field,
            "documentkey", id,
            "language", language,
            "value", value));
  }

  private String notification(Map<String, Object> values) {
    return create(Notification.TABLE, values);
  }

  private String tryNotification(Map<String, Object> values) {
    return tryCreate(Notification.TABLE, values);
  }

  private String create(String table, Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/" + table, values);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(201);
    return JsonPath.read(body(r), "$.result.sys_id");
  }

  /** 거부되면 응답 본문 */
  private String tryCreate(String table, Map<String, Object> values) {
    MvcTestResult r = send("POST", "/api/v1/table/" + table, values);
    assertThat(r.getResponse().getStatus()).as(body(r)).isEqualTo(400);
    return body(r);
  }

  private void patch(String path, Map<String, Object> values) {
    MvcTestResult r = send("PATCH", "/api/v1/table/" + path, values);
    assertThat(r).as(body(r)).hasStatusOk();
  }

  private MvcTestResult send(String method, String uri, Object payload) {
    return send(method, uri, payload, admin);
  }

  private MvcTestResult send(String method, String uri, Object payload, String token) {
    return mvc.method(HttpMethod.valueOf(method))
        .uri(uri)
        .header("Authorization", token)
        .contentType(MediaType.APPLICATION_JSON)
        .content(payload == null ? "" : JSON.writeValueAsString(payload))
        .exchange();
  }

  private static Map<String, Object> with(Map<String, Object> base, Object... pairs) {
    Map<String, Object> out = new HashMap<>(base);
    for (int i = 0; i < pairs.length; i += 2) {
      out.put((String) pairs[i], pairs[i + 1]);
    }
    return out;
  }

  private long count(String from) {
    return tenantJdbc.inTenant(
        TENANT, j -> j.sql("SELECT count(*) FROM " + from).query(Long.class).single());
  }

  private String text(String sql) {
    return tenantJdbc.inTenant(TENANT, j -> j.sql(sql).query(String.class).single());
  }

  private static String unique(String prefix) {
    return prefix + UUID.randomUUID().toString().substring(0, 8);
  }

  private static String body(MvcTestResult r) {
    return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
  }
}
