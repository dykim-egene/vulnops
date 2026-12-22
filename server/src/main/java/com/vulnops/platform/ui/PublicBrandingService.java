package com.vulnops.platform.ui;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.tenant.PlatformTenantRepository;
import com.vulnops.tenant.TenantKey;
import com.vulnops.tenant.TenantStatus;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * 로그인 전에 보는 브랜딩 (P-15 §A.4). 테넌트를 JWT가 아니라 고객 주소로 정하는 예외(ADR-009)이므로 활성 브랜딩 한 건과 그 번역만 읽는다. 쓰기와
 * 스크립트 실행은 없다.
 *
 * <p>없는 테넌트, 중지된 테넌트, 브랜딩이 없거나 꺼진 테넌트는 모두 같은 기본값이다. 결과는 테넌트·언어별로 캐시하고 브랜딩이나 번역이 바뀐 트랜잭션이 커밋되면 비운다.
 * 읽는 동안 커밋이 있었으면 읽은 것을 캐시에 두지 않는다 ({@code PublicPageCache}와 같은 방식).
 */
@Service
public class PublicBrandingService implements RecordCommitListener {

  public static final String TABLE = "sys_branding";

  /** 활성 언어가 아니면 기본 언어로 바꾸므로 언어별 항목은 활성 언어 수를 넘지 않는다 */
  private static final Pattern LANGUAGE = Pattern.compile("^[a-z]{2,3}(-[A-Za-z0-9]{2,8})?$");

  private static final Set<String> WATCHED =
      Set.of(
          TABLE,
          TranslationService.TRANSLATED_TEXT,
          "sys_translated",
          "sys_language",
          // 테넌트 기본 언어 (vulnops.sys.default_language)
          "sys_properties");

  /** 기본 언어는 빈 문자열 키 */
  private static final String DEFAULT_LANGUAGE = "";

  public record Branding(
      String title,
      String message,
      String footer,
      @JsonProperty("accent_color") String accentColor,
      String background,
      @JsonProperty("background_color") String backgroundColor,
      String layout) {

    static final Branding DEFAULT = new Branding(null, null, null, null, "plain", null, "center");
  }

  private final PlatformTenantRepository tenants;
  private final RecordService records;
  private final TranslationService translations;
  private final Map<TenantKey, Map<String, Branding>> cache = new ConcurrentHashMap<>();
  private final Map<TenantKey, Long> generations = new ConcurrentHashMap<>();

  public PublicBrandingService(
      PlatformTenantRepository tenants, RecordService records, TranslationService translations) {
    this.tenants = tenants;
    this.records = records;
    this.translations = translations;
  }

  /**
   * @param tenant 고객 주소의 이름 ({@code TenantSite}가 형식을 확인한 값). 비어 있으면 기본값
   * @param language 요청 언어. 활성 언어가 아니면 테넌트 기본 언어
   */
  public Branding branding(Optional<String> tenant, String language) {
    if (tenant.isEmpty()) {
      return Branding.DEFAULT;
    }
    TenantKey key = TenantKey.of(tenant.get());
    if (tenants.find(key).filter(t -> t.status() == TenantStatus.ACTIVE).isEmpty()) {
      return Branding.DEFAULT;
    }
    String lang =
        language != null
                && LANGUAGE.matcher(language).matches()
                && translations.isActive(key, language)
            ? language
            : DEFAULT_LANGUAGE;
    Branding cached = cache.getOrDefault(key, Map.of()).get(lang);
    if (cached != null) {
      return cached;
    }
    long generation = generations.getOrDefault(key, 0L);
    Branding loaded = load(key, lang);
    cache.computeIfAbsent(key, k -> new ConcurrentHashMap<>()).put(lang, loaded);
    if (generations.getOrDefault(key, 0L) != generation) {
      cache.remove(key);
    }
    return loaded;
  }

  private Branding load(TenantKey tenant, String lang) {
    RecordContext ctx =
        new RecordContext(
            tenant,
            null,
            RecordContext.SYSTEM_USER,
            Set.of(),
            true,
            RecordContext.CaptureMode.CURRENT,
            false,
            null,
            lang.isEmpty() ? null : lang,
            null);
    return records
        .query(ctx, TABLE, EncodedQuery.parse("active=true^ORDERBYname"), 1, 0, DisplayMode.ALL)
        .rows()
        .stream()
        .findFirst()
        .map(PublicBrandingService::toBranding)
        .orElse(Branding.DEFAULT);
  }

  private static Branding toBranding(RecordData b) {
    return new Branding(
        text(b, "title"),
        text(b, "message"),
        text(b, "footer"),
        (String) b.get("accent_color"),
        (String) b.get("background"),
        (String) b.get("background_color"),
        (String) b.get("layout"));
  }

  /** 번역한 표시값. 비어 있으면 null */
  private static String text(RecordData b, String field) {
    String v = b.displayValue(field).orElse((String) b.get(field));
    return v == null || v.isEmpty() ? null : v;
  }

  @Override
  public boolean supports(String table) {
    return WATCHED.contains(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    generations.merge(tenant, 1L, Long::sum);
    cache.remove(tenant);
  }
}
