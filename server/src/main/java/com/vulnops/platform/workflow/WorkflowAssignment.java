package com.vulnops.platform.workflow;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.JobFailedException;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.ScriptConditions;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 담당자 지정 (P-13 §6.3·§14.3). 고정·필드·Role·할당 규칙·수동으로 사용자나 그룹을 찾고, 못 찾으면 예비 그룹. 결재자 지정(결재 스텝의 {@code
 * chosen})도 같은 방식으로 사용자를 찾는다.
 */
@Component
class WorkflowAssignment {

  /** 찾은 담당자. 둘 다 null이면 못 찾았다 */
  record Assigned(UUID user, UUID group) {
    boolean found() {
      return user != null || group != null;
    }
  }

  private final RecordService records;
  private final ScriptConditions conditions;

  WorkflowAssignment(RecordService records, ScriptConditions conditions) {
    this.records = records;
    this.conditions = conditions;
  }

  /**
   * 작업 담당자. 못 찾으면 예비 그룹, 그것도 없으면 {@link JobFailedException}
   *
   * @param chosen 앞 작업에서 고른 다음 담당자 ({@code manual})
   */
  Assigned task(
      RecordContext system, JdbcClient jdbc, JsonNode spec, RecordData record, Assigned chosen) {
    Found f = find(system, jdbc, spec, record, chosen);
    Assigned a = f.assigned();
    String pick = f.pick() != null ? f.pick() : WorkflowCompiler.text(spec.path("pick"));
    if (!a.found()) {
      String fallback = WorkflowCompiler.text(spec.path("fallback_group"));
      UUID group = fallback == null ? null : groupByName(jdbc, fallback);
      if (group == null) {
        throw new JobFailedException("No assignee was found and the fallback group does not exist");
      }
      a = new Assigned(null, group);
    }
    if (a.user() == null && "least_busy".equals(pick)) {
      return new Assigned(leastBusy(jdbc, a.group()), a.group());
    }
    return a;
  }

  /** 결재자: 사용자로 풀리는 담당자 지정 (그룹이면 구성원 전원) */
  List<UUID> approvers(RecordContext system, JdbcClient jdbc, JsonNode spec, RecordData record) {
    Assigned a = find(system, jdbc, spec, record, null).assigned();
    if (a.user() != null) {
      return List.of(a.user());
    }
    if (a.group() == null) {
      return List.of();
    }
    return jdbc.sql(
            """
            SELECT u."sys_id" FROM "sys_user_grmember" m
              JOIN "sys_user" u ON u."sys_id" = m."user"
             WHERE m."group" = ? AND u."active" AND u."user_type" <> 'integration'
             ORDER BY u."user_name"
            """)
        .param(a.group())
        .query(UUID.class)
        .list();
  }

  /**
   * @param pick 할당 규칙이 정한 개인 선택 방식 (규칙이 아니면 null)
   */
  private record Found(Assigned assigned, String pick) {}

  private Found find(
      RecordContext system, JdbcClient jdbc, JsonNode spec, RecordData record, Assigned chosen) {
    String type = WorkflowCompiler.text(spec.path("type"));
    String value = WorkflowCompiler.text(spec.path("value"));
    if (type == null) {
      return new Found(new Assigned(null, null), null);
    }
    if ("rule".equals(type)) {
      return byRule(system, jdbc, record);
    }
    Assigned a =
        switch (type) {
          case "user" -> new Assigned(value == null ? null : userByName(jdbc, value), null);
          case "group" -> new Assigned(null, value == null ? null : groupByName(jdbc, value));
          case "field" -> byField(system, jdbc, record, value);
          case "role" -> new Assigned(value == null ? null : leastBusyWithRole(jdbc, value), null);
          case "manual" -> chosen == null ? new Assigned(null, null) : chosen;
          case "value" -> byValue(jdbc, value);
          default -> new Assigned(null, null);
        };
    return new Found(a, null);
  }

  /** 앞 스텝의 출력(치환한 값): 활성 사용자 또는 그룹의 sys_id */
  private static Assigned byValue(JdbcClient jdbc, String value) {
    UUID id;
    try {
      id = value == null ? null : UUID.fromString(value.strip());
    } catch (IllegalArgumentException e) {
      return new Assigned(null, null);
    }
    if (id == null) {
      return new Assigned(null, null);
    }
    if (active(jdbc, id)) {
      return new Assigned(id, null);
    }
    boolean group =
        jdbc.sql("SELECT \"active\" FROM \"sys_user_group\" WHERE \"sys_id\" = ?")
            .param(id)
            .query(Boolean.class)
            .optional()
            .orElse(false);
    return new Assigned(null, group ? id : null);
  }

  private Assigned byField(RecordContext system, JdbcClient jdbc, RecordData record, String path) {
    if (record == null || path == null) {
      return new Assigned(null, null);
    }
    String[] parts = path.split("\\.");
    TableMeta table = records.table(system, record.table());
    RecordData current = record;
    String reference = null;
    Object value = null;
    for (int i = 0; i < parts.length && i < 2; i++) {
      String element = parts[i];
      reference = table.activeField(element).map(f -> f.reference()).orElse(null);
      value = current.get(element);
      if (reference == null || !(value instanceof UUID id)) {
        return new Assigned(null, null);
      }
      if (i + 1 < parts.length) {
        current = records.get(system, reference, id, DisplayMode.FALSE).orElse(null);
        if (current == null) {
          return new Assigned(null, null);
        }
        table = records.table(system, reference);
      }
    }
    UUID id = (UUID) value;
    if ("sys_user".equals(reference)) {
      return new Assigned(active(jdbc, id) ? id : null, null);
    }
    if ("sys_user_group".equals(reference)) {
      Boolean on =
          jdbc.sql("SELECT \"active\" FROM \"sys_user_group\" WHERE \"sys_id\" = ?")
              .param(id)
              .query(Boolean.class)
              .optional()
              .orElse(false);
      return new Assigned(null, on ? id : null);
    }
    return new Assigned(null, null);
  }

