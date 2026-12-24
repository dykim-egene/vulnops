package com.vulnops.platform.log;

import com.vulnops.common.MessageResolver;
import com.vulnops.common.Msg;
import com.vulnops.common.RequestId;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import com.vulnops.tenant.TenantKey;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.DisconnectedClientHelper;

/**
 * 다른 처리기가 잡지 못한 예외 (P-17 §A.3): 500 일반 메시지와 요청 ID로 답하고 syslog에 예외 클래스·메서드·경로만 남긴다. 예외 메시지에는
 * SQL·입력값이 있을 수 있어 응답과 syslog에 넣지 않는다. 스택트레이스는 서버 로그에서 요청 ID로 찾는다.
 *
 * <p>인증·인가 예외와 상태 코드가 정해진 예외는 원래 처리로 넘긴다. 다른 처리기보다 뒤에 와야 한다.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class ServerErrorHandler {

  /** 같은 오류를 다시 남기기까지의 간격 */
  static final long INTERVAL_NANOS = 60_000_000_000L;

  private static final int MAX_TRACKED = 1000;
  private static final int MAX_PATH = 1024;
  private static final Logger log = LoggerFactory.getLogger(ServerErrorHandler.class);

  private final SyslogWriter syslog;
  private final MessageResolver messages;
  private final Map<Key, Recent> recent = new ConcurrentHashMap<>();

  public ServerErrorHandler(SyslogWriter syslog, MessageResolver messages) {
    this.syslog = syslog;
    this.messages = messages;
  }

  private record Key(TenantKey tenant, String error, String route) {}

  private record Recent(long loggedAt, int omitted) {}

  @ExceptionHandler(Exception.class)
  ResponseEntity<ProblemDetail> handle(
      Exception e, HttpServletRequest request, HttpServletResponse response) throws Exception {
    if (handledElsewhere(e) || response.isCommitted()) {
      throw e;
    }
    // 컨트롤러에서 난 Error는 ServletException에 싸여 온다
    Throwable cause = e instanceof ServletException && e.getCause() != null ? e.getCause() : e;
    log.error("Unhandled error {} {}", request.getMethod(), request.getRequestURI(), cause);
    AuthenticatedUser.current().ifPresent(user -> record(user, cause, request));

    HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
    ProblemDetail body =
        ProblemDetail.forStatusAndDetail(status, messages.resolve(Msg.of("server.error.internal")));
    body.setProperty("code", "INTERNAL_ERROR");
    body.setProperty("request_id", RequestId.current());
    return ResponseEntity.status(status).body(body);
  }

  private static boolean handledElsewhere(Exception e) {
    return e instanceof AccessDeniedException
        || e instanceof AuthenticationException
        || e instanceof ErrorResponse
        || AnnotatedElementUtils.hasAnnotation(e.getClass(), ResponseStatus.class)
        || DisconnectedClientHelper.isClientDisconnectedException(e);
  }

  private void record(AuthenticatedUser user, Throwable cause, HttpServletRequest request) {
    // 경로의 값(sys_id 등)이 달라도 같은 API면 하나로 센다
    Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
    String route = request.getMethod() + " " + pattern;
    int omitted =
        omittedBefore(new Key(user.tenant(), cause.getClass().getName(), route), System.nanoTime());
    if (omitted < 0) {
      return;
    }
    String path = request.getRequestURI();
    String message =
        cause.getClass().getName()
            + " at "
            + request.getMethod()
            + " "
            + (path.length() > MAX_PATH ? path.substring(0, MAX_PATH) : path)
            + (omitted > 0 ? " (" + omitted + " similar errors were not logged)" : "");
    syslog.write(
        user.tenant(),
        user.userName(),
        List.of(new SyslogWriter.Entry(SyslogWriter.Level.ERROR, "server", null, null, message)));
  }

  /** 남길 차례면 그동안 생략한 건수, 생략할 차례면 -1 */
  private int omittedBefore(Key key, long now) {
    if (recent.size() >= MAX_TRACKED) {
      recent.values().removeIf(r -> now - r.loggedAt() >= INTERVAL_NANOS);
    }
    int[] result = new int[1];
    recent.compute(
        key,
        (k, r) -> {
          if (r != null && now - r.loggedAt() < INTERVAL_NANOS) {
            result[0] = -1;
            return new Recent(r.loggedAt(), r.omitted() + 1);
          }
          result[0] = r == null ? 0 : r.omitted();
          return new Recent(now, 0);
        });
    return result[0];
  }
}
