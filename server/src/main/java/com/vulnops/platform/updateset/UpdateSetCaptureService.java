package com.vulnops.platform.updateset;

import com.vulnops.common.SysIds;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordJsonValues;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.UpdateSetCapture;
import com.vulnops.platform.updateset.CurrentUpdateSetResolver.UpdateSetRef;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Update Set 캡처 (P-07 §3, P-03 §8). 레코드 쓰기와 같은 트랜잭션에서 {@code sys_update_entry}를 upsert하고 {@code
 * sys_update_version}을 쌓는다. 여기서 던진 예외는 레코드 저장까지 롤백한다.
 *
 * <p>캡처 레코드 자체는 엔진 내부 쓰기로 기록한다 (재귀 캡처 없음).
 */
@Component
public class UpdateSetCaptureService implements UpdateSetCapture {

  static final Set<String> NOT_CAPTURED =
      Set.of("sys_update_set", "sys_update_entry", "sys_update_version");

  static final String INSERT_OR_UPDATE = "INSERT_OR_UPDATE";
  static final String DELETE = "DELETE";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final JdbcClient jdbc;
  private final CurrentUpdateSetResolver resolver;

  public UpdateSetCaptureService(JdbcClient jdbc, CurrentUpdateSetResolver resolver) {
    this.jdbc = jdbc;
    this.resolver = resolver;
  }

  @Override
  public UUID newRecordScope(JdbcClient jdbc, RecordContext ctx) {
    if (ctx.userSysId() == null) {
      // 패키지 적용 초기에는 global 스코프가 아직 없을 수 있다
      return jdbc.sql("SELECT sys_id FROM sys_scope WHERE scope = 'global'")
          .query(UUID.class)
          .optional()
          .orElse(null);
    }
    return resolver.currentScope(jdbc, ctx.userSysId());
  }

  @Override
  public void capture(
      RecordContext ctx,
      TableMeta table,
      Operation operation,
      RecordData previous,
      RecordData current) {
    if (ctx.captureMode() == CaptureMode.NONE
        || !table.updateSynch()
        || NOT_CAPTURED.contains(table.name())) {
      return;
    }
    RecordData record = current != null ? current : previous;
    UUID scope = record.get("sys_scope") instanceof UUID s ? s : resolver.globalScope(jdbc);
    UpdateSetRef set = resolver.forWrite(jdbc, ctx, scope);

    String name =
        record.get("sys_update_name") instanceof String n && !n.isEmpty()
            ? n
            : table.name() + "_" + record.sysId();
    String action = operation == Operation.DELETE ? DELETE : INSERT_OR_UPDATE;
    String payload = JSON.writeValueAsString(payload(table, record));
    // 이관 충돌 감지 기준(M4): 이 세트에서 처음 바꾸기 직전의 sys_mod_count. upsert 때는 유지한다
    Integer baseModCount = previous == null ? null : previous.modCount();

    jdbc.sql(
            "INSERT INTO sys_update_entry (sys_id, sys_created_by, sys_updated_by, update_set,"
                + " name, table_name, target_sys_id, action, payload, base_mod_count, sequence)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?,"
                + " nextval('sys_update_entry_sequence_seq'))"
                + " ON CONFLICT (update_set, name) DO UPDATE SET"
                + " table_name = EXCLUDED.table_name, action = EXCLUDED.action,"
                + " payload = EXCLUDED.payload, sequence = EXCLUDED.sequence,"
                + " sys_updated_on = now(), sys_updated_by = EXCLUDED.sys_updated_by,"
                + " sys_mod_count = sys_update_entry.sys_mod_count + 1")
        .param(SysIds.newId())
        .param(ctx.actor())
        .param(ctx.actor())
        .param(set.sysId())
        .param(name)
        .param(table.name())
        .param(record.sysId())
        .param(action)
        .param(payload)
        .param(baseModCount)
        .update();

    jdbc.sql(
            "INSERT INTO sys_update_version (sys_id, sys_created_by, sys_updated_by, name,"
                + " table_name, target_sys_id, action, payload, source)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)")
        .param(SysIds.newId())
        .param(ctx.actor())
        .param(ctx.actor())
        .param(name)
        .param(table.name())
        .param(record.sysId())
        .param(action)
        .param(payload)
        .param(set.sysId())
        .update();
  }

  /**
   * Update Set Commit이 적용한 레코드의 버전 (P-07 §4). 현재 세트에는 캡처하지 않고 출처를 Remote Update Set으로 남긴다. 같은 테넌트
   * 트랜잭션 안에서 호출한다.
   */
  void recordCommittedVersion(
      JdbcClient jdbc,
      RecordContext ctx,
      TableMeta table,
      RecordData record,
      boolean delete,
      UUID remoteUpdateSet) {
    String name =
        record.get("sys_update_name") instanceof String n && !n.isEmpty()
            ? n
            : table.name() + "_" + record.sysId();
    jdbc.sql(
            "INSERT INTO sys_update_version (sys_id, sys_created_by, sys_updated_by, name,"
                + " table_name, target_sys_id, action, payload, remote_update_set)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)")
        .param(SysIds.newId())
        .param(ctx.actor())
        .param(ctx.actor())
        .param(name)
        .param(table.name())
        .param(record.sysId())
        .param(delete ? DELETE : INSERT_OR_UPDATE)
        .param(JSON.writeValueAsString(payload(table, record)))
        .param(remoteUpdateSet)
        .update();
  }

  /** 레코드 전체(표준 컬럼 포함, 딕셔너리 값 형식). 비밀 타입 필드는 넣지 않는다. */
  static Map<String, Object> payload(TableMeta table, RecordData record) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (FieldMeta f : table.allFields()) {
      if (!f.active() || !f.type().hasColumn() || f.type().isSecret() || !record.has(f.element())) {
        continue;
      }
      out.put(f.element(), RecordJsonValues.toJson(f, record.get(f.element())));
    }
    return out;
  }
}
