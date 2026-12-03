package com.vulnops.platform.ui;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 필드 choice 목록 (번들 API). 언어 규칙은 표시값과 같다: {@code vulnops.sys.default_language} → en → 값. */
@Component
public class ChoiceLoader {

  static final String PROP_LANGUAGE = "vulnops.sys.default_language";

  /**
   * @param inactive 비활성 값 (현재 값일 때만 화면에 "(비활성)"으로 표시)
   */
  public record Choice(String value, String label, boolean inactive) {}

  private final RecordService records;
  private final SystemPropertyService properties;

  public ChoiceLoader(RecordService records, SystemPropertyService properties) {
    this.records = records;
    this.properties = properties;
  }

  public List<Choice> choices(TenantKey tenant, FieldMeta field) {
    if (!field.isChoice()) {
      return List.of();
    }
    String language =
        properties
            .get(tenant, PROP_LANGUAGE)
            .map(SystemPropertyService.Property::value)
            .filter(v -> !v.isBlank())
            .orElse("en");
    EncodedQuery q =
        EncodedQuery.parse(
            "name=" + field.choiceSource() + "^element=" + field.element() + "^ORDERBYsequence");
    List<RecordData> rows =
        records
            .query(
                RecordContext.system(tenant),
                "sys_choice",
                q,
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows();
    // 같은 값의 여러 언어 행 중 기본 언어 → en 순으로 라벨을 고른다. 활성 행이 하나라도 있으면 활성
    Map<String, Choice> byValue = new LinkedHashMap<>();
    Map<String, Integer> rankOf = new LinkedHashMap<>();
    for (RecordData r : rows) {
      String value = String.valueOf(r.get("value"));
      String lang = (String) r.get("language");
      int rank = language.equals(lang) ? 0 : "en".equals(lang) ? 1 : 2;
      String label = rank < 2 && r.get("label") != null ? (String) r.get("label") : value;
      boolean inactive = Boolean.TRUE.equals(r.get("inactive"));
      Choice cur = byValue.get(value);
      if (cur == null) {
        byValue.put(value, new Choice(value, label, inactive));
        rankOf.put(value, rank);
        continue;
      }
      boolean mergedInactive = cur.inactive() && inactive;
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
