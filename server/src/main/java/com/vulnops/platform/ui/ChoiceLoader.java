package com.vulnops.platform.ui;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 필드 choice 목록 (번들 API). 언어 규칙은 표시값과 같다: {@code vulnops.sys.default_language} → en → 값. */
@Component
public class ChoiceLoader {

  /**
   * @param inactive 비활성 값 (현재 값일 때만 화면에 "(비활성)"으로 표시)
   */
  public record Choice(String value, String label, boolean inactive) {}

  private final RecordService records;
  private final TranslationService translations;

  public ChoiceLoader(RecordService records, TranslationService translations) {
    this.records = records;
    this.translations = translations;
  }

  public List<Choice> choices(RecordContext ctx, FieldMeta field) {
    if (!field.isChoice()) {
      return List.of();
    }
    List<String> chain = translations.chain(ctx);
    EncodedQuery q =
        EncodedQuery.parse(
            "name=" + field.choiceSource() + "^element=" + field.element() + "^ORDERBYsequence");
    List<RecordData> rows =
        records
            .query(
                RecordContext.system(ctx.tenant()),
                "sys_choice",
                q,
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows();
    // 같은 값의 여러 언어 행 중 사용자 언어 → 기본 언어 → en 순으로 라벨을 고른다. 어느 언어든 비활성 행이 있으면 비활성 (관리자가 끈 값이 언어팩의 행으로
    // 되살아나지 않게)
    Map<String, Choice> byValue = new LinkedHashMap<>();
    Map<String, Integer> rankOf = new LinkedHashMap<>();
    for (RecordData r : rows) {
      String value = String.valueOf(r.get("value"));
      String lang = (String) r.get("language");
      int index = chain.indexOf(lang);
      int rank = index < 0 ? chain.size() : index;
      String label = index >= 0 && r.get("label") != null ? (String) r.get("label") : value;
      boolean inactive = Boolean.TRUE.equals(r.get("inactive"));
      Choice cur = byValue.get(value);
      if (cur == null) {
        byValue.put(value, new Choice(value, label, inactive));
        rankOf.put(value, rank);
        continue;
      }
      boolean mergedInactive = cur.inactive() || inactive;
      boolean better = rank < rankOf.get(value);
      byValue.put(value, new Choice(value, better ? label : cur.label(), mergedInactive));
      if (better) {
        rankOf.put(value, rank);
      }
    }
    List<Choice> out = new ArrayList<>(byValue.values());
    return out;
  }
}
