package com.vulnops.platform.event;

import com.vulnops.common.SysIds;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordContext.CaptureMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.record.query.Operator;
import com.vulnops.platform.script.api.ScriptApiException;
import com.vulnops.tenant.TenantJdbc;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 이벤트 발생 ({@code gs.eventQueue}, P-12 §A.7). 발생 기록과 처리 작업을 현재 트랜잭션에 함께 넣는다. 등록부에 있는 이름만 발생시킬 수 있다.
 */
@Service
public class EventService {

  static final String TABLE = "sysevent";
  static final String REGISTER = "sysevent_register";
  static final int MAX_PARM = 4000;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RecordService records;
  private final JobQueue queue;
  private final TenantJdbc tenantJdbc;

  public EventService(RecordService records, JobQueue queue, TenantJdbc tenantJdbc) {
    this.records = records;
    this.queue = queue;
    this.tenantJdbc = tenantJdbc;
  }

  /**
   * @param table 대상 레코드의 테이블 (레코드 없이 발생하면 null)
   */
  public void fire(
      RecordContext ctx, String name, TableMeta table, UUID document, String parm1, String parm2) {
    checkParm("parm1", parm1);
    checkParm("parm2", parm2);
    RecordData registered = registered(ctx, name);
    if (registered == null) {
      throw new ScriptApiException("Event is not registered: " + name);
    }
    if (registered.get("table_name") instanceof String expected
        && !expected.isBlank()
        && (table == null || !table.hierarchy().contains(expected))) {
      throw new ScriptApiException("Event " + name + " needs a record of table " + expected);
    }
    if (ctx.packageApply() || ctx.captureMode() == CaptureMode.NONE) {
      return; // 이관은 업무 자동화를 일으키지 않는다 (async BR과 같음)
    }
    UUID id = SysIds.newId();
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          // 깊이 제한에 걸리면 기록도 남기지 않는다 (이유는 JobQueue가 syslog에 남긴다)
          if (queue.enqueue(
              ctx,
              JobRequest.now(
                  EventDispatchJob.TYPE,
                  name,
                  JSON.writeValueAsString(Map.of("event", id.toString()))))) {
            jdbc.sql(
                    """
                    INSERT INTO "sysevent" ("sys_id", "sys_created_by", "sys_updated_by", "name",
                           "table_name", "document", "parm1", "parm2", "user")
                    VALUES (:id, :actor, :actor, :name, :table, :document, :parm1, :parm2, :user)
                    """)
                .param("id", id)
                .param("actor", ctx.actor())
                .param("name", name)
                .param("table", table == null ? null : table.name(), Types.VARCHAR)
                .param("document", document, Types.OTHER)
                .param("parm1", parm1, Types.VARCHAR)
                .param("parm2", parm2, Types.VARCHAR)
                .param("user", ctx.userSysId(), Types.OTHER)
                .update();
          }
          return null;
        });
  }

  private RecordData registered(RecordContext ctx, String name) {
    // 이름은 스크립트가 준 값이므로 쿼리 문자열로 조립하지 않는다
    EncodedQuery query =
        new EncodedQuery(
            List.of(
                new EncodedQuery.Group(
                    List.of(
                        new EncodedQuery.Clause(
                            List.of(new EncodedQuery.Condition("name", Operator.EQ, name)))))),
            List.of());
    List<RecordData> rows =
        records
            .query(RecordContext.system(ctx.tenant()), REGISTER, query, 1, 0, DisplayMode.FALSE)
            .rows();
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private static void checkParm(String name, String value) {
    if (value != null && value.length() > MAX_PARM) {
      throw new ScriptApiException(
          "eventQueue: " + name + " must be " + MAX_PARM + " characters or fewer");
    }
  }
}
