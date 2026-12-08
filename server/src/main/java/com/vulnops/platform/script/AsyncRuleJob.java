package com.vulnops.platform.script;

import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordJsonValues;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.ValueConverter;
import com.vulnops.platform.script.ScriptCache.BusinessRule;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * async Business Rule (P-12 §A.4). 저장 트랜잭션에서 등록하고 커밋 후 실행한다. 스크립트 안의 저장은 호출마다 커밋되므로 자동 재시도하지 않는다.
 */
@Component
public class AsyncRuleJob implements JobHandler {

  static final String TYPE = "business_rule";
  static final String WHEN = "async";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ScriptCache cache;
  private final ScriptRunner runner;
  private final ScriptProperties config;
  private final DictionaryService dictionary;
  private final ObjectProvider<RecordService> records;
  private final JobQueue queue;

  public AsyncRuleJob(
      ScriptCache cache,
      ScriptRunner runner,
      ScriptProperties config,
      DictionaryService dictionary,
      ObjectProvider<RecordService> records,
      JobQueue queue) {
    this.cache = cache;
    this.runner = runner;
    this.config = config;
    this.dictionary = dictionary;
    this.records = records;
    this.queue = queue;
  }

  /**
   * @param previous update·delete의 변경 전 (insert는 null)
   */
  void enqueue(
      RecordContext ctx,
      TableMeta table,
      BusinessRule br,
      String action,
      UUID sysId,
      RecordData previous) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("rule", br.sysId().toString());
    payload.put("table", table.name());
    payload.put("sys_id", sysId.toString());
    payload.put("action", action);
    if (previous != null) {
      payload.put("previous", snapshot(table, previous));
    }
    queue.enqueue(ctx, JobRequest.now(TYPE, br.name(), JSON.writeValueAsString(payload)));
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
    JsonNode payload = JSON.readTree(job.payload());
    TableMeta table = dictionary.table(ctx.tenant(), payload.path("table").asString()).orElse(null);
    if (table == null) {
      return; // 그 사이 테이블이 삭제됐다
    }
    BusinessRule br =
        rule(ctx, table, UUID.fromString(payload.path("rule").asString())).orElse(null);
    if (br == null) {
      return; // 꺼졌거나 삭제됐거나 더 이상 async가 아니다
    }
    String action = payload.path("action").asString();
    RecordData previous = restore(table, payload.get("previous"));
    RecordData current = null;
    if (!"delete".equals(action)) {
      // 동기 BR의 current와 같이 ACL로 거르지 않은 전체 값. 스크립트의 저장은 실행 사용자 권한으로 한다
      UUID sysId = UUID.fromString(payload.path("sys_id").asString());
      current =
          records
              .getObject()
              .get(RecordContext.system(ctx.tenant()), table.name(), sysId, DisplayMode.ALL)
              .orElse(null);
      if (current == null) {
        return; // 그 사이 레코드가 삭제됐다
      }
    }
    runner.runAsyncRule(ctx, br, table, action, previous, current);
  }

  private Optional<BusinessRule> rule(RecordContext ctx, TableMeta table, UUID id) {
    return table.hierarchy().stream()
        .flatMap(t -> cache.rules(ctx.tenant(), t).stream())
        .filter(r -> r.sysId().equals(id) && WHEN.equals(r.when()))
        .findFirst();
  }

  private static Map<String, Object> snapshot(TableMeta table, RecordData record) {
    Map<String, Object> out = new LinkedHashMap<>();
    record
        .values()
        .forEach((element, value) -> {
          FieldMeta f = table.field(element).orElse(null);
          if (f != null && f.type().hasColumn() && !f.type().isSecret() && value != null) {
            out.put(element, RecordJsonValues.toJson(f, value));
          }
        });
    return out;
  }

  /** 저장 뒤에 없어지거나 타입이 바뀐 필드는 건너뛴다. */
  private static RecordData restore(TableMeta table, JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    RecordData out = new RecordData(table.name(), Map.of());
    node.properties()
        .forEach(e -> {
          FieldMeta f = table.field(e.getKey()).orElse(null);
          if (f != null && f.type().hasColumn()) {
            JsonNode v = e.getValue();
            try {
              out.put(
                  f.element(),
                  ValueConverter.convert(f, v.isContainer() ? v.toString() : v.asString()));
            } catch (ValueConverter.ConversionException ignored) {
              // 타입이 바뀐 필드
            }
          }
        });
    return out;
  }
}
