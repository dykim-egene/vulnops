package com.vulnops.platform.importset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.common.QuietWrites;
import com.vulnops.platform.event.EventService;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.importset.ImportRowStore.PendingRow;
import com.vulnops.platform.importset.ImportSets.Locked;
import com.vulnops.platform.importset.TransformEngine.MapResult;
import com.vulnops.platform.importset.TransformEngine.RowResult;
import com.vulnops.platform.job.Job;
import com.vulnops.platform.job.JobHandler;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 가져오기 묶음 하나 (P-14 §5.3). 묶음의 저장·행 상태·작업 완료를 한 트랜잭션으로 커밋하므로 서버가 꺼져도 중복 없이 이어서 실행된다. 같은 테넌트의 가져오기는
 * {@link #GROUP}으로 차례로 실행한다. 마지막 묶음이 완료 상태를 정하고 이벤트를 일으킨다.
 */
@Component
class ImportBatchJob implements JobHandler {

  static final String TYPE = "import.batch";
  static final String GROUP = "import";
  static final String EVENT = "import.completed";

  /** 작업 제한 시간보다 먼저 멈추고 남은 행은 처리하지 않은 행으로 남긴다 */
  private static final Duration TIMEOUT = Duration.ofMinutes(10);

  private static final Duration SOFT_LIMIT = Duration.ofMinutes(8);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * @param startedAt 묶음을 만든 실행의 표시
   * @param last 마지막 묶음이면 완료 상태를 정한다
   */
  record Payload(UUID set, OffsetDateTime startedAt, int from, int to, boolean last) {}

  private final ImportSets sets;
  private final ImportRowStore rowStore;
  private final TransformMaps maps;
  private final TransformEngine engine;
  private final RecordService records;
  private final EventService events;
  private final TranslationService translations;
  private final TenantJdbc tenantJdbc;

  ImportBatchJob(
      ImportSets sets,
      ImportRowStore rowStore,
      TransformMaps maps,
      TransformEngine engine,
      RecordService records,
      EventService events,
      TranslationService translations,
      TenantJdbc tenantJdbc) {
    this.sets = sets;
    this.rowStore = rowStore;
    this.maps = maps;
    this.engine = engine;
    this.records = records;
    this.events = events;
    this.translations = translations;
    this.tenantJdbc = tenantJdbc;
  }

  @Override
  public String type() {
    return TYPE;
  }

  @Override
  public Mode mode() {
    return Mode.TRANSACTIONAL;
  }

  @Override
  public Duration timeout() {
    return TIMEOUT;
  }

  static String payload(Payload p) {
    return JSON.writeValueAsString(p);
  }

  @Override
  public void run(RecordContext ctx, Job job) {
    Payload p = JSON.readValue(job.payload(), Payload.class);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          sets.lock(ctx, p.set()).filter(s -> isCurrent(s, p)).ifPresent(s -> process(ctx, s, p));
          return null;
        });
  }

  /** 취소했거나 다시 실행해서 이 묶음을 만든 실행이 아니면 아무것도 하지 않는다 */
  private static boolean isCurrent(Locked s, Payload p) {
    return (ImportSets.QUEUED.equals(s.state()) || ImportSets.RUNNING.equals(s.state()))
        && s.startedAt() != null
        && s.startedAt().isEqual(p.startedAt());
  }

  private void process(RecordContext ctx, Locked set, Payload p) {
    if (ImportSets.QUEUED.equals(set.state())) {
      sets.update(ctx, set.sysId(), Map.of("state", ImportSets.RUNNING));
    }
    RecordData source =
        records
            .get(
                RecordContext.system(ctx.tenant()),
                ImportWriteHook.SOURCE,
                (UUID) set.record().get("source"),
                DisplayMode.FALSE)
            .orElse(null);
    TransformPlan plan;
    try {
      if (source == null) {
        throw TransformMaps.invalid(Msg.of("server.import.sourceNotFound"));
      }
      plan = maps.load(ctx.tenant(), source);
    } catch (ApiException e) {
      finish(ctx, set, ImportSets.FAILED, translations.message(ctx, e.msg()));
      return;
    }
    long deadline = System.nanoTime() + SOFT_LIMIT.toNanos();
    Map<String, Integer> counts = new HashMap<>();
    List<ImportRowStore.Result> results = new ArrayList<>();
    for (PendingRow row : rowStore.pending(set.sysId(), p.from(), p.to())) {
      if (System.nanoTime() > deadline) {
        break;
      }
      RowResult r = QuietWrites.run(() -> engine.process(ctx, plan, row.data(), false));
      results.add(
          new ImportRowStore.Result(
              row.sysId(), r.state(), JSON.writeValueAsString(r.maps()), r.error()));
      count(counts, r);
    }
    rowStore.saveResults(ctx.actor(), results);
    sets.add(ctx, set, counts);
    if (p.last()) {
      complete(ctx, set.sysId());
    }
  }

  private static void count(Map<String, Integer> counts, RowResult r) {
    switch (r.state()) {
      case TransformEngine.ERROR -> counts.merge("error_count", 1, Integer::sum);
      case TransformEngine.SKIPPED -> counts.merge("skipped_count", 1, Integer::sum);
      default -> {
        for (MapResult m : r.maps()) {
          String field =
              switch (m.action()) {
                case "insert" -> "inserted_count";
                case "update" -> "updated_count";
                case "unchanged" -> "unchanged_count";
                default -> null;
              };
          if (field != null) {
            counts.merge(field, 1, Integer::sum);
          }
        }
      }
    }
  }

  /** 마지막 묶음: 앞 묶음이 모두 끝난 뒤에 실행된다 (같은 group_key). 처리하지 못한 행이 남았으면 실패다 */
  private void complete(RecordContext ctx, UUID id) {
    Locked set = sets.lock(ctx, id).orElseThrow();
    long left = rowStore.count(id, "pending");
    if (left > 0) {
      finish(
          ctx,
          set,
          ImportSets.FAILED,
          translations.message(ctx, Msg.of("server.import.notProcessed", left)));
      return;
    }
    int errors = (Integer) set.record().get("error_count");
    finish(ctx, set, errors > 0 ? ImportSets.WITH_ERRORS : ImportSets.COMPLETED, null);
  }

  void finish(RecordContext ctx, Locked set, String state, String error) {
    Map<String, Object> values = new LinkedHashMap<>();
    values.put("state", state);
    values.put("finished_at", ImportSets.now());
    values.put(
        "error", error == null ? null : error.length() > 1000 ? error.substring(0, 1000) : error);
    sets.update(ctx, set.sysId(), values);
    Integer errors = (Integer) set.record().get("error_count");
    events.fire(
        ctx,
        EVENT,
        records.table(RecordContext.system(ctx.tenant()), ImportService.SET),
        set.sysId(),
        state,
        String.valueOf(errors == null ? 0 : errors));
  }

  /** 마지막 묶음이 끝나지 못한 가져오기 (마지막 묶음이 실패했거나 서버가 꺼져 작업이 정리됐다): 남은 묶음 작업이 없는데 실행 중이면 실패로 둔다. */
  @Override
  public void reconcile(JdbcClient jdbc) {
    jdbc.sql(
            """
            UPDATE "sys_import_set" s
               SET "state" = 'failed', "finished_at" = now(), "error" = :error,
                   "sys_updated_on" = now(), "sys_mod_count" = s."sys_mod_count" + 1
             WHERE s."state" IN ('queued', 'running')
               AND NOT EXISTS (SELECT 1 FROM "sys_job" j
                                WHERE j."type" = :type AND j."state" IN ('ready', 'running')
                                  AND j."payload" ->> 'set' = s."sys_id"::text)
            """)
        .param("error", Msg.of("server.import.stopped").english())
        .param("type", TYPE)
        .update();
  }
}
