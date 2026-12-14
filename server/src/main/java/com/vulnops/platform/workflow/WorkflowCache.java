package com.vulnops.platform.workflow;

import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 게시해서 켜 둔 워크플로우 (테넌트별). 레코드 저장마다 트리거를 찾으므로 메모리에 두고 정의나 버전이 바뀐 트랜잭션이 커밋되면 비운다. 버전의 실행 형태는 바뀌지 않으므로
 * 버전 sys_id로 따로 둔다.
 */
@Component
class WorkflowCache implements RecordCommitListener {

  /**
   * @param runAs 실행 사용자 (없으면 시작한 사람)
   */
  record Published(UUID sysId, String name, int order, UUID runAs, UUID version, Program program) {}

  private static final Logger log = LoggerFactory.getLogger(WorkflowCache.class);

  private final ObjectProvider<RecordService> records;
  private final ObjectProvider<com.vulnops.platform.job.JobWorker> worker;
  private final Map<TenantKey, List<Published>> active = new ConcurrentHashMap<>();
  private final Map<TenantKey, Map<UUID, Program>> programs = new ConcurrentHashMap<>();

  /** 비울 때마다 는다. 읽는 동안 비웠으면 읽은 목록을 넣지 않는다 (게시·중지 직후 이전 목록이 남지 않게) */
  private final Map<TenantKey, AtomicLong> generations = new ConcurrentHashMap<>();

  WorkflowCache(
      ObjectProvider<RecordService> records,
      ObjectProvider<com.vulnops.platform.job.JobWorker> worker) {
    this.records = records;
    this.worker = worker;
  }

  @Override
  public boolean supports(String table) {
    return WorkflowService.WORKFLOW.equals(table) || WorkflowService.VERSION.equals(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    generation(tenant).incrementAndGet();
    active.remove(tenant);
    // 예약 트리거 일정이 바뀌었을 수 있다 (게시·중지·이관). 작업 큐를 다시 맞춘다
    com.vulnops.platform.job.JobWorker w = worker.getIfAvailable();
    if (w != null) {
      w.schedulesChanged(tenant);
    }
  }

  private AtomicLong generation(TenantKey tenant) {
    return generations.computeIfAbsent(tenant, t -> new AtomicLong());
  }

  /** 켜져 있고 게시한 버전이 있는 워크플로우, 순서·이름 순 */
  List<Published> active(TenantKey tenant) {
    List<Published> cached = active.get(tenant);
    if (cached != null) {
      return cached;
    }
    long generation = generation(tenant).get();
    List<Published> loaded = load(tenant);
    if (generation(tenant).get() != generation) {
      return loaded; // 읽는 사이에 바뀌었다: 이번 호출에만 쓰고 넣지 않는다
    }
    active.put(tenant, loaded);
    if (generation(tenant).get() != generation) {
      active.remove(tenant, loaded);
      return loaded;
    }
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              if (status != STATUS_COMMITTED) {
                active.remove(tenant, loaded);
              }
            }
          });
    }
    return loaded;
  }

  Optional<Published> find(TenantKey tenant, UUID workflow) {
    return active(tenant).stream().filter(p -> p.sysId().equals(workflow)).findFirst();
  }

  Optional<Published> findByName(TenantKey tenant, String name) {
    return active(tenant).stream().filter(p -> p.name().equals(name)).findFirst();
  }

  /** 실행이 시작할 때의 버전 (지금 게시한 버전이 아닐 수 있다) */
  Program program(TenantKey tenant, UUID version) {
    return programs
        .computeIfAbsent(tenant, t -> new ConcurrentHashMap<>())
        .computeIfAbsent(
            version,
            v -> {
              RecordData r =
                  records
                      .getObject()
                      .get(
                          RecordContext.system(tenant),
                          WorkflowService.VERSION,
                          v,
                          DisplayMode.FALSE)
                      .orElseThrow(
                          () -> new IllegalStateException("Workflow version " + v + " is missing"));
              return WorkflowCompiler.load(WorkflowService.parse((String) r.get("definition")));
            });
  }

  private List<Published> load(TenantKey tenant) {
    RecordContext system = RecordContext.system(tenant);
    EncodedQuery query =
        EncodedQuery.parse("active=true^current_versionISNOTEMPTY^ORDERBYorder^ORDERBYname");
    List<Published> out = new ArrayList<>();
    int offset = 0;
    while (true) {
      List<RecordData> page =
          records
              .getObject()
              .query(
                  system,
                  WorkflowService.WORKFLOW,
                  query,
                  RecordService.MAX_LIMIT,
                  offset,
                  DisplayMode.FALSE)
              .rows();
      offset += page.size();
      for (RecordData r : page) {
        UUID version = (UUID) r.get("current_version");
        try {
          out.add(
              new Published(
                  r.sysId(),
                  (String) r.get("name"),
                  r.get("order") instanceof Number n ? n.intValue() : 100,
                  (UUID) r.get("run_as"),
                  version,
                  program(tenant, version)));
        } catch (RuntimeException e) {
          log.warn(
              "Workflow {} of {} cannot be loaded: {}",
              r.sysId(),
              tenant,
              e.getClass().getSimpleName());
        }
      }
      if (page.size() < RecordService.MAX_LIMIT) {
        return List.copyOf(out);
      }
    }
  }
}
