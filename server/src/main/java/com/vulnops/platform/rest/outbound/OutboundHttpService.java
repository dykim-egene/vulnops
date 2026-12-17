package com.vulnops.platform.rest.outbound;

import com.vulnops.common.DryRun;
import com.vulnops.common.Msg;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;
import org.springframework.stereotype.Service;

/**
 * Outbound HTTP 실행 (P-10 §6.5). SSRF 방어: ① 호스트 이름이 테넌트 allowlist에 있어야 하고 ② 연결할 IP는 {@link
 * PolicyDnsResolver}가 해석한 결과만 쓰며 차단 대역이면 연결하지 않는다 (DNS rebinding). 리다이렉트·쿠키·재시도·프록시·압축 해제 없음.
 */
@Service
public class OutboundHttpService {

  public static final int MAX_REQUEST_BYTES = 1024 * 1024;
  public static final int MAX_RESPONSE_BYTES = 5 * 1024 * 1024;
  public static final int MAX_TIMEOUT_MS = 60_000;
  static final Timeout CONNECT_TIMEOUT = Timeout.ofSeconds(5);

  static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
  private static final Pattern HEADER_NAME = Pattern.compile("^[A-Za-z0-9!#$%&'*+.^_`|~-]{1,100}$");
  private static final Set<String> FORBIDDEN_HEADERS =
      Set.of(
          "authorization",
          "cookie",
          "host",
          "content-length",
          "transfer-encoding",
          "connection",
          "upgrade",
          "te",
          "expect");

  /**
   * @param headers 사용자 헤더 (Authorization·Cookie·Host·Proxy-* 금지)
   * @param auth 자격증명 헤더 (이름, 값) — {@link CredentialResolver}만 넣는다. 없으면 null
   */
  public record Request(
      String method,
      URI uri,
      Map<String, String> headers,
      String body,
      Map.Entry<String, String> auth,
      int timeoutMs,
      String allowlist,
      int maxResponseBytes) {

    public Request(
        String method,
        URI uri,
        Map<String, String> headers,
        String body,
        Map.Entry<String, String> auth,
        int timeoutMs,
        String allowlist) {
      this(method, uri, headers, body, auth, timeoutMs, allowlist, MAX_RESPONSE_BYTES);
    }
  }

  /** {@code Set-Cookie}는 빼고, 헤더 이름은 소문자 */
  public record Response(int status, String body, Map<String, List<String>> headers) {}

