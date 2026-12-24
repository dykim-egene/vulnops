package com.vulnops.platform.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vulnops.AbstractIntegrationTest;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantProvisioner;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/** P-12 §A.10 작업 큐: 트랜잭션 등록, 서버 중단 후 정리, 중복 실행 방지, 순서, 테넌트 공정성. 실행기는 테스트가 직접 켠다. */
@TestPropertySource(properties = "vulnops.jobs.enabled=false")
@Import(JobWorkerTests.Handlers.class)
class JobWorkerTests extends AbstractIntegrationTest {

  private static final TenantKey TENANT = TenantKey.of(DEMO);
  private static final TenantKey OTHER = TenantKey.of("jobother");

  @Autowired JobProperties defaults;
  @Autowired JobQueue queue;
  @Autowired JobStore store;
  @Autowired JobUserResolver users;
  @Autowired TenantJdbc tenantJdbc;
  @Autowired SyslogWriter syslog;
  @Autowired PlatformTenantRepository tenants;
  @Autowired TenantProvisioner provisioner;
  @Autowired ObjectProvider<JobHandler> handlers;
  @Autowired ObjectProvider<ScheduleService> schedules;

  private final List<JobWorker> workers = new ArrayList<>();

  /** 트랜잭션 작업은 syslog에 한 줄을 쓴다. payload의 값에 따라 실패하거나 잠시 걸린다. */
  @TestConfiguration
  static class Handlers {
    static final Map<String, AtomicInteger> RUNS = new ConcurrentHashMap<>();
    static final List<String> ORDER = Collections.synchronizedList(new ArrayList<>());
    static final AtomicInteger IN_GROUP = new AtomicInteger();
    static final AtomicInteger MAX_IN_GROUP = new AtomicInteger();

    @Bean
    JobHandler transactional(TenantJdbc tenantJdbc) {
      return new TestHandler("test_tx", JobHandler.Mode.TRANSACTIONAL, 2, tenantJdbc);
    }

    @Bean
    JobHandler external(TenantJdbc tenantJdbc) {
      return new TestHandler("test_external", JobHandler.Mode.EXTERNAL, 1, tenantJdbc);
    }
  }

