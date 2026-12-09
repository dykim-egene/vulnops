package com.vulnops.platform.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.vulnops.platform.mail.MailServer.Security;
import com.vulnops.platform.mail.SmtpException.Kind;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** P-12 §B.1·B.5 SMTP 연결: TLS·인증서 검증, 차단 IP, 실패 구분 */
class SmtpClientTest {

  @TempDir static Path dir;
  private static SSLSocketFactory localhostCert;
  private static SSLSocketFactory otherCert;

  @BeforeAll
  static void certificates() throws Exception {
    localhostCert = selfSigned("localhost");
    otherCert = selfSigned("other.example");
  }

  @Test
  void sendsOverStartTlsAndTlsWithLogin() throws Exception {
    for (Security security : new Security[] {Security.STARTTLS, Security.TLS}) {
      try (FakeSmtpServer server = new FakeSmtpServer(localhostCert, security == Security.TLS)) {
        new SmtpClient(true, localhostCert)
            .send(
                own("localhost", server.port(), security, FakeSmtpServer.PASSWORD), mail("a@x.io"));
        assertThat(server.received)
            .singleElement()
            .satisfies(r -> {
              assertThat(r.encrypted()).isTrue();
              assertThat(r.authenticated()).isTrue();
              assertThat(r.data())
                  .contains("Message-ID: <1@x.io>")
                  .contains("Auto-Submitted: auto-generated")
                  .contains("text/plain")
                  .contains("text/html");
            });
      }
    }
  }

  @Test
  void refusesServersWithoutTrustedTls() throws Exception {
    SSLSocketFactory system = (SSLSocketFactory) SSLSocketFactory.getDefault();
    for (Security security : new Security[] {Security.STARTTLS, Security.TLS}) {
      boolean implicit = security == Security.TLS;
      // 신뢰하지 않는 인증서
      try (FakeSmtpServer server = new FakeSmtpServer(localhostCert, implicit)) {
        assertKind(new SmtpClient(true, system), server, security, Kind.TLS);
      }
      // 신뢰하지만 다른 호스트의 인증서
      try (FakeSmtpServer server = new FakeSmtpServer(otherCert, implicit)) {
        assertKind(new SmtpClient(true, otherCert), server, security, Kind.TLS);
      }
    }
    // STARTTLS를 지원하지 않는 서버에 평문으로 보내지 않는다
    try (FakeSmtpServer server = new FakeSmtpServer(null, false)) {
      assertKind(new SmtpClient(true, system), server, Security.STARTTLS, Kind.TLS);
    }
  }

  @Test
  void blocksPrivateAddressesOfOwnServersOnly() throws Exception {
    try (FakeSmtpServer server = new FakeSmtpServer(null, false)) {
      SmtpClient client = new SmtpClient(false, localhostCert);
      for (String host : new String[] {"localhost", "127.0.0.1", "169.254.169.254", "10.0.0.1"}) {
        assertThat(failure(client, own(host, server.port(), Security.TLS, "x"), "a@x.io").kind())
            .isEqualTo(Kind.BLOCKED);
      }
      client.send(platform(server.port()), mail("a@x.io"));
      assertThat(server.received).hasSize(1);
    }
  }

  @Test
  void tellsTemporaryPermanentAndUnknownResultsApart() {
    SmtpClient client = new SmtpClient(true, localhostCert);
    try (FakeSmtpServer server = new FakeSmtpServer(localhostCert, false)) {
      MailServer s = platform(server.port());
      assertFailure(client, s, "temp@x.io", Kind.TEMPORARY, 451);
      assertFailure(client, s, "reject@x.io", Kind.REJECTED, 550);
      assertFailure(client, s, "dataerr@x.io", Kind.REJECTED, 554);
      assertFailure(client, s, "drop@x.io", Kind.NO_RESPONSE, null);
      assertFailure(client, s, "a@x.io\r\nRCPT TO:<b@x.io>", Kind.BAD_ADDRESS, null);
      assertFailure(
          client,
          own("localhost", server.port(), Security.STARTTLS, "wrong"),
          "a@x.io",
          Kind.AUTH,
          535);
    }
    FakeSmtpServer closed = new FakeSmtpServer(null, false);
    closed.close();
    assertFailure(client, platform(closed.port()), "a@x.io", Kind.CONNECT, null);
  }

