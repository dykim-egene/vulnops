package com.vulnops.platform.importset;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonRawValue;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.common.SysIds;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.QueryResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.rest.WsAccessService;
import com.vulnops.tenant.TenantJdbc;
import com.vulnops.tenant.TenantKey;
import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 파일 올리기와 조회 (P-14 §7·§8). 사용자에게 정의 테이블의 권한을 주지 않으므로 system 권한으로 읽고, 쓸 수 있는지는 정의의 {@code roles}로,
 * 결과를 볼 수 있는지는 올린 사람인지로 판단한다.
 */
@Service
public class ImportService {

  static final String SET = "sys_import_set";
  static final int MAX_ROWS_PER_PAGE = 100;

  private static final String ADMIN = "admin";
  private static final String SCRIPT_ADMIN = "script_admin";
  static final int SAMPLE_ROWS = 10;
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final TypeReference<Map<String, String>> STRING_MAP = new TypeReference<>() {};
  private static final int MAX_FILE_NAME = 255;
  private static final Pattern API_NAME = Pattern.compile("^[a-z0-9_]+\\.[a-z0-9_]+$");
  private static final Set<String> ROW_STATES = Set.of("pending", "done", "error", "skipped");

  public record Source(
      @JsonProperty("api_name") String apiName, String name, String description, String format) {}

  public record SourceRef(@JsonProperty("api_name") String apiName, String name) {}

  public record ImportSet(
      @JsonProperty("sys_id") UUID sysId,
      String number,
      SourceRef source,
      @JsonProperty("file_name") String fileName,
      @JsonProperty("file_size") Long fileSize,
      String state,
      @JsonProperty("requested_by") UUID requestedBy,
      @JsonProperty("loaded_at") OffsetDateTime loadedAt,
      @JsonProperty("started_at") OffsetDateTime startedAt,
      @JsonProperty("finished_at") OffsetDateTime finishedAt,
      @JsonProperty("total_rows") Integer totalRows,
      Integer inserted,
      Integer updated,
      Integer unchanged,
      Integer skipped,
      Integer errors,
      String error,
      @JsonProperty("pending_rows") Long pendingRows) {}

  /**
   * 예시 파일을 읽은 결과 (매핑 편집, 저장하지 않음)
   *
   * @param columns 첫 행의 컬럼 이름 (파일의 순서)
   * @param rows 앞 {@value #SAMPLE_ROWS}행의 값
   * @param errors 해석 오류가 있는 앞 {@value #SAMPLE_ROWS}행
   */
  public record Sample(
      List<String> columns,
      List<Map<String, String>> rows,
      @JsonProperty("total_rows") int totalRows,
      List<SampleError> errors) {}

  public record SampleError(@JsonProperty("row_number") int rowNumber, String message) {}

  public record Row(
      Integer sequence,
      @JsonProperty("row_number") Integer rowNumber,
      @JsonRawValue String data,
      String state,
      @JsonRawValue String results,
      String error) {}

  public record Rows(long total, List<Row> rows) {}

  private final RecordService records;
  private final ImportParser parser;
  private final ImportRowStore rowStore;
  private final WsAccessService wsAccess;
  private final TenantJdbc tenantJdbc;
  private final ImportProperties limits;
  private final Semaphore uploads;
  private final TranslationService translations;

  public ImportService(
      RecordService records,
      ImportParser parser,
      ImportRowStore rowStore,
      WsAccessService wsAccess,
      TenantJdbc tenantJdbc,
      ImportProperties limits,
      TranslationService translations) {
    this.translations = translations;
    this.records = records;
    this.parser = parser;
    this.rowStore = rowStore;
    this.wsAccess = wsAccess;
    this.tenantJdbc = tenantJdbc;
    this.limits = limits;
    this.uploads = new Semaphore(limits.concurrentUploads());
  }

