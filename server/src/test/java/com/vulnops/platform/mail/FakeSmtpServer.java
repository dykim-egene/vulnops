package com.vulnops.platform.mail;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 받는 주소로 응답을 정하는 SMTP 서버. {@code reject*}는 영구 거부, {@code temp*}는 처음 한 번 임시 거부, {@code dataerr*}는
 * 본문을 받고 거부, {@code drop*}은 본문을 받고 응답 없이 끊는다.
 */
final class FakeSmtpServer implements AutoCloseable {

  static final String USER = "mailer";
  static final String PASSWORD = "smtp-secret-1";

  record Received(String to, String data, boolean encrypted, boolean authenticated) {}

  final List<Received> received = new CopyOnWriteArrayList<>();
  private final Set<String> refusedOnce = ConcurrentHashMap.newKeySet();
  private final ServerSocket listener;
  private final SSLSocketFactory tls;
  private final boolean implicitTls;
  private final Thread acceptor;

  /**
   * @param tls null이면 암호화를 지원하지 않는다
   */
  FakeSmtpServer(SSLSocketFactory tls, boolean implicitTls) {
    this.tls = tls;
    this.implicitTls = implicitTls;
    try {
      listener = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    acceptor = Thread.ofVirtual().start(this::accept);
  }

  int port() {
    return listener.getLocalPort();
  }

  List<Received> to(String address) {
    return received.stream().filter(r -> r.to().equals(address)).toList();
  }

  private void accept() {
    while (!listener.isClosed()) {
      try {
        Socket s = listener.accept();
        Thread.ofVirtual()
            .start(() -> {
              try (s) {
                talk(implicitTls ? encrypt(s) : s);
              } catch (IOException e) {
                // 클라이언트가 끊었다
              }
            });
      } catch (IOException e) {
        return;
      }
    }
  }

  private SSLSocket encrypt(Socket s) throws IOException {
    SSLSocket ssl = (SSLSocket) tls.createSocket(s, null, s.getPort(), true);
    ssl.setUseClientMode(false);
    ssl.startHandshake();
    return ssl;
  }

  private void talk(Socket socket) throws IOException {
    boolean encrypted = socket instanceof SSLSocket;
    boolean authenticated = false;
    BufferedReader in = reader(socket);
    OutputStream out = socket.getOutputStream();
    if (!encrypted || implicitTls) {
      say(out, "220 fake ESMTP");
    }
    String to = "";
    for (String line = in.readLine(); line != null; line = in.readLine()) {
      String command = line.toUpperCase(java.util.Locale.ROOT);
      if (command.startsWith("EHLO")) {
        say(
            out,
            "250-fake\r\n"
                + (tls != null && !encrypted ? "250-STARTTLS\r\n" : "")
                + "250 AUTH PLAIN LOGIN");
      } else if (command.equals("STARTTLS")) {
        say(out, "220 go ahead");
        SSLSocket ssl = encrypt(socket);
        socket = ssl;
        encrypted = true;
        in = reader(ssl);
        out = ssl.getOutputStream();
      } else if (command.startsWith("AUTH PLAIN")) {
        String token = line.length() > 11 ? line.substring(11) : "";
        if (token.isEmpty()) {
          say(out, "334 ");
          token = in.readLine();
        }
        String plain = new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8);
        authenticated = plain.endsWith("\0" + USER + "\0" + PASSWORD);
        say(out, authenticated ? "235 ok" : "535 bad credentials");
      } else if (command.startsWith("RCPT")) {
        to = line.substring(line.indexOf('<') + 1, line.indexOf('>'));
        if (to.startsWith("reject")) {
          say(out, "550 no such user " + to);
        } else if (to.startsWith("temp") && refusedOnce.add(to)) {
          say(out, "451 try later " + to);
        } else {
          say(out, "250 ok");
        }
      } else if (command.equals("DATA")) {
        say(out, "354 go");
        StringBuilder data = new StringBuilder();
        for (String d = in.readLine(); d != null && !d.equals("."); d = in.readLine()) {
          data.append(d).append('\n');
        }
        if (to.startsWith("drop")) {
          received.add(new Received(to, data.toString(), encrypted, authenticated));
          socket.close();
          return;
        }
        if (to.startsWith("dataerr")) {
          say(out, "554 refused");
        } else {
          received.add(new Received(to, data.toString(), encrypted, authenticated));
          say(out, "250 queued");
        }
      } else if (command.equals("QUIT")) {
        say(out, "221 bye");
        return;
      } else {
        say(out, "250 ok");
      }
    }
  }

  private static BufferedReader reader(Socket s) throws IOException {
    return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
  }

  private static void say(OutputStream out, String line) throws IOException {
    out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
    out.flush();
  }

  /** 포트가 실제로 닫힐 때까지 기다린다. 가상 스레드가 accept에서 깨어나기 전에는 close() 뒤에도 연결을 하나 더 받을 수 있다 */
  @Override
  public void close() {
    try {
      listener.close();
      acceptor.join();
    } catch (IOException e) {
      // 테스트가 끝났다
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
