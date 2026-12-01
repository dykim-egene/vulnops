package com.vulnops.platform.rest;

import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.QueryResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Table API (P-10 §2, P-03 §7). 모든 요청은 {@link RecordService}를 거친다 — 이 컨트롤러는 HTTP 변환만 한다.
 *
 * <p>테넌트는 JWT로만 정해진다 ({@link RecordContext#currentUser()}).
 */
@RestController
@RequestMapping("/api/v1/table/{table}")
public class TableApiController {

  private static final Pattern IF_MATCH = Pattern.compile("^(?:W/)?\"?(\\d{1,9})\"?$");

  private final RecordService records;

  public TableApiController(RecordService records) {
    this.records = records;
  }

  @GetMapping
  ResponseEntity<Map<String, Object>> list(
      @PathVariable String table,
      @RequestParam(required = false) String query,
      @RequestParam(required = false) String fields,
      @RequestParam(required = false) Integer limit,
      @RequestParam(required = false) Integer offset,
      @RequestParam(name = "display_value", required = false) String displayValue,
      @RequestParam(name = "exclude_reference_link", defaultValue = "false")
          boolean excludeReferenceLink) {
    RecordContext ctx = RecordContext.currentUser();
    TableMeta meta = records.table(ctx, table);
    List<String> fieldList = fields(meta, fields);
    DisplayMode mode = DisplayMode.parse(displayValue);
    int l = limit == null ? RecordService.DEFAULT_LIMIT : Math.min(limit, RecordService.MAX_LIMIT);
    int o = offset == null ? 0 : offset;
    QueryResult result = records.query(ctx, table, EncodedQuery.parse(query), l, o, mode);

    List<Map<String, Object>> rows = new ArrayList<>();
    for (RecordData r : result.rows()) {
      rows.add(RecordJsonMapper.toJson(meta, r, fieldList, mode, excludeReferenceLink));
    }
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Total-Count", String.valueOf(result.totalCount()));
    if (result.removedBySecurity() > 0) {
      headers.set("X-Rows-Removed-By-Security", String.valueOf(result.removedBySecurity()));
    }
    List<String> links = new ArrayList<>();
    if (o + l < result.totalCount()) {
      links.add(link(o + l, l, "next"));
    }
    if (o > 0) {
      links.add(link(Math.max(0, o - l), l, "prev"));
    }
    if (!links.isEmpty()) {
      headers.set(HttpHeaders.LINK, String.join(", ", links));
    }
    return ResponseEntity.ok().headers(headers).body(Map.of("result", rows));
  }

  @GetMapping("/{sysId}")
  ResponseEntity<Map<String, Object>> get(
      @PathVariable String table,
      @PathVariable String sysId,
      @RequestParam(required = false) String fields,
      @RequestParam(name = "display_value", required = false) String displayValue,
      @RequestParam(name = "exclude_reference_link", defaultValue = "false")
          boolean excludeReferenceLink) {
    RecordContext ctx = RecordContext.currentUser();
    TableMeta meta = records.table(ctx, table);
    List<String> fieldList = fields(meta, fields);
    DisplayMode mode = DisplayMode.parse(displayValue);
    RecordData r =
        records.get(ctx, table, id(sysId), mode).orElseThrow(RecordErrors::recordNotFound);
    return ok(meta, r, fieldList, mode, excludeReferenceLink);
  }

  @PostMapping
  ResponseEntity<Map<String, Object>> create(
      @PathVariable String table, @RequestBody Map<String, Object> body) {
    RecordContext ctx = RecordContext.currentUser();
    TableMeta meta = records.table(ctx, table);
    RecordData r = records.insert(ctx, table, body);
    return ResponseEntity.created(URI.create("/api/v1/table/" + meta.name() + "/" + r.sysId()))
        .eTag(etag(r))
        .body(
            Map.of(
                "result", RecordJsonMapper.toJson(meta, r, List.of(), DisplayMode.FALSE, false)));
  }

  @PatchMapping("/{sysId}")
  ResponseEntity<Map<String, Object>> patch(
      @PathVariable String table,
      @PathVariable String sysId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestBody Map<String, Object> body) {
    return update(table, sysId, ifMatch, body, false);
  }

  @PutMapping("/{sysId}")
  ResponseEntity<Map<String, Object>> put(
      @PathVariable String table,
      @PathVariable String sysId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch,
      @RequestBody Map<String, Object> body) {
    return update(table, sysId, ifMatch, body, true);
  }

  @DeleteMapping("/{sysId}")
  ResponseEntity<Void> delete(
      @PathVariable String table,
      @PathVariable String sysId,
      @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String ifMatch) {
    records.delete(RecordContext.currentUser(), table, id(sysId), modCount(ifMatch));
    return ResponseEntity.noContent().build();
  }

  private ResponseEntity<Map<String, Object>> update(
      String table, String sysId, String ifMatch, Map<String, Object> body, boolean replace) {
    RecordContext ctx = RecordContext.currentUser();
    TableMeta meta = records.table(ctx, table);
    RecordData r = records.update(ctx, table, id(sysId), body, modCount(ifMatch), replace);
    return ok(meta, r, List.of(), DisplayMode.FALSE, false);
  }

  private static ResponseEntity<Map<String, Object>> ok(
      TableMeta meta, RecordData r, List<String> fields, DisplayMode mode, boolean noLink) {
    return ResponseEntity.ok()
        .eTag(etag(r))
        .body(Map.of("result", RecordJsonMapper.toJson(meta, r, fields, mode, noLink)));
  }

  private static String etag(RecordData r) {
    return "\"" + r.modCount() + "\"";
  }

  /** 반환 필드 목록. 없는 필드·비밀 필드는 400 */
  private static List<String> fields(TableMeta meta, String fields) {
    if (fields == null || fields.isBlank()) {
      return List.of();
    }
    List<String> list =
        Arrays.stream(fields.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    for (String f : list) {
      boolean ok = meta.activeField(f).filter(m -> !m.type().isSecret()).isPresent();
      if (!ok) {
        throw RecordErrors.badRequest("INVALID_PARAMETER", "알 수 없는 필드: " + f);
      }
    }
    return list;
  }

  private static UUID id(String sysId) {
    try {
      return UUID.fromString(sysId);
    } catch (IllegalArgumentException e) {
      throw RecordErrors.recordNotFound();
    }
  }

  /** {@code If-Match: "3"} → 3. {@code *} 또는 없음 → 검사 안 함 */
  private static Integer modCount(String ifMatch) {
    if (ifMatch == null || ifMatch.isBlank() || "*".equals(ifMatch.trim())) {
      return null;
    }
    Matcher m = IF_MATCH.matcher(ifMatch.trim());
    if (!m.matches()) {
      throw RecordErrors.badRequest("INVALID_PARAMETER", "If-Match는 sys_mod_count 값이어야 합니다");
    }
    return Integer.valueOf(m.group(1));
  }

  private static String link(int offset, int limit, String rel) {
    String uri =
        ServletUriComponentsBuilder.fromCurrentRequest()
            .replaceQueryParam("offset", offset)
            .replaceQueryParam("limit", limit)
            .build()
            .toUriString();
    return "<" + uri + ">; rel=\"" + rel + "\"";
  }
}
