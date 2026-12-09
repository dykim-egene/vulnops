package com.vulnops.platform.event;

import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.script.ScriptConditions;
import com.vulnops.platform.script.ScriptProperties;
import com.vulnops.platform.script.ScriptRunner;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스크립트 액션 하나 (P-12 §A.7). 실행 규칙은 async BR과 같다: 이벤트를 발생시킨 사용자 권한, 자동 재시도 없음. 조건은 실행할 때의 레코드로 검사하며,
 * 레코드가 없으면 조건이나 테이블이 있는 액션은 실행하지 않는다.
 */
@Component
public class ScriptActionJob implements JobHandler {

  static final String TYPE = "script_action";
  static final String TABLE = "sysevent_script_action";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final RecordService records;
  private final DictionaryService dictionary;
  private final ScriptConditions conditions;
  private final ScriptRunner runner;
  private final ScriptProperties config;

  public ScriptActionJob(
      RecordService records,
      DictionaryService dictionary,
      ScriptConditions conditions,
      ScriptRunner runner,
      ScriptProperties config) {
    this.records = records;
    this.dictionary = dictionary;
    this.conditions = conditions;
    this.runner = runner;
    this.config = config;
  }

  @Override
  public String type() {
    return TYPE;
  }

  @Override
  public Mode mode() {
    return Mode.EXTERNAL;
  }

  @Override
  public Duration timeout() {
    return config.asyncTimeout();
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    RecordContext system = RecordContext.system(ctx.tenant());
    JsonNode payload = JSON.readTree(job.payload());
    RecordData event = load(system, EventService.TABLE, payload.path("event").asString());
    RecordData action = load(system, TABLE, payload.path("action").asString());
    if (event == null || action == null || !Boolean.TRUE.equals(action.get("active"))) {
      return;
    }
    String tableName = (String) event.get("table_name");
    UUID document = (UUID) event.get("document");
    TableMeta table =
        tableName == null ? null : dictionary.table(ctx.tenant(), tableName).orElse(null);
    RecordData current =
        table == null || document == null
            ? null
            : records.get(system, table.name(), document, DisplayMode.ALL).orElse(null);
    if (!applies(ctx, action, table, current)) {
      return;
    }
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("name", event.get("name"));
    info.put("table", tableName);
    info.put("document", document == null ? null : document.toString());
    info.put("parm1", event.get("parm1"));
    info.put("parm2", event.get("parm2"));
    runner.runScriptAction(
        ctx,
        action.sysId(),
        action.modCount(),
        (String) action.get("name"),
        (UUID) action.get("sys_scope"),
        (String) action.get("script"),
        JSON.writeValueAsString(info),
        table,
        current);
  }

  private boolean applies(
      RecordContext ctx, RecordData action, TableMeta table, RecordData current) {
    String required = (String) action.get("table_name");
    if (required != null
        && !required.isBlank()
        && (table == null || !table.hierarchy().contains(required))) {
      return false;
    }
    String condition = (String) action.get("condition");
    if (condition == null || condition.isBlank()) {
      return true;
    }
    return current != null
        && conditions.matches(
            ctx, table, condition, current, "Script action " + action.get("name"));
  }

  private RecordData load(RecordContext system, String table, String id) {
    return records.get(system, table, UUID.fromString(id), DisplayMode.FALSE).orElse(null);
  }
}