  @Test
  void headersCannotBeInjected() {
    assertThat(MailAddresses.line("a\r\nBcc: b@x.io", 100)).isEqualTo("a Bcc: b@x.io");
    assertThat(MailAddresses.valid("a@x.io")).isTrue();
    for (String bad :
        new String[] {null, "", "a", "a@x.io,b@x.io", "A <a@x.io>", "a@x.io\n", "a b@x.io"}) {
      assertThat(MailAddresses.valid(bad)).as(String.valueOf(bad)).isFalse();
    }
  }

  @Test
  void stricterModeWinsAndSecretsAreNotPrinted() {
    assertThat(MailMode.stricter(MailMode.OFF, MailMode.ON)).isEqualTo(MailMode.OFF);
    assertThat(MailMode.stricter(MailMode.ON, MailMode.TEST)).isEqualTo(MailMode.TEST);
    assertThat(own("h", 1, Security.TLS, "top-secret").toString()).doesNotContain("top-secret");
  }

  // ---------------------------------------------------------------- 도우미

  private static void assertKind(
      SmtpClient client, FakeSmtpServer server, Security security, Kind kind) {
    MailServer s = own("localhost", server.port(), security, FakeSmtpServer.PASSWORD);
    assertThat(failure(client, s, "a@x.io").kind()).isEqualTo(kind);
    assertThat(server.received).isEmpty();
  }

  private static void assertFailure(
      SmtpClient client, MailServer server, String to, Kind kind, Integer code) {
    SmtpException e = failure(client, server, to);
    assertThat(e.kind()).as(to).isEqualTo(kind);
    assertThat(e.code()).as(to).isEqualTo(code);
  }

  private static SmtpException failure(SmtpClient client, MailServer server, String to) {
    SmtpException e =
        catchThrowableOfType(SmtpException.class, () -> client.send(server, mail(to)));
    assertThat(e).as(to).isNotNull();
    return e;
  }

  private static SmtpClient.Mail mail(String to) {
    return new SmtpClient.Mail(to, "제목", "<p>본문</p>", "본문", "<1@x.io>");
  }

  private static MailServer own(String host, int port, Security security, String password) {
    return new MailServer(
        false, host, port, security, FakeSmtpServer.USER, password, "from@x.io", "보낸이", null);
  }

  private static MailServer platform(int port) {
    return new MailServer(
        true, "127.0.0.1", port, Security.NONE, "", "", "from@x.io", "VulnOps", "reply@x.io");
  }

  private static SSLSocketFactory selfSigned(String host) throws Exception {
    Path file = dir.resolve(host + ".p12");
    char[] password = "changeit".toCharArray();
    Process p =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair",
                "-alias",
                "mail",
                "-keyalg",
                "EC",
                "-dname",
                "CN=" + host,
                "-ext",
                "SAN=dns:" + host,
                "-validity",
                "2",
                "-storetype",
                "PKCS12",
                "-storepass",
                "changeit",
                "-keystore",
                file.toString())
            .redirectErrorStream(true)
            .start();
    p.getInputStream().readAllBytes();
    assertThat(p.waitFor()).isZero();
    KeyStore keys = KeyStore.getInstance("PKCS12");
    try (InputStream in = Files.newInputStream(file)) {
      keys.load(in, password);
    }
    KeyStore trusted = KeyStore.getInstance("PKCS12");
    trusted.load(null, null);
    trusted.setCertificateEntry("mail", keys.getCertificate("mail"));
    KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
    kmf.init(keys, password);
    TrustManagerFactory tmf =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
    tmf.init(trusted);
    SSLContext context = SSLContext.getInstance("TLS");
    context.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
    return context.getSocketFactory();
  }
}
