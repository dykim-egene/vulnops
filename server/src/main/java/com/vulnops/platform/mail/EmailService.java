package com.vulnops.platform.mail;

import com.vulnops.common.ApiException;
import com.vulnops.common.DryRun;
import com.vulnops.common.MailRedirect;
import com.vulnops.common.Msg;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.AuditWriter;
import com.vulnops.tenant.TenantJdbc;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.json.JsonMapper;

/** 메일 등록, 시험 메일, 다시 보내기 (P-12 §B.5·B.7). 모든 메일은 {@link #queue}를 거치므로 로그에 빠지지 않는다. */
@Service
public class EmailService {

  static final int MAX_SUBJECT = 500;

  static final int MAX_ADDRESS = 100;

  /** 밀린 메일이 다른 작업을 늦추지 않게 한다 */
  private static final int PRIORITY = 200;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * @param mode 실제로 적용되는 방식
   * @param limitedByEnvironment 고객 설정과 달리 환경이 제한하는지
   * @param serverReady 보낼 서버가 설정되어 있는지
   */
  public record Status(
      String mode, boolean limitedByEnvironment, boolean serverReady, String testAddress) {}

  public record Queued(UUID sysId) {}

  private final TenantJdbc tenantJdbc;
  private final EmailStore store;
  private final JobQueue jobs;
  private final MailSettings settings;
  private final TranslationService translations;
  private final AuditWriter audit;

  EmailService(
      TenantJdbc tenantJdbc,
      EmailStore store,
      JobQueue jobs,
      MailSettings settings,
      TranslationService translations,
      AuditWriter audit) {
    this.tenantJdbc = tenantJdbc;
    this.store = store;
    this.jobs = jobs;
    this.settings = settings;
    this.translations = translations;
    this.audit = audit;
  }

  /** 메일과 발송 작업을 호출자의 트랜잭션에서 등록한다. 저장이 롤백되면 메일도 없다. */
  public UUID queue(RecordContext ctx, EmailRequest original) {
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          EmailRequest request = redirected(jdbc, original);
          if (request == null) {
            return store.insertSkipped(
                jdbc,
                ctx.actor(),
                original,
                MailAddresses.line(original.subject(), MAX_SUBJECT),
                MailAddresses.line(original.address(), MAX_ADDRESS),
                "Live test: the tester has no email address");
          }
          String subject = MailAddresses.line(request.subject(), MAX_SUBJECT);
          String address = MailAddresses.line(request.address(), MAX_ADDRESS);
          DryRun.note("email", address, subject);
          UUID id = store.insert(jdbc, ctx.actor(), request, subject, address);
          enqueue(ctx, id);
          return id;
        });
  }

  /**
   * 워크플로우 실제 실행 시험(P-13 M8.4e-2b)이 보내는 메일은 시험하는 사람에게만 보낸다. 제목 앞에 표시와 원래 받을 사람을 붙인다.
   *
   * @return 바꾼 요청 (바꾸지 않으면 그대로), 시험하는 사람의 주소가 없으면 null
   */
  private static EmailRequest redirected(JdbcClient jdbc, EmailRequest request) {
    UUID tester = MailRedirect.current();
    if (tester == null) {
      return request;
    }
    String address =
        jdbc.sql("SELECT coalesce(\"email\", '') FROM \"sys_user\" WHERE \"sys_id\" = ?")
            .param(tester)
            .query(String.class)
            .optional()
            .orElse("");
    if (!MailAddresses.valid(address)) {
      return null;
    }
    return new EmailRequest(
        request.source(),
        request.notification(),
        request.tableName(),
        request.document(),
        tester,
        address,
        // 원래 받을 사람을 제목에 남겨 시험하는 사람이 수신자 설정을 확인할 수 있게 한다
        (request.address() == null || request.address().isBlank()
                ? "[Live test] "
                : "[Live test to " + request.address() + "] ")
            + request.subject(),
        request.html(),
        request.text());
  }

  /** 보내지 않기로 정한 메일을 기록한다. 발송 로그에 남지만 발송 작업은 만들지 않는다. */
  public UUID skip(RecordContext ctx, EmailRequest request, String reason) {
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc ->
            store.insertSkipped(
                jdbc,
                ctx.actor(),
                request,
                MailAddresses.line(request.subject(), MAX_SUBJECT),
                MailAddresses.line(request.address(), MAX_ADDRESS),
                reason));
  }

  /** 만든 사용자가 나중에 비활성이 되어도 보내도록 플랫폼 작업으로 등록한다. 내용은 이미 정해졌다. */
  private void enqueue(RecordContext ctx, UUID id) {
    jobs.enqueueDerived(
        RecordContext.system(ctx.tenant(), ctx.actor()),
        new JobRequest(
            EmailSendJob.TYPE,
            "Email " + id,
            JSON.writeValueAsString(Map.of("email", id.toString())),
            null,
            PRIORITY,
            EmailStore.GROUP_PREFIX + id));
  }

  public Status status(RecordContext ctx) {
    MailSettings.Effective s = settings.load(ctx.tenant());
    return new Status(
        s.mode().name().toLowerCase(Locale.ROOT),
        s.limitedByEnvironment(),
        s.server() != null,
        s.mode() == MailMode.TEST ? s.testAddress() : null);
  }

  /** 로그인한 본인의 주소로만 보낸다. 발송 방식은 그대로 적용한다. */
  public Queued sendTest(RecordContext ctx) {
    if (ctx.userSysId() == null || ctx.impersonatorName() != null) {
      throw RecordErrors.forbidden();
    }
    String address =
        tenantJdbc.inTenant(
            ctx.tenant(),
            jdbc ->
                jdbc.sql("SELECT coalesce(\"email\", '') FROM \"sys_user\" WHERE \"sys_id\" = ?")
                    .param(ctx.userSysId())
                    .query(String.class)
                    .single());
    if (!MailAddresses.valid(address)) {
      throw RecordErrors.badRequest("MAIL_NO_ADDRESS", Msg.of("server.mail.noAddress"));
    }
    String body = translations.message(ctx, Msg.of("server.mail.testBody"));
    return new Queued(
        queue(
            ctx,
            new EmailRequest(
                "test",
                null,
                null,
                null,
                ctx.userSysId(),
                address,
                translations.message(ctx, Msg.of("server.mail.testSubject")),
                "<p>" + HtmlUtils.htmlEscape(body) + "</p>",
                body)));
  }

  /** 실패했거나 확인이 필요한 메일을 다시 보낸다. 받는 사람과 내용은 바꿀 수 없다. */
  public void resend(RecordContext ctx, UUID id) {
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          EmailStore.Email email = locked(jdbc, id);
          if ("ready".equals(email.state()) || !email.sendable()) {
            throw new ApiException(
                HttpStatus.CONFLICT, "MAIL_STATE", Msg.of("server.mail.notResendable"));
          }
          store.resend(jdbc, id, ctx.actor());
          enqueue(ctx, id);
          audit.event(
              EmailStore.TABLE,
              id,
              "state",
              email.state(),
              "ready",
              ctx.userName(),
              ctx.impersonatorName() == null ? null : "impersonated by " + ctx.impersonatorName());
          return null;
        });
  }

  private EmailStore.Email locked(JdbcClient jdbc, UUID id) {
    return store.lock(jdbc, id).orElseThrow(RecordErrors::recordNotFound);
  }
}
