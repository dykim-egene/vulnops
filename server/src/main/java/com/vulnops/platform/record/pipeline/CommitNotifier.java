package com.vulnops.platform.record.pipeline;

import com.vulnops.tenant.TenantKey;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@link RecordCommitListener}를 트랜잭션 커밋 후에 호출한다. 트랜잭션 밖이면 즉시 호출한다. 리스너(인증·ACL 캐시)가 RecordService에
 * 의존하므로 순환을 피하려고 처음 호출할 때 찾는다.
 */
@Component
public class CommitNotifier {

  private final ObjectProvider<RecordCommitListener> provider;
  private volatile List<RecordCommitListener> listeners;

  public CommitNotifier(ObjectProvider<RecordCommitListener> provider) {
    this.provider = provider;
  }

  public void changed(TenantKey tenant, String table) {
    List<RecordCommitListener> ls = listeners;
    if (ls == null) {
      ls = provider.orderedStream().toList();
      listeners = ls;
    }
    for (RecordCommitListener l : ls) {
      if (l.supports(table)) {
        schedule(l, tenant);
      }
    }
  }

  private static void schedule(RecordCommitListener listener, TenantKey tenant) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      listener.afterCommit(tenant);
      return;
    }
    Object key = new Key(listener, tenant);
    if (TransactionSynchronizationManager.hasResource(key)) {
      return;
    }
    TransactionSynchronizationManager.bindResource(key, Boolean.TRUE);
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            listener.afterCommit(tenant);
          }

          @Override
          public void afterCompletion(int status) {
            TransactionSynchronizationManager.unbindResourceIfPossible(key);
          }
        });
  }

  private record Key(RecordCommitListener listener, TenantKey tenant) {}
}
