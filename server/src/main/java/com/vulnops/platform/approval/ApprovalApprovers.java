package com.vulnops.platform.approval;

import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.security.role.RoleResolver;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 결재자 명단 (P-23 §4). 그 차수가 시작될 때 정한다. 활성 사용자(연계 사용자 제외)만 결재자가 되고, 대상 레코드를 읽을 수 없는 사람은 뺀다. 고정 SQL은 코어
 * 사용자·그룹·Role 테이블만 읽는다.
 */
@Component
class ApprovalApprovers {

  static final String USER = "user";
  static final String GROUP = "group";
  static final String FIELD = "field";
  static final String ROLE = "role";
  static final String REQUESTER = "requester";

  /** 한 차수의 결재자 상한 */
  static final int MAX = 200;

  private final RecordService records;
  private final RoleResolver roles;

  ApprovalApprovers(RecordService records, RoleResolver roles) {
    this.records = records;
    this.roles = roles;
  }

  /**
   * 지정 방식대로 찾은 활성 사용자 (순서 유지, 중복 없음). 읽기 권한은 보지 않는다.
   *
   * @param record 대상 레코드 (플랫폼 권한으로 읽은 값)
   * @param chosen 요청할 때 고른 사용자 ({@code requester} 방식)
   */
  Set<UUID> resolve(
      JdbcClient jdbc,
      String type,
      String approvers,
      TableMeta table,
      RecordData record,
      Collection<UUID> chosen) {
    List<String> names = names(approvers);
    Set<UUID> users = new LinkedHashSet<>();
    switch (type) {
      case USER ->
          users.addAll(
              jdbc.sql(
                      "SELECT \"sys_id\" FROM \"sys_user\" WHERE \"user_name\" = ANY(?) ORDER BY"
                          + " \"user_name\"")
                  .param(names.toArray(String[]::new))
                  .query(UUID.class)
                  .list());
      case GROUP -> users.addAll(members(jdbc, groupsByName(jdbc, names)));
      case FIELD -> {
        for (String name : names) {
          Optional<FieldMeta> field = table.activeField(name);
          Object value = record.get(name);
          if (field.isEmpty() || !(value instanceof UUID id)) {
            continue;
          }
          if ("sys_user_group".equals(field.get().reference())) {
            users.addAll(members(jdbc, List.of(id)));
          } else {
            users.add(id);
          }
        }
      }
      case ROLE ->
          users.addAll(
              jdbc.sql(
                      """
                      SELECT u."sys_id" FROM "sys_user" u
                       WHERE EXISTS (SELECT 1 FROM "sys_user_has_role" h
                                       JOIN "sys_user_role" r ON r."sys_id" = h."role"
                                      WHERE h."user" = u."sys_id" AND r."name" = ANY(?))
                          OR EXISTS (SELECT 1 FROM "sys_user_grmember" m
                                       JOIN "sys_user_group" g ON g."sys_id" = m."group" AND g."active"
                                       JOIN "sys_group_has_role" gr ON gr."group" = g."sys_id"
                                       JOIN "sys_user_role" r ON r."sys_id" = gr."role"
                                      WHERE m."user" = u."sys_id" AND r."name" = ANY(?))
                       ORDER BY u."user_name"
                      """)
                  .param(names.toArray(String[]::new))
                  .param(names.toArray(String[]::new))
                  .query(UUID.class)
                  .list());
      case REQUESTER -> users.addAll(chosen == null ? List.of() : chosen);
      default -> {}
    }
    Set<UUID> active = activeUsers(jdbc, users);
    users.retainAll(active);
    if (users.size() > MAX) {
      throw RecordErrors.badRequest("APPROVAL_TOO_MANY", Msg.of("server.approval.tooMany", MAX));
    }
    return users;
  }

  /** 대상 레코드를 읽을 수 있는 사람만 */
  List<UUID> readable(
      JdbcClient jdbc, TenantKey tenant, Collection<UUID> users, String table, UUID document) {
    List<UUID> out = new ArrayList<>();
    for (UUID user : users) {
      Optional<RecordContext> ctx = context(jdbc, tenant, user);
      if (ctx.isPresent()
          && records.get(ctx.get(), table, document, DisplayMode.FALSE).isPresent()) {
        out.add(user);
      }
    }
    return out;
  }

  /** 활성 사용자 (연계 사용자 제외)의 권한으로 읽고 쓰는 컨텍스트 */
  Optional<RecordContext> context(JdbcClient jdbc, TenantKey tenant, UUID user) {
    return jdbc.sql(
            """
            SELECT "user_name", "language", "time_zone" FROM "sys_user"
             WHERE "sys_id" = ? AND "active" AND "user_type" <> 'integration'
            """)
        .param(user)
        .query((rs, i) ->
            new RecordContext(
                tenant,
                user,
                rs.getString("user_name"),
                Set.copyOf(roles.effectiveRoles(jdbc, user, Set.of())),
                false,
                CaptureMode.CURRENT,
                false,
                null,
                rs.getString("language"),
                rs.getString("time_zone")))
        .optional();
  }

  static List<String> names(String text) {
    if (text == null || text.isBlank()) {
      return List.of();
    }
    return Arrays.stream(text.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
  }

  static List<UUID> groupsByName(JdbcClient jdbc, List<String> names) {
    return jdbc.sql(
            "SELECT \"sys_id\" FROM \"sys_user_group\" WHERE \"active\" AND \"name\" = ANY(?)")
        .param(names.toArray(String[]::new))
        .query(UUID.class)
        .list();
  }

  private static List<UUID> members(JdbcClient jdbc, List<UUID> groups) {
    if (groups.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            SELECT DISTINCT u."sys_id", u."user_name" FROM "sys_user_grmember" m
              JOIN "sys_user_group" g ON g."sys_id" = m."group" AND g."active"
              JOIN "sys_user" u ON u."sys_id" = m."user"
             WHERE m."group" = ANY(?) ORDER BY u."user_name"
            """)
        .param(groups.toArray(UUID[]::new))
        .query((rs, i) -> rs.getObject("sys_id", UUID.class))
        .list();
  }

  private static Set<UUID> activeUsers(JdbcClient jdbc, Collection<UUID> users) {
    if (users.isEmpty()) {
      return Set.of();
    }
    return Set.copyOf(
        jdbc.sql(
                """
                SELECT "sys_id" FROM "sys_user"
                 WHERE "sys_id" = ANY(?) AND "active" AND "user_type" <> 'integration'
                """)
            .param(users.toArray(UUID[]::new))
            .query(UUID.class)
            .list());
  }
}