  record TestHandler(String type, Mode mode, int maxAttempts, TenantJdbc tenantJdbc)
      implements JobHandler {

    @Override
    public Duration timeout() {
      return Duration.ofSeconds(10);
    }

    @Override
    public void run(RecordContext ctx, Job job) {
      Handlers.RUNS.computeIfAbsent(job.name(), k -> new AtomicInteger()).incrementAndGet();
      Handlers.ORDER.add(job.name());
      boolean group = job.name().startsWith("group");
      if (group) {
        Handlers.MAX_IN_GROUP.accumulateAndGet(Handlers.IN_GROUP.incrementAndGet(), Math::max);
      }
      tenantJdbc.inTenant(
          ctx.tenant(),
          j ->
              j.sql(
                      """
                      INSERT INTO syslog (sys_id, sys_created_by, sys_updated_by, level, source, message)
                      VALUES (?, 'test', 'test', 'info', 'job-test', ?)
                      """)
                  .params(UUID.randomUUID(), job.name())
                  .update());
      if (job.payload().contains("slow")) {
        try {
          Thread.sleep(20);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      if (group) {
        Handlers.IN_GROUP.decrementAndGet();
      }
      if (job.payload().contains("fail")) {
        throw new IllegalStateException("secret value in message");
      }
    }
  }

  @BeforeEach
  void clean() {
    if (tenants.find(OTHER).isEmpty()) {
      provisioner.provision(OTHER, "Other", ADMIN_PASSWORD);
    }
    for (TenantKey t : List.of(TENANT, OTHER)) {
      tenantJdbc.inTenant(t, j -> j.sql("DELETE FROM sys_job").update());
    }
    Handlers.RUNS.clear();
    Handlers.ORDER.clear();
    Handlers.MAX_IN_GROUP.set(0);
  }

  @AfterEach
  void stop() {
    workers.forEach(JobWorker::stop);
  }

  @Test
  void jobExistsOnlyWhenTheTransactionCommits() {
    assertThatThrownBy(() ->
            tenantJdbc.inTenant(
                TENANT,
                j -> {
                  enqueue(TENANT, "test_tx", "rolled-back", "{}", null);
                  throw new IllegalStateException("rollback");
                }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(states(TENANT)).isEmpty();

    // 실행기가 꺼져 있어도 남아 있다가 켜지면 실행된다
    enqueue(TENANT, "test_tx", "kept", "{}", null);
    assertThat(states(TENANT)).containsExactly("ready");
    startWorker();
    await(() -> states(TENANT).equals(List.of("done")));
    assertThat(effects("kept")).isEqualTo(1);
  }

  @Test
  void interruptedJobsAreRecoveredByMode() {
    enqueue(TENANT, "test_tx", "tx", "{}", null);
    enqueue(TENANT, "test_external", "ext", "{}", null);
    enqueue(TENANT, "test_tx", "poison", "{}", null);
    // 서버가 꺼진 상태: 꺼낸 뒤 결과를 저장하지 못하고 임대가 지났다
    for (int i = 0; i < 3; i++) {
      tenantJdbc.inTenant(TENANT, j -> store.claim(j, Duration.ofMinutes(1)));
    }
    sql(TENANT, "UPDATE sys_job SET lease_until = now() - interval '1 second'");
    sql(TENANT, "UPDATE sys_job SET attempts = 3 WHERE name = 'poison'");

    startWorker();
    // 한 번 조회한 값으로 판단한다 (두 번 조회하면 그 사이에 ready → running으로 바뀐 작업을 놓친다)
    await(() -> Collections.disjoint(states(TENANT), List.of("running", "ready")));
    assertThat(state("tx")).isEqualTo("done");
    assertThat(effects("tx")).isEqualTo(1);
    assertThat(state("ext")).isEqualTo("needs_check");
    assertThat(Handlers.RUNS).doesNotContainKeys("ext", "poison");
    assertThat(state("poison")).isEqualTo("failed");
    // 다시 실행하지 않을 작업만 시스템 로그에 남는다 (P-17 §A.3)
    await(() -> endedLogs("ext").size() + endedLogs("poison").size() == 2);
    assertThat(endedLogs("ext")).containsExactly("warn job:test_external");
    assertThat(endedLogs("poison")).containsExactly("error job:test_tx");
    assertThat(endedLogs("tx")).isEmpty();
  }

  @Test
  void resultOfAnExpiredLeaseIsNotSaved() {
    enqueue(TENANT, "test_tx", "stale", "{}", null);
    Job old = tenantJdbc.inTenant(TENANT, j -> store.claim(j, Duration.ofMinutes(1))).orElseThrow();
    sql(TENANT, "UPDATE sys_job SET lease_until = now() - interval '1 second'");
    tenantJdbc.inTenant(TENANT, j -> store.recoverExpired(j, List.of("test_tx")));
    assertThat(state("stale")).isEqualTo("ready");
    assertThat((boolean) tenantJdbc.inTenant(TENANT, j -> store.lock(j, old))).isFalse();
    assertThat((boolean) tenantJdbc.inTenant(TENANT, j -> store.done(j, old))).isFalse();
    assertThat(state("stale")).isEqualTo("ready");
  }

  @Test
  void twoWorkersRunEachJobOnceAndKeepGroupOrder() {
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < 40; i++) {
      enqueue(TENANT, "test_tx", "single-" + i, "{}", null);
    }
    for (int i = 0; i < 15; i++) {
      String name = "group-%02d".formatted(i);
      expected.add(name);
      enqueue(TENANT, "test_tx", name, "{\"slow\":1}", "g1");
    }
    startWorker();
    startWorker();
    await(() -> states(TENANT).stream().allMatch("done"::equals));
    assertThat(Handlers.RUNS).hasSize(55);
    assertThat(Handlers.RUNS.values()).allSatisfy(n -> assertThat(n.get()).isEqualTo(1));
    assertThat(Handlers.MAX_IN_GROUP.get()).isEqualTo(1);
    assertThat(Handlers.ORDER.stream().filter(n -> n.startsWith("group")).toList())
        .isEqualTo(expected);
  }

  @Test
  void busyTenantDoesNotBlockOthers() {
    tenantJdbc.inTenant(
        TENANT,
        j -> {
          for (int i = 0; i < 1000; i++) {
            enqueue(TENANT, "test_tx", "busy-" + i, "{\"slow\":1}", null);
          }
          return null;
        });
    startWorker();
    await(() -> states(TENANT).contains("done"));
    enqueue(OTHER, "test_tx", "other", "{}", null);
    await(() -> states(OTHER).equals(List.of("done")));
    assertThat(states(TENANT)).filteredOn("ready"::equals).hasSizeGreaterThan(500);
  }

  @Test
  void failureRollsBackAndRetriesOnlyWhenAllowed() {
    enqueue(TENANT, "test_tx", "retry", "{\"fail\":1}", null);
    enqueue(TENANT, "test_external", "once", "{\"fail\":1}", null);
    startWorker();
    await(() -> Handlers.RUNS.size() == 2 && !states(TENANT).contains("running"));
    assertThat(state("once")).isEqualTo("failed");
    assertThat(state("retry")).isEqualTo("ready");
    assertThat(effects("retry")).isZero();
    // 예외 메시지에는 레코드 값이 있을 수 있어 저장하지 않는다
    assertThat(column("retry", "last_error")).isEqualTo("Internal error: IllegalStateException");

    sql(TENANT, "UPDATE sys_job SET run_at = now() WHERE name = 'retry'");
    await(() -> "failed".equals(state("retry")));
    assertThat(Handlers.RUNS.get("retry").get()).isEqualTo(2);
  }

  @Test
  void inactiveUserCannotRunJobs() {
    UUID ghost = UUID.randomUUID();
    enqueue(TENANT, "test_tx", "ghost", "{}", null);
    sql(TENANT, "UPDATE sys_job SET run_user = '" + ghost + "'");
    startWorker();
    await(() -> "failed".equals(state("ghost")));
    assertThat(column("ghost", "last_error")).contains("missing or inactive");
    assertThat(Handlers.RUNS).isEmpty();
  }

  @Test
  void unknownTypesAreRejectedAndBackoffIsCapped() {
    assertThatThrownBy(() -> enqueue(TENANT, "no_such_type", "x", "{}", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(JobWorker.backoff(1)).isEqualTo(Duration.ofMinutes(1));
    assertThat(JobWorker.backoff(3)).isEqualTo(Duration.ofMinutes(4));
    assertThat(JobWorker.backoff(50)).isEqualTo(Duration.ofHours(1));
  }

  // ---------------------------------------------------------------- 도우미

  private void startWorker() {
    JobProperties props =
        new JobProperties(
            true,
            defaults.concurrency(),
            defaults.tenantConcurrency(),
            Duration.ofMillis(100),
            Duration.ofSeconds(10));
    JobWorker w =
        new JobWorker(props, store, users, tenantJdbc, tenants, handlers, schedules, syslog);
    workers.add(w);
    w.start();
  }

  private void enqueue(TenantKey tenant, String type, String name, String payload, String group) {
    queue.enqueue(
        RecordContext.system(tenant),
        new JobRequest(type, name, payload, null, JobRequest.DEFAULT_PRIORITY, group));
  }

  private List<String> states(TenantKey tenant) {
    return tenantJdbc.inTenant(
        tenant,
        j ->
            j.sql("SELECT state FROM sys_job WHERE type LIKE 'test_%' ORDER BY sequence")
                .query(String.class)
                .list());
  }

  private String state(String name) {
    return column(name, "state");
  }

  private String column(String name, String column) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT " + column + " FROM sys_job WHERE name = ?")
                .param(name)
                .query(String.class)
                .single());
  }

  private long effects(String name) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql("SELECT count(*) FROM syslog WHERE source = 'job-test' AND message = ?")
                .param(name)
                .query(Long.class)
                .single());
  }

  /** 요청 ID가 {@code job:{sys_id}}인 종료 기록 */
  private List<String> endedLogs(String name) {
    return tenantJdbc.inTenant(
        TENANT,
        j ->
            j.sql(
                    """
                    SELECT l.level || ' ' || l.source FROM syslog l
                      JOIN sys_job j ON l.request_id = 'job:' || j.sys_id AND l.source_sys_id = j.sys_id
                     WHERE j.name = ?
                    """)
                .param(name)
                .query(String.class)
                .list());
  }

  private void sql(TenantKey tenant, String sql) {
    tenantJdbc.inTenant(tenant, j -> j.sql(sql).update());
  }

  private static void await(BooleanSupplier condition) {
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("timed out").isLessThan(end);
      try {
        Thread.sleep(20);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }
}
