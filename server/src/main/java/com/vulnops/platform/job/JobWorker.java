package com.vulnops.platform.job;

import com.vulnops.common.ApiException;
import com.vulnops.common.MailRedirect;
import com.vulnops.common.RequestId;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.script.ScriptException;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantRecord;
import com.vulnops.tenant.TenantStatus;
import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * 작업 큐 실행기 (P-12 §A.2, ADR-011 결정 7). 배정 스레드 하나가 ACTIVE 테넌트를 돌아가며 한 건씩 꺼내고, 처리는 작업마다 가상 스레드에서 한다.
 * 서버 전체와 테넌트별 동시 실행 수를 제한한다.
 *
 * <p>테넌트는 작업이 들어 있는 스키마로만 정한다. payload는 테넌트를 바꿀 수 없다.
 */
@Component
public class JobWorker {

  private static final Logger log = LoggerFactory.getLogger(JobWorker.class);

  /** 처리 시간 상한에 더하는 여유. 시간 제한으로 멈춘 작업이 결과를 저장할 시간이다. */
  private static final Duration LEASE_MARGIN = Duration.ofMinutes(2);

  /** 예약 정의와 큐를 맞추는 간격. 정의가 바뀌거나 회차가 끝나면 바로 맞추고, 이것은 놓친 경우를 위한 것이다 */
  private static final Duration SCHEDULE_INTERVAL = Duration.ofMinutes(1);

  private static final Duration MAX_BACKOFF = Duration.ofHours(1);

  private final JobProperties config;
  private final JobStore store;
  private final JobUserResolver users;
  private final TenantJdbc tenantJdbc;
  private final PlatformTenantRepository tenants;
  private final ObjectProvider<JobHandler> handlerBeans;
  private final ObjectProvider<ScheduleService> schedules;
  private final SyslogWriter syslog;
  private volatile Map<String, JobHandler> handlers;

  private final Queue<TenantKey> woken = new ConcurrentLinkedQueue<>();
  private final Set<TenantKey> scheduleChanges = ConcurrentHashMap.newKeySet();
  private final Semaphore signal = new Semaphore(0);
  private final Semaphore slots;
  private final Map<TenantKey, AtomicInteger> running = new ConcurrentHashMap<>();
  private volatile boolean active;
  private Thread dispatcher;

  public JobWorker(
      JobProperties config,
      JobStore store,
      JobUserResolver users,
      TenantJdbc tenantJdbc,
      PlatformTenantRepository tenants,
      ObjectProvider<JobHandler> handlerBeans,
      ObjectProvider<ScheduleService> schedules,
      SyslogWriter syslog) {
    this.config = config;
    this.store = store;
    this.users = users;
    this.tenantJdbc = tenantJdbc;
    this.tenants = tenants;
    this.handlerBeans = handlerBeans;
    this.schedules = schedules;
    this.syslog = syslog;
    this.slots = new Semaphore(config.concurrency());
  }

  /** 등록된 작업 종류 (없으면 null). 처리 코드가 레코드 엔진에 의존하므로 처음 쓸 때 찾는다. */
  JobHandler handler(String type) {
    return handlers().get(type);
  }

  private Map<String, JobHandler> handlers() {
    Map<String, JobHandler> hs = handlers;
    if (hs == null) {
      Map<String, JobHandler> found = new HashMap<>();
      handlerBeans
          .orderedStream()
          .forEach(h -> {
            if (found.put(h.type(), h) != null) {
              throw new IllegalStateException("duplicate job type: " + h.type());
            }
          });
      hs = Map.copyOf(found);
      handlers = hs;
    }
    return hs;
  }

  // ---------------------------------------------------------------- 시작·종료

  /** 테넌트 업그레이드(ApplicationRunner)가 끝난 뒤에 시작한다. */
  @EventListener(ApplicationReadyEvent.class)
  synchronized void start() {
    if (!config.enabled() || active) {
      return;
    }
    active = true;
    dispatcher = Thread.ofPlatform().name("job-dispatcher").daemon().start(this::loop);
  }

