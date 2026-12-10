package com.vulnops.platform.job;

import com.vulnops.common.DryRun;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.script.SyslogWriter;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 작업 등록 (P-12 §A.1). 호출자의 트랜잭션에 참여하므로 저장이 롤백되면 작업도 없고, 커밋되면 서버가 꺼져도 남는다. 커밋 직후 실행기를 깨운다. */
@Service
public class JobQueue {

  /** 작업이 만든 작업의 깊이 상한 (P-12 §A.3). 서로를 계속 만드는 스크립트를 멈춘다. */
  public static final int MAX_DEPTH = 5;

  private static final ThreadLocal<Integer> RUNNING_DEPTH = new ThreadLocal<>();

  private final TenantJdbc tenantJdbc;
  private final JobStore store;
  private final SyslogWriter syslog;
  private final ObjectProvider<JobWorker> worker;

  public JobQueue(
      TenantJdbc tenantJdbc,
      JobStore store,
      SyslogWriter syslog,
      ObjectProvider<JobWorker> worker) {
    this.tenantJdbc = tenantJdbc;
    this.store = store;
    this.syslog = syslog;
    this.worker = worker;
  }

  /**
   * @return 깊이 상한을 넘어 등록하지 않았으면 false (syslog에 남긴다. 호출자의 저장은 막지 않는다)
   */
  public boolean enqueue(RecordContext ctx, JobRequest request) {
    Integer parent = RUNNING_DEPTH.get();
    return enqueue(ctx, request, parent == null ? 0 : parent + 1);
  }

  /** 실행 중인 작업을 나눈 작업. 나누기만 하는 단계는 깊이에 세지 않는다. */
  public boolean enqueueDerived(RecordContext ctx, JobRequest request) {
    Integer parent = RUNNING_DEPTH.get();
    return enqueue(ctx, request, parent == null ? 0 : parent);
  }

  private boolean enqueue(RecordContext ctx, JobRequest request, int depth) {
    DryRun.note("job", request.type(), request.name());
    JobHandler handler = worker.getObject().handler(request.type());
    if (handler == null) {
      throw new IllegalArgumentException("unknown job type: " + request.type());
    }
    if (depth > MAX_DEPTH) {
      syslog.write(
          ctx.tenant(),
          ctx.actor(),
          List.of(
              new SyslogWriter.Entry(
                  SyslogWriter.Level.ERROR,
                  "job:" + request.type(),
                  null,
                  null,
                  "Job was not queued because jobs created each other more than "
                      + MAX_DEPTH
                      + " times: "
                      + request.name())));
      return false;
    }
    return tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          store.insert(jdbc, ctx, request, handler.maxAttempts(), depth);
          wakeAfterCommit(ctx.tenant());
          return true;
        });
  }

  /** 현재 트랜잭션이 커밋되면 실행기를 깨운다. */
  void wakeAfterCommit(TenantKey tenant) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            worker.getObject().wake(tenant);
          }
        });
  }

  /** 현재 트랜잭션이 커밋되면 예약을 큐에 다시 맞춘다. */
  void planAfterCommit(TenantKey tenant) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            worker.getObject().schedulesChanged(tenant);
          }
        });
  }

  /** 실행기가 작업을 처리하는 동안 깊이를 알린다. */
  static void runAtDepth(int depth, Runnable work) {
    RUNNING_DEPTH.set(depth);
    try {
      work.run();
    } finally {
      RUNNING_DEPTH.remove();
    }
  }
}
