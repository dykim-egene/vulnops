package com.vulnops.platform.importset;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.DryRun;
import com.vulnops.common.Msg;
import com.vulnops.common.QuietWrites;
import com.vulnops.platform.importset.ImportRowStore.PendingRow;
import com.vulnops.platform.importset.ImportService.ImportSet;
import com.vulnops.platform.importset.ImportSets.Locked;
import com.vulnops.platform.importset.TransformEngine.MapResult;
import com.vulnops.platform.importset.TransformEngine.RowResult;
import com.vulnops.platform.job.JobFailedException;
import com.vulnops.platform.job.JobQueue;
import com.vulnops.platform.job.JobRequest;
import com.vulnops.platform.job.JobUserResolver;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.tenant.TenantJdbc;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 실행·취소·미리 실행 (P-14 §5.3·§5.4) */
@Service
public class ImportRunService {

  /** 묶음 하나의 행 수. 자동 번호 카운터를 잠그는 시간이 2초 안이 되게 정했다 (P-14 결정 로그) */
  static final int BATCH_ROWS = 50;

  static final int PREVIEW_ROWS = 100;
  static final Duration PREVIEW_LIMIT = Duration.ofSeconds(30);

  private static final Set<String> RUNNABLE = Set.of(ImportSets.LOADED, ImportSets.CANCELLED);
  private static final Set<String> RERUNNABLE =
      Set.of(ImportSets.WITH_ERRORS, ImportSets.FAILED, ImportSets.CANCELLED);
  private static final Set<String> ACTIVE = Set.of(ImportSets.QUEUED, ImportSets.RUNNING);

  /**
   * 미리 실행한 행 하나
   *
   * @param maps 맵마다 할 일과 바뀌는 필드. 오류이거나 건너뛴 행은 비어 있다
   */
  public record PreviewRow(
      int sequence,
      @JsonProperty("row_number") int rowNumber,
      String state,
      String error,
      List<MapResult> maps) {}

  /**
   * @param timedOut 제한 시간에 걸려 앞의 행만 실행했다
   * @param effects 보내지 않은 외부 호출·메일·작업
   */
  public record Preview(
      List<PreviewRow> rows,
      @JsonProperty("timed_out") boolean timedOut,
      List<DryRun.Effect> effects) {}

  private final ImportService imports;
  private final ImportSets sets;
  private final ImportRowStore rowStore;
  private final TransformMaps maps;
  private final TransformEngine engine;
  private final ImportBatchJob batches;
  private final JobQueue queue;
  private final RecordService records;
  private final TenantJdbc tenantJdbc;
  private final JobUserResolver users;

  public ImportRunService(
      ImportService imports,
      ImportSets sets,
      ImportRowStore rowStore,
      TransformMaps maps,
      TransformEngine engine,
      ImportBatchJob batches,
      JobQueue queue,
      RecordService records,
      TenantJdbc tenantJdbc,
      JobUserResolver users) {
    this.imports = imports;
    this.sets = sets;
    this.rowStore = rowStore;
    this.maps = maps;
    this.engine = engine;
    this.batches = batches;
    this.queue = queue;
    this.records = records;
    this.tenantJdbc = tenantJdbc;
    this.users = users;
  }

