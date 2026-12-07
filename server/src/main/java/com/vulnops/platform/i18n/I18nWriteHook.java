package com.vulnops.platform.i18n;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayValueResolver;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 번역 테이블 저장 검사 (P-19 §3): 언어 코드 형식, 영어 비활성화 금지, 레코드별 번역의 대상 필드. */
@Component
public class I18nWriteHook implements SchemaWriteHook {

  private static final Pattern LANGUAGE_ID = Pattern.compile("[a-z]{2,3}");
  private static final Set<String> TABLES =
      Set.of(
          TranslationService.LANGUAGE,
          TranslationService.MESSAGE,
          TranslationService.DOCUMENTATION,
          TranslationService.TRANSLATED,
          TranslationService.TRANSLATED_TEXT);

  private final TranslationService translations;
  private final DictionaryService dictionary;

  public I18nWriteHook(TranslationService translations, DictionaryService dictionary) {
    this.translations = translations;
    this.dictionary = dictionary;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void beforeSave(Event e) {
    boolean languageTable = TranslationService.LANGUAGE.equals(e.table().name());
    List<FieldError> errors = new ArrayList<>();
    if (languageTable && removesEnglish(e)) {
      errors.add(error(e.ctx(), "active", "i18n.language.englishRequired"));
    }
    if (e.operation() != Operation.DELETE) {
      String field = languageTable ? "id" : "language";
      if (!(e.current().get(field) instanceof String id) || !LANGUAGE_ID.matcher(id).matches()) {
        errors.add(error(e.ctx(), field, "i18n.language.format"));
      }
      if (TranslationService.TRANSLATED_TEXT.equals(e.table().name())) {
        target(e).ifPresent(errors::add);
      }
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private static boolean removesEnglish(Event e) {
    RecordData before = e.previous();
    RecordData after = e.current();
    boolean wasEnglish = before != null && TranslationService.EN.equals(before.get("id"));
    boolean isEnglish = after != null && TranslationService.EN.equals(after.get("id"));
    return (wasEnglish && !isEnglish) || (isEnglish && !Boolean.TRUE.equals(after.get("active")));
  }

  /** 조회는 필드를 소유한 테이블 이름으로 하므로 상속받은 테이블 이름으로는 저장하지 않는다 */
  private Optional<FieldError> target(Event e) {
    String table = String.valueOf(e.current().get("tablename"));
    String field = String.valueOf(e.current().get("fieldname"));
    boolean ok =
        dictionary
            .table(e.ctx().tenant(), table)
            .flatMap((TableMeta t) -> t.activeField(field))
            .filter((FieldMeta f) -> f.table().equals(table))
            .filter(f -> DisplayValueResolver.TRANSLATED_TEXT_TYPES.contains(f.internalType()))
            .isPresent();
    return ok
        ? Optional.empty()
        : Optional.of(error(e.ctx(), "fieldname", "i18n.text.target", table, field));
  }

  private FieldError error(RecordContext ctx, String field, String key, Object... args) {
    return new FieldError(field, translations.message(ctx, key, args));
  }
}
