package com.vulnops.platform.security.oauth;

import com.vulnops.common.SysIds;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * {@code sys_api_log} 기록 (P-10 §5.6). 요청 처리 시간에 영향을 주지 않도록 큐에 모았다가 주기적으로 테넌트별 별도 트랜잭션에 배치로 쓴다. 로그
 * 테이블 자체 기록이라 레코드 엔진을 거치지 않는다 (server/CLAUDE.md 예외, SyslogWriter와 같음). 본문·헤더·쿼리스트링은 받지 않는다.
 */
@Component
public class ApiLogWriter {

  public static final String TABLE = "sys_api_log";

  static final int MAX_QUEUE = 10_000;
  static final int MAX_PATH = 1024;
  static final int MAX_CLIENT_ID = 128;
  private static final long FLUSH_INTERVAL_MS = 1000;
  private static final String WRITER = "system:api_log";

  private static final Logger log = LoggerFactory.getLogger(ApiLogWriter.class);

  private final TenantJdbc tenantJdbc;
  private final ConcurrentLinkedQueue<Entry> queue = new ConcurrentLinkedQueue<>();
  private final AtomicInteger size = new AtomicInteger();
  private final AtomicLong dropped = new AtomicLong();
  private final ScheduledExecutorService scheduler;

  public ApiLogWriter(TenantJdbc tenantJdbc) {
    this.tenantJdbc = tenantJdbc;
    this.scheduler =
        Executors.newSingleThreadScheduledExecutor(r -> {
          Thread t = new Thread(r, "api-log-writer");
          t.setDaemon(true);
          return t;
        });
    scheduler.scheduleWithFixedDelay(
        this::flushQuietly, FLUSH_INTERVAL_MS, FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
  }

  /**
   * @param apiType {@code token}/{@code table}/{@code scripted}/{@code other}
   * @param path 쿼리스트링을 뺀 경로
   */
  public record Entry(
      TenantKey tenant,
      UUID client,
      String clientIdText,
      UUID user,
      String apiType,
      String method,
      String path,
      int status,
      long durationMs,
      String clientIp,
      String requestId) {

    public Entry {
      int q = path == null ? -1 : path.indexOf('?');
      if (q >= 0) {
        path = path.substring(0, q);
      }
      path = truncate(path == null ? "" : path, MAX_PATH);
      clientIdText = truncate(clientIdText, MAX_CLIENT_ID);
      // 컬럼 길이를 넘는 값 하나가 배치 INSERT 전체를 실패시키지 않도록 (method varchar(10), client_ip varchar(45))
      method = truncate(method == null ? "" : method, 10);
      clientIp = truncate(clientIp, 45);
    }
  }

  /** 큐가 가득 차면 버리고 개수만 센다 (로그 때문에 메모리가 늘거나 요청이 막히지 않도록). */
  public void submit(Entry entry) {
    if (size.incrementAndGet() > MAX_QUEUE) {
      size.decrementAndGet();
      dropped.incrementAndGet();
      return;
    }
    queue.add(entry);
  }

  /** 큐에 쌓인 로그를 지금 쓴다 (테스트·종료 시). */
  public synchronized void flush() {
    List<Entry> batch = new ArrayList<>();
    Entry e;
    while ((e = queue.poll()) != null) {
      size.decrementAndGet();
      batch.add(e);
    }
    long lost = dropped.getAndSet(0);
    if (lost > 0) {
      log.warn("sys_api_log queue is full; dropped {} entries", lost);
    }
    Map<TenantKey, List<Entry>> byTenant = new LinkedHashMap<>();
    batch.forEach(x -> byTenant.computeIfAbsent(x.tenant(), k -> new ArrayList<>()).add(x));
    byTenant.forEach(this::write);
  }

  @PreDestroy
  void shutdown() {
    scheduler.shutdownNow();
    flushQuietly();
  }

  private void flushQuietly() {
    try {
      flush();
    } catch (RuntimeException ex) {
      log.warn("Failed to write sys_api_log: {}", ex.getClass().getSimpleName());
    }
  }

  private void write(TenantKey tenant, List<Entry> entries) {
    try {
      tenantJdbc.inNewTenantTransaction(
          tenant,
          jdbc -> {
            for (Entry e : entries) {
              jdbc.sql(
                      "INSERT INTO \"sys_api_log\" (\"sys_id\", \"sys_created_by\", \"sys_updated_by\","
                          + " \"client\", \"client_id_text\", \"user\", \"api_type\", \"method\","
                          + " \"path\", \"status\", \"duration_ms\", \"client_ip\", \"request_id\")"
                          + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                  .params(
                      SysIds.newId(),
                      WRITER,
                      WRITER,
                      e.client(),
                      e.clientIdText(),
                      e.user(),
                      e.apiType(),
                      e.method(),
                      e.path(),
                      e.status(),
                      (int) Math.min(Integer.MAX_VALUE, e.durationMs()),
                      e.clientIp(),
                      e.requestId())
                  .update();
            }
            return null;
          });
    } catch (RuntimeException ex) {
      log.warn(
          "Failed to write sys_api_log ({}, {} entries): {}",
          tenant.value(),
          entries.size(),
          ex.getClass().getSimpleName());
    }
  }

  private static String truncate(String s, int max) {
    return s == null || s.length() <= max ? s : s.substring(0, max);
  }
}