  /** 새 작업을 꺼내지 않고 실행 중인 작업을 잠시 기다린다. 남은 작업은 임대가 지난 뒤 정리된다. */
  @EventListener(ContextClosedEvent.class)
  synchronized void stop() {
    if (!active) {
      return;
    }
    active = false;
    signal.release();
    try {
      dispatcher.join(Duration.ofSeconds(5));
      if (!slots.tryAcquire(
          config.concurrency(), config.shutdownWait().toMillis(), TimeUnit.MILLISECONDS)) {
        log.warn("Jobs are still running at shutdown; they are recovered after their lease");
      } else {
        slots.release(config.concurrency());
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** 새 작업이 커밋됐다. */
  void wake(TenantKey tenant) {
    woken.add(tenant);
    signal.release();
  }

  /** 예약 정의가 바뀌었거나 예약 회차가 끝났다. 배정 스레드가 큐를 맞춘다. */
  public void schedulesChanged(TenantKey tenant) {
    if (active) {
      scheduleChanges.add(tenant);
      signal.release();
    }
  }

  // ---------------------------------------------------------------- 배정

  private void loop() {
    Set<TenantKey> known = Set.of();
    LinkedHashSet<TenantKey> ready = new LinkedHashSet<>();
    long nextPoll = System.nanoTime();
    long nextSchedule = nextPoll;
    while (active) {
      try {
        if (System.nanoTime() - nextPoll >= 0) {
          nextPoll = System.nanoTime() + config.pollInterval().toNanos();
          known = activeTenants();
          ready.retainAll(known);
          ready.addAll(known);
          known.forEach(this::recover);
        }
        if (System.nanoTime() - nextSchedule >= 0) {
          nextSchedule = System.nanoTime() + SCHEDULE_INTERVAL.toNanos();
          scheduleChanges.addAll(known);
        }
        for (TenantKey t : List.copyOf(scheduleChanges)) {
          scheduleChanges.remove(t);
          if (known.contains(t)) {
            reconcile(t);
            ready.add(t);
          }
        }
        for (TenantKey t = woken.poll(); t != null; t = woken.poll()) {
          if (known.contains(t)) {
            ready.add(t);
          }
        }
        dispatch(ready);
      } catch (RuntimeException e) {
        // DB 중단 등. 다음 간격에 다시 시도한다
        log.warn("Job dispatch failed: {}", e.getClass().getSimpleName());
      }
      try {
        signal.tryAcquire(Math.max(1, nextPoll - System.nanoTime()), TimeUnit.NANOSECONDS);
        signal.drainPermits();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  private Set<TenantKey> activeTenants() {
    Set<TenantKey> out = new LinkedHashSet<>();
    for (TenantRecord t : tenants.findByStatus(TenantStatus.ACTIVE)) {
      out.add(t.key());
    }
    return out;
  }

  /** 앞 테넌트부터 한 건씩. 꺼낸 테넌트는 맨 뒤로 보내 순서가 돌아가게 한다. */
  private void dispatch(LinkedHashSet<TenantKey> ready) {
    while (active && !ready.isEmpty()) {
      if (!slots.tryAcquire()) {
        return; // 작업이 끝나면 다시 깨운다. ready는 남겨 둔다
      }
      boolean started = false;
      try {
        Iterator<TenantKey> it = ready.iterator();
        TenantKey tenant = it.next();
        it.remove();
        AtomicInteger count = running.computeIfAbsent(tenant, k -> new AtomicInteger());
        if (count.get() >= config.tenantConcurrency()) {
          continue; // 이 테넌트의 작업이 끝나면 다시 들어온다
        }
        Optional<Job> job = claim(tenant);
        if (job.isPresent()) {
          ready.add(tenant);
          count.incrementAndGet();
          Thread.ofVirtual()
              .name("job-" + tenant.value())
              .start(() -> {
                try {
                  execute(tenant, job.get());
                } finally {
                  count.decrementAndGet();
                  slots.release();
                  wake(tenant);
                }
              });
          started = true;
        }
      } finally {
        if (!started) {
          slots.release();
        }
      }
    }
  }

  private Optional<Job> claim(TenantKey tenant) {
    try {
      return tenantJdbc.inTenant(tenant, jdbc -> store.claim(jdbc, LEASE_MARGIN));
    } catch (DuplicateKeyException e) {
      return Optional.empty(); // 같은 group_key를 다른 실행기가 먼저 꺼냈다. 그 작업이 끝나면 다시 확인한다
    } catch (RuntimeException e) {
      log.warn("Cannot claim a job of {}: {}", tenant, e.getClass().getSimpleName());
      return Optional.empty();
    }
  }

  private void reconcile(TenantKey tenant) {
    try {
      schedules.getObject().reconcile(tenant);
    } catch (RuntimeException e) {
      log.warn("Cannot plan scheduled jobs of {}: {}", tenant, e.getClass().getSimpleName());
    }
  }

  private void recover(TenantKey tenant) {
    try {
      List<String> repeatable =
          handlers().values().stream()
              .filter(h -> h.mode() == JobHandler.Mode.TRANSACTIONAL || h.retrySafe())
              .map(JobHandler::type)
              .toList();
      List<JobStore.Recovered> recovered =
          tenantJdbc.inTenant(
              tenant,
              jdbc -> {
                List<JobStore.Recovered> expired = store.recoverExpired(jdbc, repeatable);
                handlers().values().forEach(h -> h.reconcile(jdbc));
                return expired;
              });
      if (!recovered.isEmpty()) {
        log.warn("Recovered {} interrupted jobs of {}", recovered.size(), tenant);
      }
      for (JobStore.Recovered r : recovered) {
        if (!"ready".equals(r.state())) {
          try (RequestId.Scope scope = RequestId.open(RequestId.ofJob(r.sysId()))) {
            logEnded(tenant, r.sysId(), r.type(), r.name(), r.state());
          }
        }
      }
    } catch (RuntimeException e) {
      log.warn("Cannot recover jobs of {}: {}", tenant, e.getClass().getSimpleName());
    }
  }

  // ---------------------------------------------------------------- 처리

  private void execute(TenantKey tenant, Job job) {
    try (RequestId.Scope scope = RequestId.open(RequestId.ofJob(job.sysId()))) {
      process(tenant, job);
    }
  }

  private void process(TenantKey tenant, Job job) {
    JobHandler handler = handler(job.type());
    try {
      if (handler == null) {
        throw new JobFailedException("This server does not know the job type " + job.type());
      }
      Duration lease = handler.timeout().plus(LEASE_MARGIN);
      if (!tenantJdbc.inTenant(tenant, jdbc -> store.extendLease(jdbc, job, lease))) {
        return;
      }
      RecordContext ctx = users.resolve(tenant, job);
      // 워크플로우 실제 실행 시험에서 이어진 작업: 커밋 후 처리까지 메일을 시험하는 사람에게 (P-13 M8.4e-2b)
      MailRedirect.run(
          job.mailTo(),
          () -> JobQueue.runAtDepth(job.depth(), () -> run(tenant, handler, ctx, job)));
    } catch (Throwable e) {
      fail(tenant, handler, job, e);
    }
    if (job.scheduled()) {
      schedulesChanged(tenant);
    }
  }

  private void run(TenantKey tenant, JobHandler handler, RecordContext ctx, Job job) {
    if (handler.mode() == JobHandler.Mode.TRANSACTIONAL) {
      tenantJdbc.inTenant(
          tenant,
          jdbc -> {
            if (store.lock(jdbc, job)) {
              handler.run(ctx, job);
              store.done(jdbc, job);
            }
            return null;
          });
    } else {
      handler.run(ctx, job);
      saveExternalResult(tenant, job);
    }
  }

  /** 이미 실행한 작업이다. 완료 저장이 실패해도 재시도·실패로 바꾸지 않고, 임대가 지나면 정리 규칙을 따른다. */
  private void saveExternalResult(TenantKey tenant, Job job) {
    try {
      if (!tenantJdbc.inTenant(tenant, jdbc -> store.done(jdbc, job))) {
        log.warn("Job {} of {} finished after its lease expired", job.sysId(), tenant);
      }
    } catch (RuntimeException e) {
      log.warn(
          "Cannot save the result of job {} of {}: {}",
          job.sysId(),
          tenant,
          e.getClass().getSimpleName());
    }
  }

  private void fail(TenantKey tenant, JobHandler handler, Job job, Throwable cause) {
    if (cause instanceof JobRetryException r && r.postpone() != null) {
      postpone(tenant, job, r);
      return;
    }
    log.warn(
        "Job {} ({}) of {} failed: {}",
        job.sysId(),
        job.type(),
        tenant,
        cause.getClass().getSimpleName());
    String error = describe(cause);
    boolean retry =
        handler != null
            && !(cause instanceof JobFailedException)
            && job.attempts() < job.maxAttempts();
    try {
      boolean saved =
          tenantJdbc.inTenant(
              tenant,
              jdbc ->
                  retry
                      ? store.retry(jdbc, job, error, backoff(job.attempts()))
                      : store.failed(jdbc, job, error));
      if (saved && !retry) {
        logEnded(tenant, job.sysId(), job.type(), job.name(), "failed");
      }
    } catch (RuntimeException e) {
      log.warn("Cannot save the failure of job {} of {}", job.sysId(), tenant);
    }
  }

  /** 다시 실행하지 않을 작업 (P-17 §A.3). 이유에는 업무 값이 있을 수 있어 작업 레코드(admin만 읽음)에만 둔다 */
  private void logEnded(TenantKey tenant, UUID id, String type, String name, String state) {
    boolean failed = "failed".equals(state);
    syslog.write(
        tenant,
        JobStore.WORKER,
        List.of(
            new SyslogWriter.Entry(
                failed ? SyslogWriter.Level.ERROR : SyslogWriter.Level.WARN,
                "job:" + type,
                JobStore.TABLE,
                id,
                failed
                    ? "Job \"" + name + "\" failed"
                    : "Job \"" + name + "\" was interrupted and needs to be checked")));
  }

  private void postpone(TenantKey tenant, Job job, JobRetryException cause) {
    try {
      tenantJdbc.inTenant(
          tenant, jdbc -> store.postpone(jdbc, job, cause.getMessage(), cause.postpone()));
    } catch (RuntimeException e) {
      log.warn("Cannot postpone job {} of {}", job.sysId(), tenant);
    }
  }

  /** 1분부터 2배씩, 최대 1시간 */
  static Duration backoff(int attempts) {
    Duration d = Duration.ofMinutes(1L << Math.min(Math.max(attempts, 1) - 1, 10));
    return d.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : d;
  }

  /** 관리자에게 보일 이유. 예상하지 못한 예외의 메시지에는 SQL·레코드 값이 있을 수 있어 종류만 남긴다. */
  static String describe(Throwable e) {
    return switch (e) {
      case JobFailedException f -> f.getMessage();
      case JobRetryException r -> r.getMessage();
      case ScriptException s -> s.detail();
      case ApiException a -> a.code() + ": " + a.getMessage();
      default -> "Internal error: " + e.getClass().getSimpleName();
    };
  }
}
