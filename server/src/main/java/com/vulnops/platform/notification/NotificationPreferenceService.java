package com.vulnops.platform.notification;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 내 알림 설정 (P-12 §B.6). 로그인한 본인의 설정만 읽고 쓴다. 끈 알림만 {@code sys_user_notification}에 한 줄씩 남는다. 표는 admin만
 * 읽을 수 있으므로 쓰기는 이 서비스가 플랫폼 권한으로 한다.
 */
@Service
class NotificationPreferenceService {

  static final String TABLE = "sys_user_notification";

  record Preference(
      UUID sysId, String name, String description, boolean mandatory, boolean enabled) {}

  private final RecordService records;
  private final NotificationCache cache;

  NotificationPreferenceService(RecordService records, NotificationCache cache) {
    this.records = records;
    this.cache = cache;
  }

  List<Preference> list(RecordContext ctx) {
    UUID user = user(ctx);
    Set<UUID> off =
        rows(ctx, user).stream().map(r -> (UUID) r.get("notification")).collect(Collectors.toSet());
    RecordContext system = RecordContext.system(ctx.tenant());
    return cache.active(ctx.tenant()).stream()
        .map(n -> {
          String description =
              records
                  .get(system, Notification.TABLE, n.sysId(), DisplayMode.FALSE)
                  .map(r -> (String) r.get("description"))
                  .orElse(null);
          return new Preference(
              n.sysId(),
              n.name(),
              description,
              n.mandatory(),
              n.mandatory() || !off.contains(n.sysId()));
        })
        .toList();
  }

  void set(RecordContext ctx, UUID notification, boolean enabled) {
    UUID user = user(ctx);
    Notification n =
        cache.active(ctx.tenant()).stream()
            .filter(x -> x.sysId().equals(notification))
            .findFirst()
            .orElseThrow(RecordErrors::recordNotFound);
    if (n.mandatory() && !enabled) {
      throw new ApiException(
          HttpStatus.CONFLICT, "NOTIFICATION_MANDATORY", Msg.of("server.notification.mandatory"));
    }
    RecordContext system = RecordContext.system(ctx.tenant(), ctx.actor());
    List<RecordData> existing =
        rows(ctx, user).stream().filter(r -> notification.equals(r.get("notification"))).toList();
    if (enabled) {
      existing.forEach(r -> records.delete(system, TABLE, r.sysId(), null));
    } else if (existing.isEmpty()) {
      records.insert(system, TABLE, Map.of("user", user, "notification", notification));
    }
  }

  private List<RecordData> rows(RecordContext ctx, UUID user) {
    return records
        .query(
            RecordContext.system(ctx.tenant()),
            TABLE,
            EncodedQuery.parse("user=" + user),
            RecordService.MAX_LIMIT,
            0,
            DisplayMode.FALSE)
        .rows();
  }

  /** 로그인한 사람만. 연계 사용자처럼 사용자 레코드가 없는 호출은 거부한다 */
  private static UUID user(RecordContext ctx) {
    if (ctx.userSysId() == null || ctx.system()) {
      throw RecordErrors.forbidden();
    }
    return ctx.userSysId();
  }
}
