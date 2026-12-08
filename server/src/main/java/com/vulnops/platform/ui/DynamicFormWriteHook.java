package com.vulnops.platform.ui;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.RecordValidator;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.Operator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 동적 폼 메타데이터 저장 검사 (P-08 §7·§8): UI Policy 조건(클라이언트에서 평가 가능한 것만), 정책 액션 필드, Client Script 대상. 오류는
 * 400 {@code errors[].field}. 스크립트 구문 검사는 {@code ScriptSyntaxValidator}(422)가 한다.
 */
@Component
public class DynamicFormWriteHook implements SchemaWriteHook {

  /** UI Policy 조건에서 허용하는 유일한 동적 값 (클라이언트가 현재 사용자 sys_id로 치환) */
  static final String USER_ID = "javascript:gs.getUserID()";

  static final Set<String> CLIENT_TYPES = Set.of("onLoad", "onChange", "onSubmit");
  private static final Set<String> TABLES =
      Set.of(UiMetadataCache.POLICY, UiMetadataCache.POLICY_ACTION, UiMetadataCache.CLIENT_SCRIPT);

  private final DictionaryService dictionary;
  private final ObjectProvider<RecordService> records;

  public DynamicFormWriteHook(DictionaryService dictionary, ObjectProvider<RecordService> records) {
    this.dictionary = dictionary;
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData r = e.current();
    Map<String, TableMeta> all = dictionary.tables(e.ctx().tenant());
    List<FieldError> errors = new ArrayList<>();
    switch (e.table().name()) {
      case UiMetadataCache.POLICY -> {
        TableMeta table = table(r, all, errors);
        if (table != null && touched(e, "conditions", "table")) {
          conditionErrors((String) r.get("conditions"), table, all)
              .forEach(m -> errors.add(new FieldError("conditions", m)));
        }
      }
      case UiMetadataCache.POLICY_ACTION -> {
        if (touched(e, "field", "ui_policy")) {
          policyAction(e.ctx(), r, all, errors);
        }
      }
      case UiMetadataCache.CLIENT_SCRIPT -> {
        TableMeta table = table(r, all, errors);
        String type = (String) r.get("type");
        String field = (String) r.get("field");
        if (!CLIENT_TYPES.contains(type)) {
          errors.add(new FieldError("type", Msg.of("server.ui.clientScript.type")));
        } else if ("onChange".equals(type)) {
          if (field == null || field.isBlank()) {
            errors.add(new FieldError("field", Msg.of("server.ui.clientScript.field")));
          } else if (table != null && table.activeField(field).isEmpty()) {
            errors.add(new FieldError("field", Msg.of("server.ui.fieldNotInTable")));
          }
        }
      }
      default -> {}
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  /**
   * P-08 §7: 클라이언트가 폼 값만으로 평가할 수 있는 조건인지. 파싱 가능, dot-walk 없음, 대상 테이블(상속 포함) 필드, {@code
   * javascript:}는 {@link #USER_ID}만.
   */
  static List<Msg> conditionErrors(String conditions, TableMeta table, Map<String, TableMeta> all) {
    List<Msg> out = new ArrayList<>();
    if (conditions == null || conditions.isBlank()) {
      return out;
    }
    EncodedQuery query;
    try {
      query = EncodedQuery.parse(conditions);
    } catch (ApiException ex) {
      out.add(ex.msg());
      return out;
    }
    for (EncodedQuery.Group g : query.groups()) {
      for (EncodedQuery.Clause c : g.clauses()) {
        for (EncodedQuery.Condition cond : c.conditions()) {
          List<String> paths = new ArrayList<>();
          paths.add(cond.field());
          if (cond.operator() == Operator.SAMEAS || cond.operator() == Operator.NSAMEAS) {
            paths.add(cond.value());
          } else if (cond.value() != null
              && cond.value().contains("javascript:")
              && !USER_ID.equals(cond.value().trim())) {
            out.add(Msg.of("server.ui.condition.dynamic", USER_ID, cond.field()));
          }
          for (String p : paths) {
            if (p == null || p.contains(".")) {
              out.add(Msg.of("server.ui.condition.dotWalk", p));
            } else if (table.activeField(p).isEmpty()) {
              out.add(Msg.of("server.ui.fieldNotInTableNamed", p));
            }
          }
        }
      }
    }
    return out;
  }

  private void policyAction(
      RecordContext ctx, RecordData r, Map<String, TableMeta> all, List<FieldError> errors) {
    if (!(r.get("ui_policy") instanceof UUID policyId)) {
      errors.add(new FieldError("ui_policy", Msg.of("server.ui.policy.required")));
      return;
    }
    RecordData policy =
        records
            .getObject()
            .get(
                RecordContext.system(ctx.tenant()),
                UiMetadataCache.POLICY,
                policyId,
                DisplayMode.FALSE)
            .orElse(null);
    if (policy == null) {
      errors.add(new FieldError("ui_policy", Msg.of("server.ui.policy.missing")));
      return;
    }
    TableMeta table = all.get((String) policy.get("table"));
    String field = (String) r.get("field");
    if (table == null || field == null || table.activeField(field).isEmpty()) {
      errors.add(new FieldError("field", Msg.of("server.ui.policy.field")));
    }
  }

  private static TableMeta table(
      RecordData r, Map<String, TableMeta> all, List<FieldError> errors) {
    Object name = r.get("table");
    TableMeta table = name instanceof String s ? all.get(s) : null;
    if (table == null) {
      errors.add(new FieldError("table", Msg.of("server.ui.tableMissing")));
    }
    return table;
  }

  private static boolean touched(Event e, String... fields) {
    if (e.operation() != Operation.WRITE) {
      return true;
    }
    for (String f : fields) {
      if (RecordValidator.differs(e.previous().get(f), e.current().get(f))) {
        return true;
      }
    }
    return false;
  }
}
