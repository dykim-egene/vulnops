package com.vulnops.platform.script;

import com.vulnops.common.ApiException;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.RecordMatcher;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** Business Rule·스크립트 액션의 condition 검사. {@code javascript:} 동적 값은 실행 사용자로 계산한다. */
@Component
public class ScriptConditions {

  private final ScriptRunner runner;
  private final DictionaryService dictionary;
  private final ObjectProvider<RecordService> records;

  public ScriptConditions(
      ScriptRunner runner, DictionaryService dictionary, ObjectProvider<RecordService> records) {
    this.runner = runner;
    this.dictionary = dictionary;
    this.records = records;
  }

  /**
   * @param owner 오류에 쓸 이름 (예: {@code Business Rule Set severity})
   */
  public boolean matches(
      RecordContext ctx, TableMeta table, String condition, RecordData record, String owner) {
    if (condition == null || condition.isBlank()) {
      return true;
    }
    String resolved = runner.resolveDynamicValues(ctx, condition);
    RecordContext system = RecordContext.system(ctx.tenant());
    Map<String, TableMeta> tables = dictionary.tables(ctx.tenant());
    RecordMatcher matcher =
        new RecordMatcher(
            tables::get, (t, id) -> records.getObject().get(system, t, id, DisplayMode.FALSE));
    try {
      return matcher.matches(table, record, EncodedQuery.parse(resolved));
    } catch (ApiException e) {
      throw new ScriptException(
          ScriptException.Kind.RUNTIME,
          ScriptRunner.GENERIC_ERROR,
          owner + " condition error: " + e.getMessage(),
          null,
          null);
    }
  }
}