  /** 이 사용자가 쓸 수 있는 정의 */
  public List<Source> sources(RecordContext ctx) {
    return query(
            ctx.tenant(),
            ImportWriteHook.SOURCE,
            "active=true^ORDERBYname",
            RecordService.MAX_LIMIT,
            0)
        .rows()
        .stream()
        .filter(s -> usable(ctx, s))
        .map(s ->
            new Source(
                (String) s.get("api_name"),
                (String) s.get("name"),
                (String) s.get("description"),
                (String) s.get("format")))
        .toList();
  }

  /**
   * 파일을 해석해 임시 행으로 저장한다. 본문을 받고 해석하는 동안에는 DB 연결을 잡지 않으며, 거부하면 아무것도 저장하지 않는다.
   *
   * @param contentLength 요청이 알린 크기, 모르면 -1
   * @param integration 연계 토큰이면 대상 테이블의 {@code ws_access}를 확인한다
   */
  public ImportSet upload(
      RecordContext ctx,
      String apiName,
      String fileName,
      long contentLength,
      InputStream body,
      boolean integration)
      throws IOException {
    RecordData source = source(ctx, apiName);
    if (integration) {
      requireWsAccess(ctx.tenant(), source.sysId());
    }
    long maxBytes = limits.maxFileMb() * 1024L * 1024;
    if (contentLength > maxBytes) {
      throw ImportErrors.tooLarge(limits.maxFileMb());
    }
    if (!uploads.tryAcquire()) {
      throw new ApiException(
          HttpStatus.TOO_MANY_REQUESTS, "IMPORT_BUSY", Msg.of("server.import.busy"));
    }
    try {
      byte[] content = read(body, (int) maxBytes);
      List<ParsedRow> rows = parser.parse(content, ImportFormat.of(source));
      return store(ctx, source, fileName, content.length, rows);
    } finally {
      uploads.release();
    }
  }

  /** 정의의 형식 설정으로 예시 파일을 읽는다. 매핑 편집(정의를 고칠 수 있는 사람)용이고 아무것도 저장하지 않는다. 비활성 정의도 읽는다. */
  public Sample sample(RecordContext ctx, UUID sourceId, long contentLength, InputStream body)
      throws IOException {
    if (!ctx.hasRole(ADMIN) && !ctx.hasRole(SCRIPT_ADMIN)) {
      throw ImportErrors.sourceNotFound();
    }
    RecordData source =
        records
            .get(
                RecordContext.system(ctx.tenant()),
                ImportWriteHook.SOURCE,
                sourceId,
                DisplayMode.FALSE)
            .orElseThrow(ImportErrors::sourceNotFound);
    long maxBytes = limits.maxFileMb() * 1024L * 1024;
    if (contentLength > maxBytes) {
      throw ImportErrors.tooLarge(limits.maxFileMb());
    }
    if (!uploads.tryAcquire()) {
      throw new ApiException(
          HttpStatus.TOO_MANY_REQUESTS, "IMPORT_BUSY", Msg.of("server.import.busy"));
    }
    try {
      List<ParsedRow> parsed = parser.parse(read(body, (int) maxBytes), ImportFormat.of(source));
      List<String> columns = new ArrayList<>();
      List<Map<String, String>> rows = new ArrayList<>();
      List<SampleError> errors = new ArrayList<>();
      for (ParsedRow row : parsed) {
        if (row.error() != null) {
          if (errors.size() < SAMPLE_ROWS) {
            errors.add(new SampleError(row.number(), translations.message(ctx, row.error())));
          }
          continue;
        }
        if (rows.size() < SAMPLE_ROWS) {
          Map<String, String> values = JSON.readValue(row.json(), STRING_MAP);
          values.keySet().stream().filter(k -> !columns.contains(k)).forEach(columns::add);
          rows.add(values);
        }
      }
      return new Sample(columns, rows, parsed.size(), errors);
    } finally {
      uploads.release();
    }
  }