  /** 할당 규칙을 순서대로 검사해 처음 맞는 규칙의 그룹 */
  private Found byRule(RecordContext system, JdbcClient jdbc, RecordData record) {
    if (record == null) {
      return new Found(new Assigned(null, null), null);
    }
    TableMeta table = records.table(system, record.table());
    List<String> tables = new ArrayList<>(table.hierarchy());
    if (!tables.contains(table.name())) {
      tables.add(table.name());
    }
    record Rule(String name, String condition, UUID group, String pick) {}
    List<Rule> rules =
        jdbc.sql(
                """
                SELECT r."name", r."condition", r."group", r."pick" FROM "sys_assignment_rule" r
                  JOIN "sys_user_group" g ON g."sys_id" = r."group" AND g."active"
                 WHERE r."active" AND r."table_name" = ANY(?)
                 ORDER BY r."order", r."name"
                """)
            .param(tables.toArray(String[]::new))
            .query((rs, i) ->
                new Rule(
                    rs.getString("name"),
                    rs.getString("condition"),
                    rs.getObject("group", UUID.class),
                    rs.getString("pick")))
            .list();
    for (Rule r : rules) {
      if (conditions.matches(system, table, r.condition(), record, "Assignment rule " + r.name())) {
        return new Found(new Assigned(null, r.group()), r.pick());
      }
    }
    return new Found(new Assigned(null, null), null);
  }

  /** 그룹 구성원 중 진행 중 작업이 가장 적은 사람 (같으면 user_name 순) */
  static UUID leastBusy(JdbcClient jdbc, UUID group) {
    return jdbc.sql(
            """
            SELECT u."sys_id" FROM "sys_user_grmember" m
              JOIN "sys_user" u ON u."sys_id" = m."user"
             WHERE m."group" = ? AND u."active" AND u."user_type" <> 'integration'
             ORDER BY (SELECT count(*) FROM "sys_workflow_task" t
                        WHERE t."assigned_to" = u."sys_id" AND t."state" = 'open'), u."user_name"
             LIMIT 1
            """)
        .param(group)
        .query(UUID.class)
        .optional()
        .orElse(null);
  }

  private static UUID leastBusyWithRole(JdbcClient jdbc, String role) {
    return jdbc.sql(
            """
            SELECT u."sys_id" FROM "sys_user" u
             WHERE u."active" AND u."user_type" <> 'integration'
               AND (EXISTS (SELECT 1 FROM "sys_user_has_role" h
                              JOIN "sys_user_role" r ON r."sys_id" = h."role"
                             WHERE h."user" = u."sys_id" AND r."name" = ?)
                 OR EXISTS (SELECT 1 FROM "sys_user_grmember" m
                              JOIN "sys_user_group" g ON g."sys_id" = m."group" AND g."active"
                              JOIN "sys_group_has_role" gr ON gr."group" = g."sys_id"
                              JOIN "sys_user_role" r ON r."sys_id" = gr."role"
                             WHERE m."user" = u."sys_id" AND r."name" = ?))
             ORDER BY (SELECT count(*) FROM "sys_workflow_task" t
                        WHERE t."assigned_to" = u."sys_id" AND t."state" = 'open'), u."user_name"
             LIMIT 1
            """)
        .param(role)
        .param(role)
        .query(UUID.class)
        .optional()
        .orElse(null);
  }

  static UUID userByName(JdbcClient jdbc, String name) {
    return jdbc.sql(
            """
            SELECT "sys_id" FROM "sys_user"
             WHERE "user_name" = ? AND "active" AND "user_type" <> 'integration'
            """)
        .param(name)
        .query(UUID.class)
        .optional()
        .orElse(null);
  }

  static UUID groupByName(JdbcClient jdbc, String name) {
    return jdbc.sql("SELECT \"sys_id\" FROM \"sys_user_group\" WHERE \"active\" AND \"name\" = ?")
        .param(name)
        .query(UUID.class)
        .optional()
        .orElse(null);
  }

  static boolean active(JdbcClient jdbc, UUID user) {
    return jdbc.sql(
                """
                SELECT count(*) FROM "sys_user"
                 WHERE "sys_id" = ? AND "active" AND "user_type" <> 'integration'
                """)
            .param(user)
            .query(Long.class)
            .single()
        > 0;
  }

  static boolean member(JdbcClient jdbc, UUID user, UUID group) {
    return jdbc.sql(
                """
                SELECT count(*) FROM "sys_user_grmember" m
                  JOIN "sys_user_group" g ON g."sys_id" = m."group" AND g."active"
                 WHERE m."user" = ? AND m."group" = ?
                """)
            .param(user)
            .param(group)
            .query(Long.class)
            .single()
        > 0;
  }
}
