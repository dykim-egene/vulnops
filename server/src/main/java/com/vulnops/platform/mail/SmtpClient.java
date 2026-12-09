package com.vulnops.platform.mail;

import com.vulnops.platform.mail.SmtpException.Kind;
import com.vulnops.platform.rest.outbound.OutboundAddressPolicy;
import jakarta.annotation.PreDestroy;
import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.eclipse.angus.mail.smtp.SMTPTransport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 메일 한 통을 SMTP로 보낸다 (P-12 §B.1·B.5). 고객 서버는 DNS 결과를 검사한 IP로 직접 연결한다 (SSRF·DNS rebinding). TLS는 인증서와
 * 호스트 이름을 검증한다.
 */
@Component
class SmtpClient {

  /** 응답을 조금씩 보내며 실행기를 붙잡는 서버를 끊는 시간 */
  static final Duration DEADLINE = Duration.ofSeconds(60);

  private static final int CONNECT_TIMEOUT_MS = 10_000;
  private static final int READ_TIMEOUT_MS = 30_000;
  private static final int MAX_ADDRESSES = 2;

  record Mail(String to, String subject, String html, String text, String messageId) {}

  private final boolean allowPrivateNetworks;
  private final SSLSocketFactory tls;
  private final ScheduledExecutorService canceller =
      Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mail-timeout");
        t.setDaemon(true);
        return t;
      });

  @Autowired
  SmtpClient(MailProperties props) {
    this(props.allowPrivateNetworks(), (SSLSocketFactory) SSLSocketFactory.getDefault());
  }

  SmtpClient(boolean allowPrivateNetworks, SSLSocketFactory tls) {
    this.allowPrivateNetworks = allowPrivateNetworks;
    this.tls = tls;
  }

  @PreDestroy
  void close() {
    canceller.shutdownNow();
  }

  void send(MailServer server, Mail mail) throws SmtpException {
    if (!MailAddresses.valid(mail.to())) {
      throw new SmtpException(Kind.BAD_ADDRESS, null);
    }
    Socket socket = connect(server);
    ScheduledFuture<?> deadline =
        canceller.schedule(() -> closeQuietly(socket), DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
    try {
      deliver(server, mail, socket);
    } finally {
      deadline.cancel(false);
      closeQuietly(socket);
    }
  }

  private Socket connect(MailServer server) throws SmtpException {
    InetAddress[] addresses;
    try {
      addresses = InetAddress.getAllByName(server.host());
    } catch (IOException e) {
      throw new SmtpException(Kind.CONNECT, null);
    }
    if (!server.platform() && !allowPrivateNetworks) {
      for (InetAddress a : addresses) {
        if (OutboundAddressPolicy.blocked(a)) {
          throw new SmtpException(Kind.BLOCKED, null);
        }
      }
    }
    for (int i = 0; i < Math.min(addresses.length, MAX_ADDRESSES); i++) {
      Socket socket = new Socket();
      try {
        // 검사한 IP로 연결한다. 호스트 이름이 든 주소라 STARTTLS가 이 이름으로 인증서를 검증한다
        InetAddress pinned = InetAddress.getByAddress(server.host(), addresses[i].getAddress());
        socket.connect(new InetSocketAddress(pinned, server.port()), CONNECT_TIMEOUT_MS);
        socket.setSoTimeout(READ_TIMEOUT_MS);
        return socket;
      } catch (IOException e) {
        closeQuietly(socket);
      }
    }
    throw new SmtpException(Kind.CONNECT, null);
  }

  private void deliver(MailServer server, Mail mail, Socket socket) throws SmtpException {
    Session session = session(server);
    boolean[] dataStarted = {false};
    SMTPTransport transport = null;
    boolean connected = false;
    try {
      MimeMessage message = message(session, server, mail, dataStarted);
      transport = (SMTPTransport) session.getTransport("smtp");
      transport.connect(
          server.security() == MailServer.Security.TLS ? wrap(server, socket) : socket);
      connected = true;
      transport.sendMessage(message, message.getAllRecipients());
    } catch (MessagingException | IOException e) {
      throw failure(e, transport, connected, dataStarted[0]);
    } finally {
      if (transport != null) {
        try {
          transport.close();
        } catch (MessagingException e) {
          // 결과는 이미 정해졌다
        }
      }
    }
  }

  private SSLSocket wrap(MailServer server, Socket socket) throws IOException {
    SSLSocket ssl = (SSLSocket) tls.createSocket(socket, server.host(), server.port(), true);
    SSLParameters params = ssl.getSSLParameters();
    params.setEndpointIdentificationAlgorithm("HTTPS");
    ssl.setSSLParameters(params);
    ssl.startHandshake();
    return ssl;
  }

  private Session session(MailServer server) {
    Properties p = new Properties();
    p.put("mail.smtp.host", server.host());
    p.put("mail.smtp.port", String.valueOf(server.port()));
    p.put("mail.smtp.localhost", domain(server.from()));
    if (server.security() == MailServer.Security.STARTTLS) {
      p.put("mail.smtp.starttls.enable", "true");
      p.put("mail.smtp.starttls.required", "true");
      p.put("mail.smtp.ssl.checkserveridentity", "true");
      p.put("mail.smtp.ssl.socketFactory", tls);
      p.put("mail.smtp.ssl.socketFactory.fallback", "false");
    }
    boolean auth = server.username() != null && !server.username().isBlank();
    if (!auth) {
      return Session.getInstance(p);
    }
    p.put("mail.smtp.auth", "true");
    p.put("mail.smtp.auth.mechanisms", "PLAIN LOGIN");
    p.put("mail.smtp.user", server.username());
    return Session.getInstance(
        p,
        new Authenticator() {
          @Override
          protected PasswordAuthentication getPasswordAuthentication() {
            return new PasswordAuthentication(server.username(), server.password());
          }
        });
  }

  private static MimeMessage message(
      Session session, MailServer server, Mail mail, boolean[] dataStarted)
      throws MessagingException, IOException {
    String utf8 = StandardCharsets.UTF_8.name();
    MimeMessage m =
        new MimeMessage(session) {
          @Override
          protected void updateMessageID() throws MessagingException {
            setHeader("Message-ID", mail.messageId());
          }

          /** 전송 코드가 DATA 명령을 받아들인 서버에 본문을 쓸 때 호출한다 */
          @Override
          public void writeTo(OutputStream os, String[] ignoreList)
              throws IOException, MessagingException {
            dataStarted[0] = true;
            super.writeTo(os, ignoreList);
          }
        };
    m.setFrom(new InternetAddress(server.from(), server.fromName(), utf8));
    if (server.replyTo() != null && !server.replyTo().isBlank()) {
      m.setReplyTo(new InternetAddress[] {new InternetAddress(server.replyTo(), true)});
    }
    m.setRecipient(Message.RecipientType.TO, new InternetAddress(mail.to(), true));
    m.setSubject(mail.subject(), utf8);
    m.setSentDate(new Date());
    // 부재중 자동 응답이 돌아오지 않게 한다 (RFC 3834)
    m.setHeader("Auto-Submitted", "auto-generated");
    MimeBodyPart text = new MimeBodyPart();
    text.setText(mail.text(), utf8);
    MimeBodyPart html = new MimeBodyPart();
    html.setText(mail.html(), utf8, "html");
    m.setContent(new MimeMultipart("alternative", text, html));
    m.saveChanges();
    return m;
  }

  private static SmtpException failure(
      Exception e, SMTPTransport transport, boolean connected, boolean dataStarted) {
    Integer code = code(e);
    if (code == null && !connected && transport != null) {
      code = valid(transport.getLastReturnCode());
    }
    if (e instanceof jakarta.mail.AuthenticationFailedException) {
      return new SmtpException(code != null && code < 500 ? Kind.TEMPORARY : Kind.AUTH, code);
    }
    if (code != null) {
      return new SmtpException(code < 500 ? Kind.TEMPORARY : Kind.REJECTED, code);
    }
    if (dataStarted) {
      return new SmtpException(Kind.NO_RESPONSE, null);
    }
    return new SmtpException(!connected && tlsProblem(e) ? Kind.TLS : Kind.CONNECT, null);
  }

  private static Integer code(Exception e) {
    Exception x = e;
    while (x != null) {
      Integer code =
          switch (x) {
            case SMTPAddressFailedException a -> valid(a.getReturnCode());
            case SMTPSenderFailedException s -> valid(s.getReturnCode());
            case SMTPSendFailedException s -> valid(s.getReturnCode());
            default -> null;
          };
      if (code != null) {
        return code;
      }
      x = x instanceof MessagingException m ? m.getNextException() : null;
    }
    return null;
  }

  /** 거부 응답 코드만. 연결이 끊기면 -1이나 0이 온다 */
  private static Integer valid(int code) {
    return code >= 400 && code <= 599 ? code : null;
  }

  private static boolean tlsProblem(Exception e) {
    for (Throwable x = e; x != null; x = x.getCause()) {
      if (x instanceof SSLException
          || (x instanceof MessagingException m
              && String.valueOf(m.getMessage()).contains("STARTTLS"))) {
        return true;
      }
    }
    return false;
  }

  static String domain(String address) {
    return address.substring(address.lastIndexOf('@') + 1);
  }

  private static void closeQuietly(Socket socket) {
    try {
      socket.close();
    } catch (IOException e) {
      // 닫는 중이다
    }
  }
}