  public ImportSet get(RecordContext ctx, UUID id) {
    return view(ctx.tenant(), visible(ctx, id));
  }

  /**
   * 행별 결과. 파일의 순서대로.
   *
   * @param state null이면 전체
   */
  public Rows rows(RecordContext ctx, UUID id, String state, int limit, int offset) {
    if (state != null && !ROW_STATES.contains(state)) {
      throw RecordErrors.validation(
          List.of(new FieldError("state", Msg.of("server.field.invalidChoice"))));
    }
    UUID set = visible(ctx, id).sysId();
    QueryResult r =
        query(
            ctx.tenant(),
            ImportRowStore.TABLE,
            "import_set=" + set + (state == null ? "" : "^state=" + state) + "^ORDERBYsequence",
            Math.clamp(limit, 1, MAX_ROWS_PER_PAGE),
            Math.max(0, offset));
    return new Rows(
        r.totalCount(),
        r.rows().stream()
            .map(row ->
                new Row(
                    (Integer) row.get("sequence"),
                    (Integer) row.get("row_number"),
                    (String) row.get("data"),
                    (String) row.get("state"),
                    (String) row.get("results"),
                    (String) row.get("error")))
            .toList());
  }

  /**
   * 실행·취소·미리 실행 권한: 볼 수 있는 가져오기이고 지금도 정의의 Role이 있어야 한다. 연계 토큰이면 대상 테이블의 {@code ws_access}도 본다.
   *
   * @return 가져오기 정의
   */
  RecordData allowed(RecordContext ctx, UUID id, boolean integration) {
    RecordData set = visible(ctx, id);
    RecordData source =
        records
            .get(
                RecordContext.system(ctx.tenant()),
                ImportWriteHook.SOURCE,
                (UUID) set.get("source"),
                DisplayMode.FALSE)
            .filter(s -> Boolean.TRUE.equals(s.get("active")) && usable(ctx, s))
            .orElseThrow(ImportErrors::sourceNotFound);
    if (integration) {
      requireWsAccess(ctx.tenant(), source.sysId());
    }
    return source;
  }

  // ---------------------------------------------------------------- 내부

  private byte[] read(InputStream in, int maxBytes) throws IOException {
    long deadline = System.nanoTime() + limits.uploadTimeout().toNanos();
    byte[] buffer = new byte[64 * 1024];
    int size = 0;
    for (int n = in.read(buffer, 0, buffer.length);
        n >= 0;
        n = in.read(buffer, size, buffer.length - size)) {
      size += n;
      if (size > maxBytes) {
        throw ImportErrors.tooLarge(limits.maxFileMb());
      }
      if (System.nanoTime() > deadline) {
        throw new ApiException(
            HttpStatus.REQUEST_TIMEOUT,
            "IMPORT_UPLOAD_TIMEOUT",
            Msg.of("server.import.uploadTimeout"));
      }
      if (size == buffer.length) {
        buffer = Arrays.copyOf(buffer, (int) Math.min(buffer.length * 2L, maxBytes + 1L));
      }
    }
    return Arrays.copyOf(buffer, size);
  }

  private ImportSet store(
      RecordContext ctx, RecordData source, String fileName, int size, List<ParsedRow> rows) {
    UUID id = SysIds.newId();
    RecordData saved =
        tenantJdbc.inTenant(
            ctx.tenant(),
            jdbc -> {
              rowStore.insert(id, ctx.actor(), rows);
              Map<String, Object> set = new HashMap<>();
              set.put("sys_id", id.toString());
              set.put("source", source.sysId());
              set.put("file_name", fileName(fileName));
              set.put("file_size", size);
              set.put("state", "loaded");
              set.put("requested_by", ctx.userSysId());
              set.put("loaded_at", OffsetDateTime.now(ZoneOffset.UTC));
              set.put("total_rows", rows.size());
              set.put("error_count", rows.stream().filter(r -> r.error() != null).count());
              // 번호의 카운터 행은 커밋까지 잠기므로 가장 나중에 만든다
              return records.insert(ctx.elevated(), SET, set);
            });
    return view(ctx.tenant(), saved);
  }

