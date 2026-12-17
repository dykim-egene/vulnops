package com.vulnops.platform.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.vulnops.platform.record.RecordData;
import com.vulnops.tenant.TenantKey;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PublicPageCacheTest {

  private static final TenantKey A = TenantKey.of("acme");
  private static final TenantKey B = TenantKey.of("bravo");

  private final PublicPageCache cache = new PublicPageCache();
  private final RecordData page = mock(RecordData.class);
  private final AtomicInteger loads = new AtomicInteger();

  private Optional<RecordData> read(TenantKey tenant, String id, Optional<RecordData> stored) {
    return cache.get(
        tenant,
        id,
        () -> {
          loads.incrementAndGet();
          return stored;
        });
  }

  @Test
  void keepsPagesPerTenantUntilTheyChange() {
    assertThat(read(A, "p", Optional.of(page))).contains(page);
    assertThat(read(A, "p", Optional.empty())).contains(page);
    assertThat(read(B, "p", Optional.empty())).isEmpty();
    assertThat(loads).hasValue(2);

    cache.afterCommit(A);
    assertThat(read(A, "p", Optional.empty())).isEmpty();
  }

  @Test
  void missingPagesAreNotKept() {
    read(A, "p", Optional.empty());
    assertThat(read(A, "p", Optional.of(page))).contains(page);
  }

  /** 읽는 동안 비공개로 바뀌면 읽은 내용을 캐시에 남기지 않는다 */
  @Test
  void pageReadBeforeACommitIsNotKept() {
    cache.get(
        A,
        "p",
        () -> {
          cache.afterCommit(A);
          return Optional.of(page);
        });
    assertThat(read(A, "p", Optional.empty())).isEmpty();
  }

  @Test
  void numberOfPagesIsLimited() {
    for (int i = 0; i <= PublicPageCache.MAX_PAGES; i++) {
      read(A, "p" + i, Optional.of(page));
    }
    assertThat(read(A, "p0", Optional.empty())).isEmpty();
    assertThat(read(A, "p" + PublicPageCache.MAX_PAGES, Optional.empty())).contains(page);
  }
}
