package com.vulnops.platform.approval;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 결재 양식·결재선 정의의 저장 검증 (P-23 §3·§4·§8). 진행 중인 결재가 있는 양식은 삭제할 수 없다. */
@Component
class ApprovalTemplateWriteHook implements SchemaWriteHook {

  private static final Pattern FIELD_VARIABLE = Pattern.compile("\\$\\{([^}]*)}");
  private static final Set<String> PEOPLE = Set.of("sys_user", "sys_user_group");

  private final DictionaryService dictionary;

  ApprovalTemplateWriteHook(DictionaryService dictionary) {
    this.dictionary = dictionary;
  }

  @Override
  public boolean supports(String table) {
    return ApprovalService.TEMPLATE.equals(table) || ApprovalService.TEMPLATE_LINE.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      if (ApprovalService.TEMPLATE.equals(e.table().name())
          && inUse(e.jdbc(), e.previous().sysId())) {
        throw new ApiException(
            HttpStatus.CONFLICT,
            "APPROVAL_TEMPLATE_IN_USE",
            Msg.of("server.approval.templateInUse"));
      }
      return;
    }
    List<FieldError> errors = new ArrayList<>();
    RecordData r = e.current();
    if (ApprovalService.TEMPLATE.equals(e.table().name())) {
      template(e, r, errors);
    } else {
      line(e, r, errors);
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private void template(Event e, RecordData r, List<FieldError> errors) {
    String tableName = (String) r.get("table_name");
    Optional<TableMeta> table =
        tableName == null ? Optional.empty() : dictionary.table(e.ctx().tenant(), tableName);
    if (table.isEmpty()) {
      errors.add(new FieldError("table_name", Msg.of("server.approval.templateTable", tableName)));
      return;
    }
    List<String> unknown =
        ApprovalApprovers.names((String) r.get("fields")).stream()
            .filter(f -> table.get().activeField(f).isEmpty())
            .toList();
    if (!unknown.isEmpty()) {
      errors.add(new FieldError("fields", Msg.of("server.approval.unknownFields", unknown)));
    }
    String subject = (String) r.get("subject");
    if (subject != null) {
      Matcher m = FIELD_VARIABLE.matcher(subject);
      while (m.find()) {
        String f = m.group(1);
        if (!f.matches("[a-z0-9_]+") || table.get().activeField(f).isEmpty()) {
          errors.add(new FieldError("subject", Msg.of("server.approval.subjectField", f)));
          break;
        }
      }
    }
  }

  private void line(Event e, RecordData r, List<FieldError> errors) {
    Integer order = (Integer) r.get("order");
    if (order == null || order < 1) {
      errors.add(new FieldError("order", Msg.of("server.approval.order")));
    }
    String rule = (String) r.get("rule");
    Integer value = (Integer) r.get("rule_value");
    if (ApprovalRules.COUNT.equals(rule) && (value == null || value < 1)) {
      errors.add(new FieldError("rule_value", Msg.of("server.approval.ruleCount")));
    }
    if (ApprovalRules.PERCENT.equals(rule) && (value == null || value < 1 || value > 100)) {
      errors.add(new FieldError("rule_value", Msg.of("server.approval.rulePercent")));
    }
    // 전결은 결재 칸에서만, "반대해도 진행"은 합의 칸에서만 (§9·§11)
    String kind = (String) r.get("kind");
    if (Boolean.TRUE.equals(r.get("allow_final")) && !ApprovalService.KIND_APPROVE.equals(kind)) {
      errors.add(new FieldError("allow_final", Msg.of("server.approval.finalKind")));
    }
    if (Boolean.TRUE.equals(r.get("agree_continue")) && !ApprovalService.KIND_AGREE.equals(kind)) {
      errors.add(new FieldError("agree_continue", Msg.of("server.approval.agreeKind")));
    }
    Integer due = (Integer) r.get("due_hours");
    if (due != null && due < 1) {
      errors.add(new FieldError("due_hours", Msg.of("server.approval.dueHours")));
    }
    String type = (String) r.get("approver_type");
    List<String> names = ApprovalApprovers.names((String) r.get("approvers"));
    if (ApprovalApprovers.REQUESTER.equals(type)) {
      return;
    }
    if (names.isEmpty()) {
      errors.add(new FieldError("approvers", Msg.of("server.approval.approversRequired")));
      return;
    }
    JdbcClient jdbc = e.jdbc();
    List<String> missing =
        switch (type == null ? "" : type) {
          case ApprovalApprovers.USER -> missing(jdbc, "sys_user", "user_name", names);
          case ApprovalApprovers.GROUP -> missing(jdbc, "sys_user_group", "name", names);
          case ApprovalApprovers.ROLE -> missing(jdbc, "sys_user_role", "name", names);
          case ApprovalApprovers.FIELD -> missingFields(e, r, names);
          default -> List.of();
        };
    if (!missing.isEmpty()) {
      errors.add(new FieldError("approvers", Msg.of("server.approval.unknownApprovers", missing)));
    }
  }

  /** 양식 테이블의 사용자·그룹 참조 필드가 아닌 이름 */
  private List<String> missingFields(Event e, RecordData line, List<String> names) {
    UUID template = (UUID) line.get("template");
    String tableName =
        template == null
            ? null
            : e.jdbc()
                .sql("SELECT \"table_name\" FROM \"sys_approval_template\" WHERE \"sys_id\" = ?")
                .param(template)
                .query(String.class)
                .optional()
                .orElse(null);
    Optional<TableMeta> table =
        tableName == null ? Optional.empty() : dictionary.table(e.ctx().tenant(), tableName);
    return names.stream()
        .filter(n ->
            table
                .flatMap(t -> t.activeField(n))
                .map(FieldMeta::reference)
                .filter(PEOPLE::contains)
                .isEmpty())
        .toList();
  }

  /** 고정 코어 테이블·컬럼에서 이름이 없는 것 */
  private static List<String> missing(
      JdbcClient jdbc, String table, String column, List<String> names) {
    List<String> found =
        jdbc.sql(
                "SELECT \""
                    + column
                    + "\" FROM \""
                    + table
                    + "\" WHERE \""
                    + column
                    + "\" = ANY(?)")
            .param(names.toArray(String[]::new))
            .query(String.class)
            .list();
    return names.stream().filter(n -> !found.contains(n)).toList();
  }

  private static boolean inUse(JdbcClient jdbc, UUID template) {
    return jdbc.sql(
                "SELECT count(*) FROM \"sys_approval_request\" WHERE \"template\" = ? AND \"state\" ="
                    + " 'pending'")
            .param(template)
            .query(Long.class)
            .single()
        > 0;
  }
}