  /** 경로와 제어 문자를 뺀 이름 */
  static String fileName(String raw) {
    if (raw == null) {
      return null;
    }
    String name = raw.replaceAll("[\\p{Cc}\\p{Cs}]", "");
    name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).strip();
    if (name.isEmpty()) {
      return null;
    }
    return name.length() <= MAX_FILE_NAME ? name : name.substring(0, MAX_FILE_NAME);
  }

  RecordData source(RecordContext ctx, String apiName) {
    // 형식 검사가 먼저다: 아래에서 값을 encoded query에 넣는다
    if (!API_NAME.matcher(apiName).matches()) {
      throw ImportErrors.sourceNotFound();
    }
    return query(ctx.tenant(), ImportWriteHook.SOURCE, "active=true^api_name=" + apiName, 1, 0)
        .rows()
        .stream()
        .findFirst()
        .filter(s -> usable(ctx, s))
        .orElseThrow(ImportErrors::sourceNotFound);
  }

  /** 정의의 roles 중 하나가 있거나 admin. roles를 비우면 admin만 */
  private static boolean usable(RecordContext ctx, RecordData source) {
    if (ctx.hasRole(ADMIN)) {
      return true;
    }
    return source.get("roles") instanceof String roles
        && Arrays.stream(roles.split(","))
            .map(String::strip)
            .filter(r -> !r.isEmpty())
            .anyMatch(ctx::hasRole);
  }

  private void requireWsAccess(TenantKey tenant, UUID source) {
    boolean denied =
        query(
                tenant,
                ImportWriteHook.MAP,
                "active=true^source=" + source,
                RecordService.MAX_LIMIT,
                0)
            .rows()
            .stream()
            .anyMatch(m -> !wsAccess.allowed(tenant, (String) m.get("target_table")));
    if (denied) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "WS_ACCESS_DENIED", Msg.of("server.import.wsAccess"));
    }
  }

  RecordData visible(RecordContext ctx, UUID id) {
    return records
        .get(RecordContext.system(ctx.tenant()), SET, id, DisplayMode.FALSE)
        .filter(s ->
            ctx.hasRole(ADMIN)
                || (ctx.userSysId() != null && ctx.userSysId().equals(s.get("requested_by"))))
        .orElseThrow(ImportErrors::setNotFound);
  }

  private ImportSet view(TenantKey tenant, RecordData s) {
    SourceRef source =
        query(tenant, ImportWriteHook.SOURCE, "sys_id=" + s.get("source"), 1, 0).rows().stream()
            .findFirst()
            .map(r -> new SourceRef((String) r.get("api_name"), (String) r.get("name")))
            .orElse(null);
    return new ImportSet(
        s.sysId(),
        (String) s.get("number"),
        source,
        (String) s.get("file_name"),
        (Long) s.get("file_size"),
        (String) s.get("state"),
        (UUID) s.get("requested_by"),
        (OffsetDateTime) s.get("loaded_at"),
        (OffsetDateTime) s.get("started_at"),
        (OffsetDateTime) s.get("finished_at"),
        (Integer) s.get("total_rows"),
        (Integer) s.get("inserted_count"),
        (Integer) s.get("updated_count"),
        (Integer) s.get("unchanged_count"),
        (Integer) s.get("skipped_count"),
        (Integer) s.get("error_count"),
        (String) s.get("error"),
        query(tenant, ImportRowStore.TABLE, "import_set=" + s.sysId() + "^state=pending", 1, 0)
            .totalCount());
  }

  private QueryResult query(TenantKey tenant, String table, String query, int limit, int offset) {
    return records.query(
        RecordContext.system(tenant),
        table,
        EncodedQuery.parse(query),
        limit,
        offset,
        DisplayMode.FALSE);
  }
}