  private final OutboundProperties props;
  private final CloseableHttpClient client;
  private final PolicyDnsResolver resolver;
  private final ScheduledExecutorService canceller =
      Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "outbound-timeout");
        t.setDaemon(true);
        return t;
      });

  public OutboundHttpService(OutboundProperties props) {
    this.props = props;
    this.resolver = new PolicyDnsResolver(props.allowPrivateNetworks());
    this.client =
        HttpClients.custom()
            .setConnectionManager(
                PoolingHttpClientConnectionManagerBuilder.create()
                    .setDnsResolver(resolver)
                    .setDefaultConnectionConfig(
                        ConnectionConfig.custom().setConnectTimeout(CONNECT_TIMEOUT).build())
                    .setMaxConnTotal(100)
                    .setMaxConnPerRoute(20)
                    .build())
            .disableRedirectHandling()
            .disableCookieManagement()
            .disableAutomaticRetries()
            .disableContentCompression()
            .disableAuthCaching()
            .build();
  }

  @PreDestroy
  void close() throws IOException {
    canceller.shutdownNow();
    client.close();
  }

  /** URL·allowlist·IP 검사만 (원격 인스턴스 저장 전 확인 등) */
  public URI check(String url, String allowlist) {
    URI uri;
    try {
      uri = URI.create(url == null ? "" : url.trim());
    } catch (IllegalArgumentException e) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.url.format"));
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!("https".equals(scheme) || ("http".equals(scheme) && props.allowHttp()))) {
      throw new OutboundException(
          "INVALID_REQUEST",
          props.allowHttp()
              ? Msg.of("server.outbound.httpOnly")
              : Msg.of("server.outbound.httpsOnly"));
    }
    if (uri.getRawUserInfo() != null) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.outbound.userInfo"));
    }
    String host = uri.getHost();
    if (host == null || host.isEmpty()) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.url.noHost"));
    }
    if (!OutboundAddressPolicy.hostAllowed(host, allowlist)) {
      throw new OutboundException("BLOCKED_HOST", Msg.of("server.outbound.blockedHost", host));
    }
    try {
      // IP 리터럴은 연결 시 DNS 해석을 거치지 않을 수 있으므로 여기서도 같은 검사
      resolver.resolve(host);
    } catch (BlockedAddressException e) {
      throw new OutboundException(
          "BLOCKED_ADDRESS", Msg.of("server.outbound.blockedAddress", host));
    } catch (UnknownHostException e) {
      throw new OutboundException("CONNECTION", Msg.of("server.outbound.unknownHost", host));
    }
    return uri;
  }

  public Response execute(Request req) {
    String method = req.method() == null ? "" : req.method().toUpperCase(Locale.ROOT);
    if (!METHODS.contains(method)) {
      throw new OutboundException(
          "INVALID_REQUEST", Msg.of("server.rest.method.unsupportedNamed", req.method()));
    }
    if (DryRun.outboundBlocked()) {
      // 데이터 가져오기 미리 실행: 되돌릴 수 없는 호출이므로 막는다 (P-14 §5.4)
      throw new OutboundException("NOT_ALLOWED", Msg.of("server.outbound.dryRunBlocked"));
    }
    if (DryRun.active()) {
      // 모의 실행: 보내지 않고 정해 둔 응답 (P-13 §10). 쿼리·헤더·본문은 적지 않는다 (비밀값이 있을 수 있다)
      URI u = req.uri();
      DryRun.note(
          "outbound",
          u == null
              ? null
              : u.getScheme() + "://" + u.getHost() + (u.getPath() == null ? "" : u.getPath()),
          method);
      return new Response(200, "", Map.of());
    }
    URI uri = check(req.uri() == null ? null : req.uri().toString(), req.allowlist());
    HttpUriRequestBase request = new HttpUriRequestBase(method, uri);
    if (req.headers() != null) {
      req.headers().forEach((name, value) -> request.addHeader(checkHeader(name, value), value));
    }
    if (req.auth() != null) {
      request.setHeader(req.auth().getKey(), req.auth().getValue());
    }
    if (req.body() != null && !req.body().isEmpty()) {
      if (req.body().getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST_BYTES) {
        throw new OutboundException("INVALID_REQUEST", Msg.of("server.outbound.bodyTooLarge"));
      }
      Header ct = request.getFirstHeader("Content-Type");
      ContentType type =
          ct == null ? ContentType.APPLICATION_JSON : ContentType.parseLenient(ct.getValue());
      request.setEntity(new StringEntity(req.body(), withCharset(type)));
    }
    int timeoutMs = Math.min(Math.max(req.timeoutMs(), 1), MAX_TIMEOUT_MS);
    HttpClientContext context = HttpClientContext.create();
    context.setRequestConfig(
        RequestConfig.custom().setResponseTimeout(Timeout.ofMilliseconds(timeoutMs)).build());
    // 응답 시간 제한은 읽기 간격 기준이라, 조금씩 흘려보내는 응답도 끊도록 전체 기한에서 취소한다
    AtomicBoolean timedOut = new AtomicBoolean();
    ScheduledFuture<?> deadline =
        canceller.schedule(
            () -> {
              timedOut.set(true);
              request.cancel();
            },
            timeoutMs,
            TimeUnit.MILLISECONDS);
    try {
      return client.execute(
          request,
          context,
          response -> {
            Map<String, List<String>> headers = new LinkedHashMap<>();
            for (Header h : response.getHeaders()) {
              String name = h.getName().toLowerCase(Locale.ROOT);
              if (!"set-cookie".equals(name) && !"set-cookie2".equals(name)) {
                headers.computeIfAbsent(name, k -> new java.util.ArrayList<>()).add(h.getValue());
              }
            }
            return new Response(
                response.getCode(), read(response.getEntity(), req.maxResponseBytes()), headers);
          });
    } catch (OutboundException e) {
      throw e;
    } catch (BlockedAddressException e) {
      throw new OutboundException(
          "BLOCKED_ADDRESS", Msg.of("server.outbound.blockedAddress", uri.getHost()));
    } catch (UnknownHostException e) {
      throw new OutboundException(
          "CONNECTION", Msg.of("server.outbound.unknownHost", uri.getHost()));
    } catch (IOException | RuntimeException e) {
      if (timedOut.get() || e instanceof java.net.SocketTimeoutException) {
        throw new OutboundException("TIMEOUT", Msg.of("server.outbound.timeout", timeoutMs));
      }
      throw new OutboundException(
          "CONNECTION",
          Msg.of("server.outbound.connection", e.getClass().getSimpleName(), uri.getHost()));
    } finally {
      deadline.cancel(false);
    }
  }

  private static ContentType withCharset(ContentType type) {
    return type.getCharset() == null ? type.withCharset(StandardCharsets.UTF_8) : type;
  }

  static String checkHeader(String name, String value) {
    if (name == null || !HEADER_NAME.matcher(name).matches()) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.rest.header.name"));
    }
    String lower = name.toLowerCase(Locale.ROOT);
    if (FORBIDDEN_HEADERS.contains(lower) || lower.startsWith("proxy-")) {
      throw new OutboundException(
          "INVALID_REQUEST", Msg.of("server.outbound.headerForbidden", name));
    }
    if (value != null && (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0)) {
      throw new OutboundException("INVALID_REQUEST", Msg.of("server.outbound.headerNewline"));
    }
    return name;
  }

  private static String read(HttpEntity entity, int max) throws IOException {
    if (entity == null) {
      return "";
    }
    if (entity.getContentLength() > max) {
      throw tooLarge(max);
    }
    byte[] bytes;
    try (InputStream in = entity.getContent()) {
      bytes = in == null ? new byte[0] : in.readNBytes(max + 1);
    }
    if (bytes.length > max) {
      throw tooLarge(max);
    }
    Charset charset = StandardCharsets.UTF_8;
    try {
      ContentType type = ContentType.parseLenient(entity.getContentType());
      if (type != null && type.getCharset() != null) {
        charset = type.getCharset();
      }
    } catch (RuntimeException ignored) {
      // 잘못된 Content-Type이면 UTF-8
    }
    return new String(bytes, charset);
  }

  private static OutboundException tooLarge(int max) {
    return new OutboundException(
        "RESPONSE_TOO_LARGE", Msg.of("server.outbound.responseTooLarge", (max / (1024 * 1024))));
  }

  /** 차단 대역으로 해석된 호스트 */
  static final class BlockedAddressException extends UnknownHostException {
    BlockedAddressException(String host) {
      super("Blocked address: " + host);
    }
  }

  /** 한 번 해석해 모든 주소를 검사하고, 통과한 주소만 커넥션 매니저에 넘긴다 (DNS rebinding 방지) */
  static final class PolicyDnsResolver implements DnsResolver {

    private final boolean allowPrivate;

    PolicyDnsResolver(boolean allowPrivate) {
      this.allowPrivate = allowPrivate;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
      InetAddress[] addresses = SystemDefaultDnsResolver.INSTANCE.resolve(host);
      if (!allowPrivate) {
        for (InetAddress a : addresses) {
          if (OutboundAddressPolicy.blocked(a)) {
            throw new BlockedAddressException(host);
          }
        }
      }
      return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
      return SystemDefaultDnsResolver.INSTANCE.resolveCanonicalHostname(host);
    }
  }
}
