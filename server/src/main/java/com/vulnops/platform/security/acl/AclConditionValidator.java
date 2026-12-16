package com.vulnops.platform.security.acl;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.QuerySqlTranslator;
import com.vulnops.platform.script.ScriptRunner;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * ACL 저장 시 condition 검사 (P-05 §4): 문법과, 대상 테이블이 정해지면 필드·연산자·값까지 확인한다. 실패하면 400 ({@code
 * errors[].field=condition}). {@code gs.getUserID()} 외의 {@code javascript:} 동적 값이 있으면 문법만 검사한다
 * (P-06).
 */
@Component
public class AclConditionValidator implements SchemaWriteHook {

  private static final String TABLE = "sys_security_acl";

  private final DictionaryService dictionary;

  public AclConditionValidator(DictionaryService dictionary) {
    this.dictionary = dictionary;
  }

  @Override
  public boolean supports(String table) {
    return TABLE.equals(table);
  }

  @Override
  public void beforeSave(Event event) {
    if (event.operation() == Operation.DELETE) {
      return;
    }
    RecordData acl = event.current();
    if (AclRule.UI_PAGE.equals(acl.get("type"))) {
      uiPage(acl);
      return;
    }
    if (!(acl.get("condition") instanceof String condition) || condition.isBlank()) {
      return;
    }
    Optional<String> resolved = AclConditions.resolve(condition, new UUID(0L, 1L));
    if (resolved.isEmpty()) {
      // 그 밖의 javascript: 값은 실행 시점에 정해진다 (P-06): 문법만 검사하고, 표현식 구문은 ScriptSyntaxValidator가 본다
      try {
        EncodedQuery.parse(ScriptRunner.withPlaceholders(condition));
        return;
      } catch (ApiException e) {
        throw invalid(e.msg());
      }
    }
    try {
      EncodedQuery query = EncodedQuery.parse(resolved.get());
      Optional<TableMeta> target = targetTable(event, acl);
      if (target.isPresent()) {
        Map<String, TableMeta> tables = dictionary.tables(event.ctx().tenant());
        new QuerySqlTranslator(target.get(), tables::get).where(query);
      }
    } catch (ApiException e) {
      throw invalid(e.msg());
    }
  }

  /** UI 페이지는 레코드가 아니라 condition을 평가할 대상이 없다 (P-20 §4.1) */
  private static void uiPage(RecordData acl) {
    if (!"read".equals(acl.get("operation"))) {
      throw RecordErrors.validation(
          List.of(new FieldError("operation", Msg.of("server.acl.uiPage.operation"))));
    }
    if (acl.get("condition") instanceof String condition && !condition.isBlank()) {
      throw invalid(Msg.of("server.acl.uiPage.condition"));
    }
  }

  /** record: name, field: name의 '.' 앞. '*'이거나 아직 없는 테이블이면 문법만 검사한다. */
  private Optional<TableMeta> targetTable(Event event, RecordData acl) {
    String name = acl.get("name") instanceof String n ? n : "";
    String type = acl.get("type") instanceof String t ? t : AclRule.RECORD;
    String table =
        switch (type) {
          case AclRule.RECORD -> name;
          case AclRule.FIELD -> name.contains(".") ? name.substring(0, name.indexOf('.')) : "";
          default -> "";
        };
    if (table.isEmpty() || AclEngine.WILDCARD.equals(table)) {
      return Optional.empty();
    }
    return dictionary.table(event.ctx().tenant(), table);
  }

  private static ApiException invalid(Msg message) {
    return RecordErrors.validation(List.of(new FieldError("condition", message)));
  }
}
