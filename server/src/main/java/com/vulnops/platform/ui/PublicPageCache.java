package com.vulnops.platform.ui;

import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.tenant.TenantKey;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 공개 페이지 레코드 캐시 (P-20 §7, 테넌트별). 페이지가 바뀐 트랜잭션이 커밋되면 비운다. 번역은 담지 않는다 (번역 서비스가 따로 캐시한다).
 *
 * <p>비공개로 바꾼 페이지가 남으면 안 되므로, 읽는 동안 커밋이 있었으면 읽은 것을 캐시에 두지 않는다.
 */
@Component
class PublicPageCache implements RecordCommitListener {

  /** 페이지 하나가 수백 KB일 수 있어 개수를 제한한다. 넘으면 그 테넌트의 캐시를 비우고 다시 채운다 */
  static final int MAX_PAGES = 50;

  private final Map<TenantKey, Map<String, RecordData>> cache = new ConcurrentHashMap<>();
  private final Map<TenantKey, Long> generations = new ConcurrentHashMap<>();

  @Override
  public boolean supports(String table) {
    return UiPageService.TABLE.equals(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    generations.merge(tenant, 1L, Long::sum);
    cache.remove(tenant);
  }

  /**
   * @param loader 공개 페이지만 돌려줘야 한다. 빈 값은 캐시하지 않는다 (없는 ID로 메모리를 채우는 것 방지)
   */
  Optional<RecordData> get(TenantKey tenant, String pageId, Supplier<Optional<RecordData>> loader) {
    RecordData cached = cache.getOrDefault(tenant, Map.of()).get(pageId);
    if (cached != null) {
      return Optional.of(cached);
    }
    long generation = generations.getOrDefault(tenant, 0L);
    Optional<RecordData> loaded = loader.get();
    if (loaded.isPresent()) {
      Map<String, RecordData> pages =
          cache.compute(
              tenant,
              (k, old) -> old == null || old.size() >= MAX_PAGES ? new ConcurrentHashMap<>() : old);
      pages.put(pageId, loaded.get());
      // put 뒤에 확인해야 경합이 닫힌다 (TranslationService와 같은 방식)
      if (generations.getOrDefault(tenant, 0L) != generation) {
        cache.remove(tenant);
      }
    }
    return loaded;
  }
}
