package com.vulnops.platform.notification;

import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.mail.MailAddresses;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.FieldPaths;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.security.role.RoleResolver;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 알림의 수신자 (P-12 §B.3.2). 등록된 사용자에게만 보낸다: 그룹은 구성원 각자에게 보내고, 비활성·연계 사용자와 메일 주소가 없는 사용자는 뺀다. 사용자·그룹
 * 조회는 고정 SQL이다 (작업 실행 사용자 조회와 같음).
 */
@Component
class NotificationRecipients {

  static final String USER_TABLE = "sys_user";
  static final String GROUP_TABLE = "sys_user_group";

  /** 받을 사람. {@link #context}가 그 사람의 권한·언어·시간대 */
  record Recipient(UUID sysId, String userName, String email, RecordContext context) {}

  private final TenantJdbc tenantJdbc;
  private final RoleResolver roles;
  private final RecordService records;
  private final DictionaryService dictionary;

  NotificationRecipients(
      TenantJdbc tenantJdbc,
      RoleResolver roles,
      RecordService records,
      DictionaryService dictionary) {
    this.tenantJdbc = tenantJdbc;
    this.roles = roles;
    this.records = records;
    this.dictionary = dictionary;
  }

  /**
   * 알림 정의와 호출한 쪽이 정한 사람을 합친다. 일을 일으킨 사람은 {@code send_to_self}가 아니면 뺀다.
   *
   * @param record 대상 레코드 (ACL 없이 읽은 값, 없으면 null)
   */
  Set<UUID> resolve(
      RecordContext system,
      Notification n,
      TableMeta table,
      RecordData record,
      NotificationSender.Trigger trigger) {
    Set<UUID> users = new LinkedHashSet<>();
    Set<UUID> groups = new LinkedHashSet<>();
    tenantJdbc.inTenant(
        system.tenant(),
        jdbc -> {
          users.addAll(ids(jdbc, "sys_user", "user_name", n.users()));
          groups.addAll(ids(jdbc, "sys_user_group", "name", n.groups()));
          return null;
        });
    if (record != null && table != null && !n.fields().isEmpty()) {
      fieldValues(system, table, record, n.fields(), users, groups);
    }
    if (trigger.event() != null) {
      if (n.eventParm1()) {
        users.addAll(uuids(trigger.event().parm1()));
      }
      if (n.eventParm2()) {
        users.addAll(uuids(trigger.event().parm2()));
      }
    }
    users.addAll(trigger.users());
    groups.addAll(trigger.groups());
    if (!groups.isEmpty()) {
      users.addAll(members(system.tenant(), groups));
    }
    if (!n.sendToSelf() && trigger.actor() != null) {
      users.remove(trigger.actor());
    }
    return users;
  }

  /** 레코드 필드가 가리키는 사용자·그룹. 경로는 저장할 때 검사했지만 그 뒤 딕셔너리가 바뀌었으면 건너뛴다 */
  private void fieldValues(
      RecordContext system,
      TableMeta table,
      RecordData record,
      List<String> paths,
      Set<UUID> users,
      Set<UUID> groups) {
    Map<String, TableMeta> tables = dictionary.tables(system.tenant());
    RecordData copy = record.copy();
    List<String> walks = paths.stream().filter(FieldPaths::isDotWalk).toList();
    if (!walks.isEmpty()) {
      records.resolvePaths(system, table, List.of(copy), walks, DisplayMode.FALSE);
    }
    for (String path : paths) {
      FieldMeta last = FieldPaths.resolve(table, path, tables).map(List::getLast).orElse(null);
      if (last == null || !(copy.get(path) instanceof UUID id)) {
        continue;
      }
      if (USER_TABLE.equals(last.reference())) {
        users.add(id);
      } else if (GROUP_TABLE.equals(last.reference())) {
        groups.add(id);
      }
    }
  }

