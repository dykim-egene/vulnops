package com.vulnops.platform.mail;

import com.vulnops.platform.security.crypto.FieldCipher;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** 환경과 고객의 메일 설정을 합친다 (P-12 §B.1·B.2). 비밀번호는 여기서만 복호화하며 API·스크립트로 나가지 않는다. */
@Service
class MailSettings {

  static final String TABLE = "sys_email_account";

  /**
   * @param mode 환경과 고객 중 더 제한적인 방식
   * @param limitedByEnvironment 고객 설정보다 환경이 더 제한적인지
   * @param testAddress 시험 주소 (없으면 null)
   * @param server 보낼 서버. 설정이 없거나 비밀번호를 복호화할 수 없으면 null
   */
  record Effective(
      MailMode mode, boolean limitedByEnvironment, String testAddress, MailServer server) {}

  private record Account(
      UUID sysId,
      MailMode mode,
      String testAddress,
      String fromName,
      String replyTo,
      boolean own,
      String host,
      int port,
      String security,
      String username,
      String password,
      String fromAddress) {}

  private final MailProperties props;
  private final TenantJdbc tenantJdbc;
  private final FieldCipher cipher;

  MailSettings(MailProperties props, TenantJdbc tenantJdbc, FieldCipher cipher) {
    this.props = props;
    this.tenantJdbc = tenantJdbc;
    this.cipher = cipher;
  }

  Effective load(TenantKey tenant) {
    Account a = account(tenant);
    MailMode mode = MailMode.stricter(props.mode(), a.mode());
    String test = a.testAddress() == null ? blankToNull(props.testAddress()) : a.testAddress();
    return new Effective(
        mode, mode != a.mode(), test, a.own() ? ownServer(tenant, a) : platformServer(a));
  }

  /** 보내는 주소는 플랫폼의 것만 쓴다. 다른 고객을 사칭할 수 없게 한다. */
  private MailServer platformServer(Account a) {
    if (props.host().isBlank()) {
      return null;
    }
    return new MailServer(
        true,
        props.host(),
        props.port(),
        props.security(),
        props.username(),
        props.password(),
        props.from(),
        a.fromName() == null ? props.fromName() : a.fromName(),
        a.replyTo());
  }

  private MailServer ownServer(TenantKey tenant, Account a) {
    if (a.host() == null || a.fromAddress() == null) {
      return null;
    }
    String password = null;
    if (a.username() != null) {
      if (a.password() == null) {
        return null;
      }
      try {
        password =
            cipher.decrypt(
                new FieldCipher.Location(tenant, TABLE, a.sysId(), "password"), a.password());
      } catch (FieldCipher.DecryptionException e) {
        return null;
      }
    }
    return new MailServer(
        false,
        a.host(),
        a.port(),
        "tls".equals(a.security()) ? MailServer.Security.TLS : MailServer.Security.STARTTLS,
        a.username(),
        password,
        a.fromAddress(),
        a.fromName(),
        a.replyTo());
  }

  private Account account(TenantKey tenant) {
    return tenantJdbc.inTenant(
        tenant,
        jdbc ->
            jdbc.sql("SELECT * FROM \"sys_email_account\" LIMIT 1")
                .query((rs, i) ->
                    new Account(
                        rs.getObject("sys_id", UUID.class),
                        MailMode.valueOf(rs.getString("mode").toUpperCase(Locale.ROOT)),
                        blankToNull(rs.getString("test_address")),
                        blankToNull(rs.getString("from_name")),
                        blankToNull(rs.getString("reply_to")),
                        "own".equals(rs.getString("server")),
                        blankToNull(rs.getString("host")),
                        rs.getInt("port"),
                        rs.getString("security"),
                        blankToNull(rs.getString("username")),
                        blankToNull(rs.getString("password")),
                        blankToNull(rs.getString("from_address"))))
                .single());
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.trim();
  }
}
