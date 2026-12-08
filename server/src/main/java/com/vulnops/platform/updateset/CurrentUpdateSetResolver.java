package com.vulnops.platform.updateset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.common.SysIds;
import com.vulnops.platform.record.RecordContext;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 현재 Update Set 결정 (P-03 §8): 사용자 기본설정 {@code sys_update_set} → 없으면 레코드 스코프의 {@code Default}.
 *
 * <p>Update Set 엔진 내부 읽기·쓰기라 레코드 엔진을 거치지 않는다 (P-03 §8, 감사 테이블 예외와 같은 취급). 항상 호출자의 테넌트 트랜잭션 안에서
 * 실행된다.
 */
@Component
public class CurrentUpdateSetResolver {

  public static final String PREFERENCE = "sys_update_set";
  public static final String DEFAULT_NAME = "Default";
  public static final String IN_PROGRESS = "in_progress";

  private static final String GLOBAL_SCOPE = "global";
  private static final String SELECT_SET =
      "SELECT sys_id, name, state, application FROM sys_update_set ";

  /** application이 null인 세트는 global 스코프로 본다. */
  public record UpdateSetRef(UUID sysId, String name, String state, UUID application) {

    public boolean inProgress() {
      return IN_PROGRESS.equals(state);
    }
  }

  /** 레코드를 기록할 세트. 세트가 진행 중이 아니거나 스코프가 다르면 400 (호출자 트랜잭션 롤백). */
  UpdateSetRef forWrite(JdbcClient jdbc, RecordContext ctx, UUID recordScope) {
    UpdateSetRef set =
        preferred(jdbc, ctx.userSysId(), true)
            .orElseGet(() -> defaultFor(jdbc, recordScope, ctx.actor()));
    if (!set.inProgress()) {
      throw notInProgress(set);
    }
    if (!set.application().equals(recordScope)) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST,
          "UPDATE_SET_SCOPE_MISMATCH",
          Msg.of("server.updateset.scopeMismatch", set.name()));
    }
    return set;
  }

  /** 사용자 기본설정의 세트. 기본설정이 없거나 세트가 삭제됐으면 empty. */
  public Optional<UpdateSetRef> preferred(JdbcClient jdbc, UUID userSysId, boolean lock) {
    if (userSysId == null) {
      return Optional.empty();
    }
    return jdbc.sql("SELECT value FROM sys_user_preference WHERE \"user\" = ? AND name = ?")
        .param(userSysId)
        .param(PREFERENCE)
        .query(String.class)
        .optional()
        .flatMap(CurrentUpdateSetResolver::parseUuid)
        .flatMap(id -> find(jdbc, id, lock));
  }

  /** {@code lock}이면 FOR SHARE — 캡처 중 세트가 complete로 바뀌는 것을 막는다. */
  public Optional<UpdateSetRef> find(JdbcClient jdbc, UUID sysId, boolean lock) {
    UUID global = globalScope(jdbc);
    return jdbc.sql(SELECT_SET + "WHERE sys_id = ?" + (lock ? " FOR SHARE" : ""))
        .param(sysId)
        .query((rs, i) -> ref(rs, global))
        .optional();
  }

  public Optional<UpdateSetRef> findDefault(JdbcClient jdbc, UUID scope) {
    UUID global = globalScope(jdbc);
    return jdbc.sql(SELECT_SET + "WHERE name = ? AND COALESCE(application, ?) = ? FOR SHARE")
        .param(DEFAULT_NAME)
        .param(global)
        .param(scope)
        .query((rs, i) -> ref(rs, global))
        .optional();
  }

  /** 스코프의 Default 세트. 없으면 만든다 (동시 생성은 부분 unique index로 1개만 남는다). */
  UpdateSetRef defaultFor(JdbcClient jdbc, UUID scope, String actor) {
    return findDefault(jdbc, scope)
        .orElseGet(() -> {
          jdbc.sql(
                  "INSERT INTO sys_update_set (sys_id, sys_created_by, sys_updated_by, name,"
                      + " state, application, description) VALUES (?, ?, ?, ?, ?, ?, ?)"
                      + " ON CONFLICT DO NOTHING")
              .param(SysIds.newId())
              .param(actor)
              .param(actor)
              .param(DEFAULT_NAME)
              .param(IN_PROGRESS)
              .param(scope)
              .param("Default Update Set of the scope (created automatically)")
              .update();
          return findDefault(jdbc, scope).orElseThrow();
        });
  }

  public UUID globalScope(JdbcClient jdbc) {
    return jdbc.sql("SELECT sys_id FROM sys_scope WHERE scope = ?")
        .param(GLOBAL_SCOPE)
        .query(UUID.class)
        .single();
  }

  static ApiException notInProgress(UpdateSetRef set) {
    return new ApiException(
        HttpStatus.BAD_REQUEST,
        "UPDATE_SET_NOT_IN_PROGRESS",
        Msg.of("server.updateset.notInProgress", set.name()));
  }

  private static UpdateSetRef ref(java.sql.ResultSet rs, UUID global) throws java.sql.SQLException {
    UUID app = rs.getObject("application", UUID.class);
    return new UpdateSetRef(
        rs.getObject("sys_id", UUID.class),
        rs.getString("name"),
        rs.getString("state"),
        app != null ? app : global);
  }

  private static Optional<UUID> parseUuid(String value) {
    try {
      return Optional.of(UUID.fromString(value));
    } catch (IllegalArgumentException | NullPointerException e) {
      return Optional.empty();
    }
  }
}
