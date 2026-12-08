package com.vulnops.platform.security.auth;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 로그인 시도 속도 제한: 키(IP+tenant)별 1분 고정 창 (P-04 §4). 단일 인스턴스 메모리 기준. */
@Component
public class LoginRateLimiter {

  private static final long WINDOW_MS = 60_000;
  private static final int PRUNE_THRESHOLD = 10_000;

  private final Map<String, Window> windows = new ConcurrentHashMap<>();
  private final int limit;
  private final Clock clock;

  @Autowired
  public LoginRateLimiter(AuthProperties props) {
    this(props.loginRateLimitPerMinute(), Clock.systemUTC());
  }

  LoginRateLimiter(int limit, Clock clock) {
    this.limit = limit;
    this.clock = clock;
  }

  /** 허용 횟수를 넘으면 429. */
  public void check(String key) {
    long now = clock.millis();
    if (windows.size() > PRUNE_THRESHOLD) {
      windows.values().removeIf(w -> now - w.start >= WINDOW_MS);
    }
    Window w =
        windows.compute(
            key,
            (k, old) -> {
              if (old == null || now - old.start >= WINDOW_MS) {
                return new Window(now, 1);
              }
              return new Window(old.start, old.count + 1);
            });
    if (w.count > limit) {
      throw new ApiException(
          HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", Msg.of("server.auth.tooManyAttempts"));
    }
  }

  private record Window(long start, int count) {}
}