  /**
   * 실행을 등록한다. 묶음 작업을 한 번에 모두 넣고, 같은 테넌트의 다른 가져오기가 끝나면 차례로 실행된다. 묶음은 올린 사람의 권한으로 실행한다.
   *
   * @param onlyErrors 변환 오류였던 행만 다시 실행한다
   */
  public ImportSet run(RecordContext ctx, UUID id, boolean onlyErrors, boolean integration) {
    RecordData source = imports.allowed(ctx, id, integration);
    TransformPlan plan = maps.load(ctx.tenant(), source);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          Locked set = sets.lock(ctx, id).orElseThrow(ImportErrors::setNotFound);
          if (!(onlyErrors ? RERUNNABLE : RUNNABLE).contains(set.state())) {
            throw invalidState(set.state());
          }
          Map<String, Object> values = new LinkedHashMap<>();
          if (onlyErrors) {
            int reset = rowStore.resetErrors(id);
            values.put("error_count", (Integer) set.record().get("error_count") - reset);
          }
          List<Integer> pending = rowStore.pendingSequences(id);
          OffsetDateTime startedAt = ImportSets.now();
          values.put("started_at", startedAt);
          values.put("finished_at", null);
          values.put("error", null);
          values.put("state", ImportSets.QUEUED);
          sets.update(ctx, id, values);
          if (pending.isEmpty()) {
            batches.finish(
                ctx,
                sets.lock(ctx, id).orElseThrow(),
                (Integer) values.getOrDefault("error_count", set.record().get("error_count")) > 0
                    ? ImportSets.WITH_ERRORS
                    : ImportSets.COMPLETED,
                null);
            return null;
          }
          String number = (String) set.record().get("number");
          RecordContext runAs = uploader(ctx, set.record());
          for (int i = 0; i < pending.size(); i += BATCH_ROWS) {
            List<Integer> chunk = pending.subList(i, Math.min(i + BATCH_ROWS, pending.size()));
            boolean last = i + BATCH_ROWS >= pending.size();
            queue.enqueue(
                runAs,
                new JobRequest(
                    ImportBatchJob.TYPE,
                    "Import " + number + " rows " + chunk.getFirst() + "-" + chunk.getLast(),
                    ImportBatchJob.payload(
                        new ImportBatchJob.Payload(
                            id, startedAt, chunk.getFirst(), chunk.getLast(), last)),
                    null,
                    JobRequest.DEFAULT_PRIORITY,
                    ImportBatchJob.GROUP));
          }
          return null;
        });
    return imports.get(ctx, id);
  }

  /** 올리면서 실행할 때 먼저 확인한다: 실행할 수 없는 정의면 아무것도 저장하지 않는다 */
  public void checkRunnable(RecordContext ctx, String apiName) {
    maps.load(ctx.tenant(), imports.source(ctx, apiName));
  }

  /** 남은 묶음을 실행하지 않는다. 이미 저장한 묶음은 되돌리지 않는다. 정의를 끄거나 Role이 바뀌어도 볼 수 있는 가져오기는 취소할 수 있다 */
  public ImportSet cancel(RecordContext ctx, UUID id) {
    imports.visible(ctx, id);
    tenantJdbc.inTenant(
        ctx.tenant(),
        jdbc -> {
          Locked set = sets.lock(ctx, id).orElseThrow(ImportErrors::setNotFound);
          if (!ACTIVE.contains(set.state())) {
            throw invalidState(set.state());
          }
          batches.finish(ctx, set, ImportSets.CANCELLED, null);
          return null;
        });
    return imports.get(ctx, id);
  }

  /**
   * 실제와 같은 코드로 실행하고 항상 롤백한다. 레코드·번호·작업·이벤트·감사가 남지 않고, 외부 호출은 막는다.
   *
   * @param sequences 실행할 행의 순번. 비어 있으면 앞에서부터 {@value #PREVIEW_ROWS}행
   */
  public Preview preview(RecordContext ctx, UUID id, List<Integer> sequences, boolean integration) {
    RecordData source = imports.allowed(ctx, id, integration);
    RecordData set =
        records
            .get(RecordContext.system(ctx.tenant()), ImportService.SET, id, DisplayMode.FALSE)
            .orElseThrow(ImportErrors::setNotFound);
    if (ACTIVE.contains(set.get("state"))) {
      throw invalidState((String) set.get("state"));
    }
    TransformPlan plan = maps.load(ctx.tenant(), source);
    RecordContext runAs = uploader(ctx, set);
    List<Integer> chosen =
        sequences == null ? List.of() : sequences.stream().distinct().limit(PREVIEW_ROWS).toList();
    List<DryRun.Effect> effects = new ArrayList<>();
    long deadline = System.nanoTime() + PREVIEW_LIMIT.toNanos();
    boolean[] timedOut = {false};
    List<PreviewRow> rows =
        tenantJdbc.inRolledBackTransaction(
            ctx.tenant(),
            jdbc -> {
              jdbc.sql("SET LOCAL statement_timeout = " + PREVIEW_LIMIT.toMillis()).update();
              List<PreviewRow> out = new ArrayList<>();
              for (PendingRow row : rowStore.rows(id, chosen, PREVIEW_ROWS)) {
                if (System.nanoTime() > deadline) {
                  timedOut[0] = true;
                  break;
                }
                if (row.parseError()) {
                  out.add(
                      new PreviewRow(
                          row.sequence(),
                          row.rowNumber(),
                          TransformEngine.ERROR,
                          row.error(),
                          List.of()));
                  continue;
                }
                RowResult r =
                    DryRun.runBlockingOutbound(
                        effects,
                        () -> QuietWrites.run(() -> engine.process(runAs, plan, row.data(), true)));
                out.add(
                    new PreviewRow(
                        row.sequence(), row.rowNumber(), r.state(), r.error(), r.maps()));
              }
              return out;
            });
    return new Preview(rows, timedOut[0], List.copyOf(effects));
  }

  /** 저장은 올린 사람의 권한으로 한다 (§7.1). 관리자가 남의 가져오기를 실행해도 권한이 넓어지지 않는다 */
  private RecordContext uploader(RecordContext ctx, RecordData set) {
    UUID by = (UUID) set.get("requested_by");
    if (by == null || by.equals(ctx.userSysId())) {
      return ctx;
    }
    try {
      return users.byId(ctx.tenant(), by);
    } catch (JobFailedException e) {
      throw new ApiException(
          HttpStatus.CONFLICT,
          "IMPORT_UPLOADER_INACTIVE",
          Msg.of("server.import.uploaderInactive"));
    }
  }

  private static ApiException invalidState(String state) {
    return new ApiException(
        HttpStatus.CONFLICT, "IMPORT_INVALID_STATE", Msg.of("server.import.invalidState", state));
  }
}
