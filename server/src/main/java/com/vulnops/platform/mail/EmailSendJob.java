package com.vulnops.platform.mail;

import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobFailedException;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobRetryException;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.json.JsonMapper;

/**
 * 메일 한 통 발송 (P-12 §B.5). 연결하기 전에 {@code sending}을 커밋하고, {@code sending}인 메일은 다시 보내지 않는다. 그래서 발송 뒤
 * 결과를 저장하지 못해도 두 번 가지 않고 {@code needs_check}로 남는다.
 */
@Component
class EmailSendJob implements JobHandler {

  static final String TYPE = "email_send";
  static final int MAX_ATTEMPTS = 5;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final TenantJdbc tenantJdbc;
  private final EmailStore store;
  private final MailSettings settings;
  private final MailProperties props;
  private final SmtpClient smtp;
  private final String environment;

  EmailSendJob(
      TenantJdbc tenantJdbc,
      EmailStore store,
      MailSettings settings,
      MailProperties props,
      SmtpClient smtp,
      @Value("${vulnops.instance.name:local}") String environment) {
    this.tenantJdbc = tenantJdbc;
    this.store = store;
    this.settings = settings;
    this.props = props;
    this.smtp = smtp;
    this.environment = environment;
  }

  @Override
  public String type() {
    return TYPE;
  }

  @Override
  public Mode mode() {
    return Mode.EXTERNAL;
  }

  @Override
  public Duration timeout() {
    return Duration.ofMinutes(2);
  }

  @Override
  public int maxAttempts() {
    return MAX_ATTEMPTS;
  }

  @Override
  public void reconcile(JdbcClient jdbc) {
    store.reconcile(jdbc);
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    UUID id = UUID.fromString(JSON.readTree(job.payload()).path("email").asString());
    TenantKey tenant = ctx.tenant();
    MailSettings.Effective s = settings.load(tenant);
    SmtpClient.Mail mail = tenantJdbc.inTenant(tenant, jdbc -> prepare(jdbc, id, s));
    if (mail == null) {
      return;
    }
    long start = System.nanoTime();
    try {
      smtp.send(s.server(), mail);
    } catch (SmtpException e) {
      fail(tenant, id, job, e, since(start));
      return;
    }
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          store.sent(jdbc, id, since(start));
          return null;
        });
  }

  /** 보낼 메일. 보내지 않기로 했으면 이유를 남기고 null */
  private SmtpClient.Mail prepare(JdbcClient jdbc, UUID id, MailSettings.Effective s) {
    EmailStore.Email email = store.lock(jdbc, id).filter(EmailStore.Email::sendable).orElse(null);
    if (email == null) {
      return null;
    }
    if (s.mode() == MailMode.OFF) {
      store.skipped(jdbc, id, "mode_off");
      return null;
    }
    if (s.mode() == MailMode.TEST && s.testAddress() == null) {
      store.skipped(jdbc, id, "no_test_address");
      return null;
    }
    if (s.server() == null) {
      store.failed(jdbc, id, "not_configured", null, null);
      return null;
    }
    if (s.server().platform()) {
      store
          .overLimit(jdbc, props.hourlyLimit())
          .ifPresent(wait -> {
            throw JobRetryException.postponed("The hourly mail limit was reached", wait);
          });
    }
    String messageId = "<" + id + "@" + SmtpClient.domain(s.server().from()) + ">";
    if (s.mode() == MailMode.ON) {
      store.sending(jdbc, id, s.server(), email.address(), messageId);
      return new SmtpClient.Mail(
          email.address(), email.subject(), email.html(), email.text(), messageId);
    }
    store.sending(jdbc, id, s.server(), s.testAddress(), messageId);
    String note = "Original recipient: " + email.address();
    return new SmtpClient.Mail(
        s.testAddress(),
        "[" + environment + "] " + email.subject(),
        "<p>" + HtmlUtils.htmlEscape(note) + "</p><hr>" + email.html(),
        note + "\n\n" + email.text(),
        messageId);
  }

  private void fail(TenantKey tenant, UUID id, Job job, SmtpException e, Duration took) {
    SmtpException.Kind kind = e.kind();
    boolean retry = kind.retry && job.attempts() < job.maxAttempts();
    tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          if (retry) {
            store.retryLater(jdbc, id, kind.reason, e.code(), took);
          } else if (kind == SmtpException.Kind.NO_RESPONSE) {
            store.needsCheck(jdbc, id, kind.reason, took);
          } else {
            store.failed(jdbc, id, kind.reason, e.code(), took);
          }
          return null;
        });
    String message =
        "Mail was not sent: " + kind.reason + (e.code() == null ? "" : " (" + e.code() + ")");
    throw retry ? JobRetryException.failed(message) : new JobFailedException(message);
  }

  private static Duration since(long start) {
    return Duration.ofNanos(System.nanoTime() - start);
  }
}