  /** 이 알림을 끈 사용자 (P-12 §B.6) */
  Set<UUID> optedOut(TenantKey tenant, UUID notification) {
    return tenantJdbc.inTenant(
        tenant,
        jdbc ->
            Set.copyOf(
                jdbc.sql(
                        "SELECT \"user\" FROM \"sys_user_notification\" WHERE \"notification\" = ?")
                    .param(notification)
                    .query(UUID.class)
                    .list()));
  }

  /** 미리보기용: 메일 주소가 없어도 활성 사용자면 읽는다 */
  java.util.Optional<Recipient> preview(TenantKey tenant, UUID id) {
    return load(tenant, List.of(id), true).stream().findFirst();
  }

  /** 메일을 받을 수 있는 사용자만 남긴다 (순서 유지). */
  List<Recipient> load(TenantKey tenant, Collection<UUID> ids) {
    return load(tenant, ids, false);
  }

  private List<Recipient> load(TenantKey tenant, Collection<UUID> ids, boolean anyAddress) {
    if (ids.isEmpty()) {
      return List.of();
    }
    List<UUID> list = List.copyOf(ids);
    return tenantJdbc.inTenant(
        tenant,
        jdbc -> {
          Map<UUID, Recipient> found = new java.util.HashMap<>();
          for (int from = 0; from < list.size(); from += 500) {
            List<UUID> chunk = list.subList(from, Math.min(list.size(), from + 500));
            jdbc.sql(
                    """
                    SELECT "sys_id", "user_name", "email", "language", "time_zone"
                      FROM "sys_user"
                     WHERE "active" AND "user_type" <> 'integration' AND "sys_id" IN (\
                    """
                        + marks(chunk.size())
                        + ")")
                .params(new ArrayList<Object>(chunk))
                .query(rs -> {
                  String email = rs.getString("email");
                  if (!anyAddress && !MailAddresses.valid(email)) {
                    return;
                  }
                  UUID id = rs.getObject("sys_id", UUID.class);
                  String name = rs.getString("user_name");
                  found.put(
                      id,
                      new Recipient(
                          id,
                          name,
                          email,
                          new RecordContext(
                              tenant,
                              id,
                              name,
                              Set.copyOf(roles.effectiveRoles(jdbc, id, Set.of())),
                              false,
                              CaptureMode.CURRENT,
                              false,
                              null,
                              rs.getString("language"),
                              rs.getString("time_zone"))));
                });
          }
          return list.stream().map(found::get).filter(r -> r != null).toList();
        });
  }

  private static List<UUID> ids(JdbcClient jdbc, String table, String column, List<String> names) {
    if (names.isEmpty()) {
      return List.of();
    }
    // 고정 테이블·컬럼 이름이다
    String extra = "sys_user_group".equals(table) ? " AND \"active\"" : "";
    return jdbc.sql(
            "SELECT \"sys_id\" FROM \""
                + table
                + "\" WHERE \""
                + column
                + "\" IN ("
                + marks(names.size())
                + ")"
                + extra)
        .params(new ArrayList<Object>(names))
        .query(UUID.class)
        .list();
  }

  /** 활성 그룹의 직접 구성원 */
  private List<UUID> members(TenantKey tenant, Set<UUID> groups) {
    List<UUID> list = List.copyOf(groups);
    return tenantJdbc.inTenant(
        tenant,
        jdbc ->
            jdbc.sql(
                    """
                    SELECT DISTINCT m."user" FROM "sys_user_grmember" m
                      JOIN "sys_user_group" g ON g."sys_id" = m."group"
                     WHERE g."active" AND m."group" IN (\
                    """
                        + marks(list.size())
                        + ")")
                .params(new ArrayList<Object>(list))
                .query(UUID.class)
                .list());
  }

  /** 쉼표로 나눈 sys_id. 형식이 틀린 값은 건너뛴다 */
  static List<UUID> uuids(String value) {
    List<UUID> out = new ArrayList<>();
    for (String s : Notification.list(value)) {
      try {
        out.add(UUID.fromString(s));
      } catch (IllegalArgumentException ignored) {
        // 사용자 sys_id가 아닌 값
      }
    }
    return out;
  }

  private static String marks(int n) {
    return String.join(", ", java.util.Collections.nCopies(n, "?"));
  }
}
