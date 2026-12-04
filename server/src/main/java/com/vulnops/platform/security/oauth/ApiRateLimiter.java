package com.vulnops.platform.security.oauth;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 키별 1분 고정 창 호출 제한 (P-10 §5.3·§5.5): OAuth 클라이언트 API 호출, 토큰 발급 요청. 단일 인스턴스 메모리 기준이며 다중 인스턴스 공유는
 * M10에서 결정한다.
 */
@Component
public class ApiRateLimiter {

  static final long WINDOW_MS = 60_000;
  private static final int PRUNE_THRESHOLD = 10_000;

  private final Map<String, Window> windows = new ConcurrentHashMap<>();
  private final Clock clock;

  @Autowired
  public ApiRateLimiter() {
    this(Clock.systemUTC());
  }

  ApiRateLimiter(Clock clock) {
    this.clock = clock;
  }

  /**
   * @param resetEpochSeconds 현재 창이 끝나는 시각
   * @param retryAfterSeconds 거부됐을 때 다시 시도할 수 있을 때까지 (1 이상)
   */
  public record Decision(
      boolean allowed, int limit, int remaining, long resetEpochSeconds, long retryAfterSeconds) {}

  /** 호출 1회를 센다. 한도를 넘은 호출도 센다 (창이 끝날 때까지 계속 거부). */
  public Decision acquire(String key, int limit) {
    long now = clock.millis();
    if (windows.size() > PRUNE_THRESHOLD) {
      windows.values().removeIf(w -> now - w.start >= WINDOW_MS);
    }
    Window w =
        windows.compute(
            key,
            (k, old) ->
                old == null || now - old.start >= WINDOW_MS
                    ? new Window(now, 1)
                    : new Window(old.start, old.count + 1));
    long resetMs = w.start + WINDOW_MS;
    long retryAfter = Math.max(1, (resetMs - now + 999) / 1000);
    return new Decision(
        w.count <= limit, limit, Math.max(0, limit - w.count), (resetMs + 999) / 1000, retryAfter);
  }

  private record Window(long start, int count) {}
}
