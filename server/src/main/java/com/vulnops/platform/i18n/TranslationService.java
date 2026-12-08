package com.vulnops.platform.i18n;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.MessageCatalog;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.RecordCommitListener;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 언어 결정과 번역 조회 (P-19). 언어는 {@link RecordContext#language()}(사용자) → 테넌트 기본 언어 → {@code en} 순이며 요청
 * 값으로 바꿀 수 없다.
 *
 * <p>영어 원문은 번역 레코드가 아니라 원본(딕셔너리 라벨, 필드 값, {@link MessageCatalog})에 있다. 그래서 {@code en} 차례가 오면 {@code
 * en} 레코드(테넌트가 고친 문구) 또는 원본으로 끝내고, 그 뒤의 언어는 보지 않는다.
 *
 * <p>번역은 테넌트별로 캐시하고 번역 테이블이 바뀌면 커밋 후 비운다. 레코드별 번역({@code sys_translated_text})은 캐시하지 않는다.
 */
@Service
public class TranslationService implements RecordCommitListener {

  public static final String EN = "en";
  public static final String GLOBAL_SCOPE = "global";
  static final String PROP_DEFAULT_LANGUAGE = "vulnops.sys.default_language";

  static final String LANGUAGE = "sys_language";
  static final String MESSAGE = "sys_ui_message";
  static final String DOCUMENTATION = "sys_documentation";
  static final String TRANSLATED = "sys_translated";
  public static final String TRANSLATED_TEXT = "sys_translated_text";
  private static final String SCOPE = "sys_scope";

  /** 모든 테이블에 있는 표준 컬럼의 라벨을 한 번만 번역하는 {@code sys_documentation.name} */
  public static final String ANY_TABLE = "*";

  private static final String STANDARD_PREFIX = "sys_";

  private static final Set<String> TABLES =
      Set.of(LANGUAGE, MESSAGE, DOCUMENTATION, TRANSLATED, SCOPE);
  private static final int PAGE = RecordService.MAX_LIMIT;

  public record Language(
      String id, String name, @JsonProperty("native_name") String nativeName, boolean active) {}

  /**
   * 클라이언트 UI 문구 (global 스코프). 없는 키는 클라이언트에 내장된 영어 원문을 쓴다.
   *
   * @param language 실제로 적용된 언어
   * @param languages 고를 수 있는 활성 언어
   */
  public record ClientMessages(
      String language, List<Language> languages, Map<String, String> messages) {}

  /**
   * @param messages 언어 → 스코프 이름 → 키 → 문구
   * @param labels 언어 → {@link #labelKey} → 라벨
   * @param values 언어 → {@link #valueKey} → 라벨
   */
  private record Snapshot(
      Map<String, Language> languages,
      Map<UUID, String> scopes,
      Map<String, Map<String, Map<String, String>>> messages,
      Map<String, Map<String, String>> labels,
      Map<String, Map<String, String>> values) {}

  private final ObjectProvider<RecordService> records;
  private final DictionaryService dictionary;
  private final SystemPropertyService properties;
  private final Map<TenantKey, Snapshot> cache = new ConcurrentHashMap<>();

  /** 테넌트별 무효화 횟수 (읽는 사이에 커밋된 변경이 있으면 그 스냅샷은 남기지 않는다) */
  private final Map<TenantKey, Long> generations = new ConcurrentHashMap<>();

  public TranslationService(
      ObjectProvider<RecordService> records,
      DictionaryService dictionary,
      SystemPropertyService properties) {
    this.records = records;
    this.dictionary = dictionary;
    this.properties = properties;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void afterCommit(TenantKey tenant) {
    generations.merge(tenant, 1L, Long::sum);
    cache.remove(tenant);
  }

  // ---------------------------------------------------------------- 언어

  /** 찾는 순서: 사용자 언어(활성일 때) → 테넌트 기본 언어 → en. 중복 없음 */
  public List<String> chain(RecordContext ctx) {
    Set<String> out = new LinkedHashSet<>();
    if (ctx.language() != null && isActive(ctx.tenant(), ctx.language())) {
      out.add(ctx.language());
    }
    String byDefault = defaultLanguage(ctx.tenant());
    // 언어팩 없이 기본 언어만 정해 둔 테넌트도 그 언어의 choice를 쓴다. 명시적으로 끈 언어만 건너뛴다
    Language known = snapshot(ctx.tenant()).languages().get(byDefault);
    if (known == null || known.active()) {
      out.add(byDefault);
    }
    out.add(EN);
    return List.copyOf(out);
  }

  public boolean isActive(TenantKey tenant, String language) {
    Language l = snapshot(tenant).languages().get(language);
    return l != null && l.active();
  }

  private String defaultLanguage(TenantKey tenant) {
    return properties
        .get(tenant, PROP_DEFAULT_LANGUAGE)
        .map(SystemPropertyService.Property::value)
        .filter(v -> !v.isBlank())
        .orElse(EN);
  }

  // ---------------------------------------------------------------- 메시지

  /**
   * 메시지 문구. 스코프 → global 순으로 찾고, 없으면 영어 원문(카탈로그), 그것도 없으면 키를 그대로 쓴다.
   *
   * @param scope 호출한 쪽의 스코프 이름 (null이면 global)
   */
  public String message(RecordContext ctx, String scope, String key, List<String> args) {
    return MessageCatalog.format(pattern(ctx, scope, key), args);
  }

  private String pattern(RecordContext ctx, String scope, String key) {
    Snapshot s = snapshot(ctx.tenant());
    return resolve(
        chain(ctx), lang -> scoped(s, lang, scope, key), MessageCatalog.english(key).orElse(key));
  }

  /** Client Script가 쓰는 메시지: 키 → 문구. 자리표시자는 그대로 두고 스크립트가 치환한다 (P-19 §4) */
  public Map<String, String> messages(RecordContext ctx, UUID scope, Collection<String> keys) {
    String name = scope == null ? null : snapshot(ctx.tenant()).scopes().get(scope);
    Map<String, String> out = new LinkedHashMap<>();
    keys.forEach(k -> out.put(k, message(ctx, name, k, List.of())));
    return out;
  }

  /** 플랫폼 메시지 */
  public String message(RecordContext ctx, Msg message) {
    return message.render(key -> pattern(ctx, GLOBAL_SCOPE, key));
  }

  /** 레이아웃 JSON 안의 문구: 영어 원문이 키다 (P-19 §12.2). 빈 값은 그대로 */
  public String text(RecordContext ctx, UUID scope, String original) {
    if (original == null || original.isEmpty()) {
      return original;
    }
    Snapshot s = snapshot(ctx.tenant());
    String name = scope == null ? null : s.scopes().get(scope);
    return resolve(chain(ctx), lang -> scoped(s, lang, name, original), original);
  }

  public ClientMessages clientMessages(RecordContext ctx) {
    Snapshot s = snapshot(ctx.tenant());
    List<String> chain = chain(ctx);
    Map<String, String> merged = new TreeMap<>();
    // en 뒤의 언어는 쓰지 않는다. 앞 언어가 이기도록 뒤에서부터 덮어쓴다
    List<String> used = chain.subList(0, chain.indexOf(EN) + 1);
    for (String lang : used.reversed()) {
      merged.putAll(s.messages().getOrDefault(lang, Map.of()).getOrDefault(GLOBAL_SCOPE, Map.of()));
    }
    // 서버 문구는 서버가 바꿔서 보내므로 화면에 필요 없다
    merged.keySet().removeIf(k -> k.startsWith(MessageCatalog.PREFIX));
    List<Language> active =
        s.languages().values().stream()
            .filter(Language::active)
            .sorted(Comparator.comparing(Language::id))
            .toList();
    return new ClientMessages(chain.getFirst(), active, merged);
  }

  private static String scoped(Snapshot s, String lang, String scope, String key) {
    Map<String, Map<String, String>> byScope = s.messages().getOrDefault(lang, Map.of());
    String own = scope == null ? null : byScope.getOrDefault(scope, Map.of()).get(key);
    return own != null ? own : byScope.getOrDefault(GLOBAL_SCOPE, Map.of()).get(key);
  }

  // ---------------------------------------------------------------- 라벨·값

  public String tableLabel(RecordContext ctx, TableMeta table) {
    return label(ctx, List.of(table.name()), "", table.label());
  }

  /** 필드 라벨. 자식 테이블 → 소유 테이블 → (표준 컬럼이면) 모든 테이블 공통 번역 순 */
  public String fieldLabel(RecordContext ctx, TableMeta table, FieldMeta field) {
    Set<String> tables = owners(table, field);
    if (field.element().startsWith(STANDARD_PREFIX)) {
      tables.add(ANY_TABLE);
    }
    return label(ctx, tables, field.element(), field.label());
  }

  private String label(RecordContext ctx, Collection<String> tables, String element, String base) {
    Snapshot s = snapshot(ctx.tenant());
    return resolve(
        chain(ctx),
        lang -> first(s.labels().getOrDefault(lang, Map.of()), tables, t -> labelKey(t, element)),
        base);
  }

  /** {@code translated_field} 값의 표시값 */
  public String value(RecordContext ctx, TableMeta table, FieldMeta field, String value) {
    if (value == null || value.isEmpty()) {
      return value;
    }
    Snapshot s = snapshot(ctx.tenant());
    return resolve(
        chain(ctx),
        lang ->
            first(
                s.values().getOrDefault(lang, Map.of()),
                owners(table, field),
                t -> valueKey(t, field.element(), value)),
        value);
  }

  private static Set<String> owners(TableMeta table, FieldMeta field) {
    Set<String> out = new LinkedHashSet<>();
    out.add(table.name());
    out.add(field.table());
    return out;
  }

  private static String first(
      Map<String, String> source, Collection<String> tables, Function<String, String> key) {
    return tables.stream()
        .map(t -> source.get(key.apply(t)))
        .filter(v -> v != null)
        .findFirst()
        .orElse(null);
  }

  /** 순서대로 찾다가 en이면 en 번역 또는 원문으로 끝낸다 */
  public static String resolve(
      List<String> chain, Function<String, String> lookup, String original) {
    for (String lang : chain) {
      String found = lookup.apply(lang);
      if (found != null) {
        return found;
      }
      if (EN.equals(lang)) {
        break;
      }
    }
    return original;
  }

  // ---------------------------------------------------------------- 캐시

  private static String labelKey(String table, String element) {
    return table + "\u0000" + element;
  }

  private static String valueKey(String table, String element, String value) {
    return table + "\u0000" + element + "\u0000" + value;
  }

  private Snapshot snapshot(TenantKey tenant) {
    Snapshot cached = cache.get(tenant);
    if (cached != null) {
      return cached;
    }
    long generation = generations.getOrDefault(tenant, 0L);
    Snapshot loaded = load(tenant);
    cache.put(tenant, loaded);
    // put 뒤에 확인해야 경합이 닫힌다 (UiMetadataCache와 같은 방식)
    if (generations.getOrDefault(tenant, 0L) != generation) {
      cache.remove(tenant, loaded);
    }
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

  private Snapshot load(TenantKey tenant) {
    Map<String, Language> languages = new HashMap<>();
    for (RecordData r : all(tenant, LANGUAGE)) {
      String id = str(r, "id");
      languages.put(
          id,
          new Language(
              id, str(r, "name"), str(r, "native_name"), Boolean.TRUE.equals(r.get("active"))));
    }
    Map<UUID, String> scopes = new HashMap<>();
    for (RecordData r : all(tenant, SCOPE)) {
      scopes.put(r.sysId(), str(r, "scope"));
    }
    Map<String, Map<String, Map<String, String>>> messages = new HashMap<>();
    for (RecordData r : all(tenant, MESSAGE)) {
      String scope =
          Optional.ofNullable((UUID) r.get("sys_scope")).map(scopes::get).orElse(GLOBAL_SCOPE);
      messages
          .computeIfAbsent(str(r, "language"), k -> new HashMap<>())
          .computeIfAbsent(scope, k -> new HashMap<>())
          .put(str(r, "key"), str(r, "message"));
    }
    Map<String, Map<String, String>> labels = new HashMap<>();
    for (RecordData r : all(tenant, DOCUMENTATION)) {
      labels
          .computeIfAbsent(str(r, "language"), k -> new HashMap<>())
          .put(labelKey(str(r, "name"), str(r, "element")), str(r, "label"));
    }
    Map<String, Map<String, String>> values = new HashMap<>();
    for (RecordData r : all(tenant, TRANSLATED)) {
      values
          .computeIfAbsent(str(r, "language"), k -> new HashMap<>())
          .put(valueKey(str(r, "name"), str(r, "element"), str(r, "value")), str(r, "label"));
    }
    return new Snapshot(languages, scopes, messages, labels, values);
  }

  private List<RecordData> all(TenantKey tenant, String table) {
    // 업그레이드 중(baseline-core 적용 전)에는 번역 테이블의 딕셔너리가 아직 없다
    if (dictionary.table(tenant, table).isEmpty()) {
      return List.of();
    }
    List<RecordData> out = new ArrayList<>();
    for (int offset = 0; ; offset += PAGE) {
      List<RecordData> page =
          records
              .getObject()
              .query(
                  RecordContext.system(tenant),
                  table,
                  EncodedQuery.parse("ORDERBYsys_id"),
                  PAGE,
                  offset,
                  DisplayMode.FALSE)
              .rows();
      out.addAll(page);
      if (page.size() < PAGE) {
        return out;
      }
    }
  }

  private static String str(RecordData r, String field) {
    Object v = r.get(field);
    return v == null ? "" : v.toString();
  }
}
