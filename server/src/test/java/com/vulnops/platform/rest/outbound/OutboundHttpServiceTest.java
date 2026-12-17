package com.vulnops.platform.rest.outbound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.vulnops.common.DryRun;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** P-10 §6.5: SSRF 차단(운영 설정), 리다이렉트 미추종, 응답 크기 제한, 금지 헤더, Set-Cookie 제외. */
class OutboundHttpServiceTest {

  private HttpServer server;
  private String base;

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/ok",
        ex -> {
          byte[] b =
              ("hello " + ex.getRequestHeaders().getFirst("X-Trace"))
                  .getBytes(StandardCharsets.UTF_8);
          ex.getResponseHeaders().add("Set-Cookie", "s=1");
          ex.getResponseHeaders().add("X-Reply", "yes");
          ex.sendResponseHeaders(200, b.length);
          try (OutputStream o = ex.getResponseBody()) {
            o.write(b);
          }
        });
    server.createContext(
        "/redirect",
        ex -> {
          ex.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data/");
          ex.sendResponseHeaders(302, -1);
          ex.close();
        });
    server.createContext(
        "/big",
        ex -> {
          ex.sendResponseHeaders(200, 0);
          try (OutputStream o = ex.getResponseBody()) {
            byte[] chunk = new byte[64 * 1024];
            for (int i = 0; i < 100; i++) {
              o.write(chunk);
            }
          } catch (Exception ignored) {
            // 클라이언트가 끊음
          }
        });
    server.start();
    base = "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private static OutboundHttpService.Request get(String url, String allowlist) {
    return new OutboundHttpService.Request(
        "GET", URI.create(url), Map.of(), null, null, 5000, allowlist);
  }

  @Test
  void dryRunDoesNotSendAndNotesOnlyTheAddress() {
    OutboundHttpService prod = new OutboundHttpService(new OutboundProperties(false, true));
    List<DryRun.Effect> effects = new ArrayList<>();
    OutboundHttpService.Response r =
        DryRun.run(
            effects, () -> prod.execute(get("https://unlisted.example/path?token=secret", "")));
    assertThat(r.status()).isEqualTo(200);
    assertThat(r.body()).isEmpty();
    assertThat(effects)
        .containsExactly(new DryRun.Effect("outbound", "https://unlisted.example/path", "GET"));
    assertThat(DryRun.active()).isFalse();
  }

  /** 데이터 가져오기 미리 실행 (P-14 §5.4): 가짜 응답이 아니라 NOT_ALLOWED로 막고 아무것도 보내지 않는다 */
  @Test
  void blockingDryRunRefusesOutbound() {
    OutboundHttpService dev = new OutboundHttpService(new OutboundProperties(true, true));
    List<DryRun.Effect> effects = new ArrayList<>();
    assertThatThrownBy(
            () -> DryRun.runBlockingOutbound(effects, () -> dev.execute(get(base + "/ok", ""))))
        .isInstanceOfSatisfying(
            OutboundException.class, e -> assertThat(e.code()).isEqualTo("NOT_ALLOWED"));
    assertThat(DryRun.outboundBlocked()).isFalse();
    // 워크플로우 모의 실행은 그대로 가짜 200
    assertThat(DryRun.run(effects, () -> dev.execute(get(base + "/ok", ""))).status())
        .isEqualTo(200);
  }

  @Test
  void productionSettingsBlockLoopbackAndHttpAndUnlistedHosts() throws Exception {
    OutboundHttpService prod = new OutboundHttpService(new OutboundProperties(false, true));
    try {
      // allowlist에 넣어도 사설·루프백 IP는 차단
      assertThatThrownBy(() -> prod.execute(get(base + "/ok", "127.0.0.1")))
          .isInstanceOfSatisfying(
              OutboundException.class, e -> assertThat(e.code()).isEqualTo("BLOCKED_ADDRESS"));
      // 이름이 루프백으로 해석되어도 차단 (DNS 해석 결과 검사)
      String byName = "http://localhost:" + server.getAddress().getPort() + "/ok";
      assertThatThrownBy(() -> prod.execute(get(byName, "localhost")))
          .isInstanceOfSatisfying(
              OutboundException.class, e -> assertThat(e.code()).isEqualTo("BLOCKED_ADDRESS"));
      assertThatThrownBy(
              () -> prod.execute(get("http://169.254.169.254/latest", "169.254.169.254")))
          .isInstanceOfSatisfying(
              OutboundException.class, e -> assertThat(e.code()).isEqualTo("BLOCKED_ADDRESS"));
      assertThatThrownBy(() -> prod.execute(get(base + "/ok", "")))
          .isInstanceOfSatisfying(
              OutboundException.class, e -> assertThat(e.code()).isEqualTo("BLOCKED_HOST"));
    } finally {
      prod.close();
    }
    OutboundHttpService httpsOnly = new OutboundHttpService(new OutboundProperties(true, false));
    try {
      assertThatThrownBy(() -> httpsOnly.execute(get(base + "/ok", "127.0.0.1")))
          .isInstanceOfSatisfying(
              OutboundException.class, e -> assertThat(e.code()).isEqualTo("INVALID_REQUEST"));
    } finally {
      httpsOnly.close();
    }
  }

  @Test
  void callsAllowedHostWithoutFollowingRedirectsOrLeakingCookies() throws Exception {
    OutboundHttpService local = new OutboundHttpService(new OutboundProperties(true, true));
    try {
      OutboundHttpService.Response ok =
          local.execute(
              new OutboundHttpService.Request(
                  "GET",
                  URI.create(base + "/ok"),
                  Map.of("X-Trace", "t1"),
                  null,
                  null,
                  5000,
                  "127.0.0.1"));
      assertThat(ok.status()).isEqualTo(200);
      assertThat(ok.body()).isEqualTo("hello t1");
      assertThat(ok.headers()).containsKey("x-reply").doesNotContainKey("set-cookie");

      OutboundHttpService.Response redirect = local.execute(get(base + "/redirect", "127.0.0.1"));
      assertThat(redirect.status()).isEqualTo(302);

      assertThatThrownBy(() ->
              local.execute(
                  new OutboundHttpService.Request(
                      "GET",
                      URI.create(base + "/big"),
                      Map.of(),
                      null,
                      null,
                      5000,
                      "127.0.0.1",
                      1024 * 1024)))
          .isInstanceOfSatisfying(
              OutboundException.class, e -> assertThat(e.code()).isEqualTo("RESPONSE_TOO_LARGE"));

      for (String h : new String[] {"Authorization", "Cookie", "Host", "Proxy-Authorization"}) {
        assertThatThrownBy(() ->
                local.execute(
                    new OutboundHttpService.Request(
                        "GET",
                        URI.create(base + "/ok"),
                        Map.of(h, "x"),
                        null,
                        null,
                        5000,
                        "127.0.0.1")))
            .as(h)
            .isInstanceOf(OutboundException.class);
      }
      assertThatThrownBy(() -> local.execute(get("http://user:pw@127.0.0.1/ok", "127.0.0.1")))
          .isInstanceOf(OutboundException.class);
    } finally {
      local.close();
    }
  }
}
