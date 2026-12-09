package com.vulnops.platform.notification;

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
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 켜진 알림 목록 (테넌트별). 레코드 저장마다 알림을 찾으므로 메모리에 두고, 알림이 바뀐 트랜잭션이 커밋되면 비운다. 제목·본문은 담지 않는다. */
@Component
class NotificationCache implements RecordCommitListener {

  private final ObjectProvider<RecordService> records;
  private final Map<TenantKey, List<Notification>> cache = new ConcurrentHashMap<>();

  NotificationCache(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return Notification.TABLE.equals(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    cache.remove(tenant);
  }

  /** 이름 순 */
  List<Notification> active(TenantKey tenant) {
    List<Notification> cached = cache.get(tenant);
    if (cached != null) {
      return cached;
    }
    List<Notification> loaded = load(tenant);
    cache.put(tenant, loaded);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              if (status != STATUS_COMMITTED) {
                cache.remove(tenant, loaded);
              }
            }
          });
    }
    return loaded;
  }

  private List<Notification> load(TenantKey tenant) {
    RecordContext system = RecordContext.system(tenant);
    EncodedQuery query = EncodedQuery.parse("active=true^ORDERBYname^ORDERBYsys_id");
    List<Notification> out = new ArrayList<>();
    while (true) {
      List<RecordData> page =
          records
              .getObject()
              .query(
                  system,
                  Notification.TABLE,
                  query,
                  RecordService.MAX_LIMIT,
                  out.size(),
                  DisplayMode.FALSE)
              .rows();
      for (RecordData r : page) {
        try {
          out.add(Notification.of(r));
        } catch (IllegalArgumentException e) {
          // 저장할 때 검사하므로 이관으로 들어온 잘못된 변수 선언만 여기에 온다. 그 알림만 쓰지 않는다
          out.add(null);
        }
      }
      if (page.size() < RecordService.MAX_LIMIT) {
        return out.stream().filter(n -> n != null).toList();
      }
    }
  }
}
