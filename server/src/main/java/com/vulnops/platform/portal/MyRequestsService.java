package com.vulnops.platform.portal;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.BusinessTables;
import com.vulnops.platform.dictionary.DictionaryService;
import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.QueryResult;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordJsonValues;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.ui.FormBundleService;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 내 요청 (P-15 §B.4): 요청 양식으로 만든 레코드 중 내가 요청자인 것. 활성 양식의 (대상 테이블, 요청자 필드)마다 제출자 권한으로 조회해 합친다. 별도 제출
 * 기록은 없다 (Q-B3).
 */
@Service
public class MyRequestsService {

  private static final Logger log = LoggerFactory.getLogger(MyRequestsService.class);

  /** 조회할 (테이블, 요청자 필드) 쌍의 최대 수 (§B.4) */
  static final int MAX_SOURCES = 20;

  static final int MAX_LIMIT = 100;

  public record Row(
      String table,
      @JsonProperty("sys_id") UUID sysId,
      String number,
      String title,
      String state,
      @JsonProperty("state_display") String stateDisplay,
      boolean closed,
      @JsonProperty("created_on") String createdOn,
      @JsonProperty("updated_on") String updatedOn) {}

  public record Page(List<Row> rows, @JsonProperty("total_count") long totalCount) {}

  public record Value(Object value, @JsonProperty("display_value") String displayValue) {}

  public record Detail(FormBundleService.FormBundle form, Map<String, Value> record, Row summary) {}

  /** 한 테이블에서 내 요청을 찾는 방법. 같은 쌍의 양식이 여럿이면 순서가 앞인 양식의 상태 설정을 쓴다 */
  record Source(
      TableMeta table,
      String requesterField,
      String title,
      String stateField,
      List<String> closedStates) {}

  private final RequestForms forms;
  private final RecordService records;
  private final DictionaryService dictionary;
  private final FormBundleService formBundles;
  private final TranslationService translations;

  public MyRequestsService(
      RequestForms forms,
      RecordService records,
      DictionaryService dictionary,
      FormBundleService formBundles,
      TranslationService translations) {
    this.forms = forms;
    this.records = records;
    this.dictionary = dictionary;
    this.formBundles = formBundles;
    this.translations = translations;
  }

  /**
   * @param state {@code open}·{@code closed}·null(전체)
   */
  public Page list(RecordContext ctx, String state, int offset, int limit) {
    if (offset < 0 || limit < 1) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", Msg.of("server.record.paging"));
    }
    int want = offset + Math.min(limit, MAX_LIMIT);
    List<Map.Entry<OffsetDateTime, Row>> rows = new ArrayList<>();
    long total = 0;
    for (Source s : sources(ctx)) {
      String filter = stateFilter(s, state);
      if (filter == null) {
        continue;
      }
      QueryResult r;
      try {
        r =
            records.query(
                ctx,
                s.table().name(),
                EncodedQuery.parse(
                    s.requesterField()
                        + "="
                        + ctx.userSysId()
                        + filter
                        + "^ORDERBYDESCsys_created_on"),
                want,
                0,
                DisplayMode.ALL);
      } catch (ApiException e) {
        // 요청자·상태 필드를 읽을 수 없는 테이블은 건너뛴다 (조건에 쓸 수 없음)
        log.debug("my requests: skipped {} ({})", s.table().name(), e.getMessage());
        continue;
      }
      total += r.totalCount();
      r.rows()
          .forEach(row ->
              rows.add(
                  new java.util.AbstractMap.SimpleImmutableEntry<>(
                      (OffsetDateTime) row.get("sys_created_on"), row(s, row))));
    }
    // 시각으로 정렬한다 (ISO 문자열은 소수 초 자릿수가 달라 글자 순서와 시간 순서가 다를 수 있다)
    rows.sort(
        Comparator.comparing(
            Map.Entry<OffsetDateTime, Row>::getKey,
            Comparator.nullsLast(Comparator.reverseOrder())));
    int from = Math.min(offset, rows.size());
    return new Page(
        rows.subList(from, Math.min(want, rows.size())).stream().map(Map.Entry::getValue).toList(),
        total);
  }

  /** 한 건: 내가 요청자이고 읽을 수 있는 레코드만. 아니면 404 */
  public Detail detail(RecordContext ctx, String tableName, String sysId) {
    Source source =
        sources(ctx).stream()
            .filter(s -> s.table().name().equals(tableName))
            .findFirst()
            .orElseThrow(MyRequestsService::notFound);
    UUID id;
    try {
      id = UUID.fromString(sysId);
    } catch (IllegalArgumentException e) {
      throw notFound();
    }
    // 내 요청인지 먼저: 다른 사람 레코드는 읽을 권한이 있어도 이 API로 보지 않는다
    boolean mine =
        records
            .get(RecordContext.system(ctx.tenant()), tableName, id, DisplayMode.FALSE)
            .filter(r -> ctx.userSysId().equals(r.get(source.requesterField())))
            .isPresent();
    if (!mine) {
      throw notFound();
    }
    // 그다음 제출자의 read ACL (없으면 404)
    RecordData r =
        records.get(ctx, tableName, id, DisplayMode.ALL).orElseThrow(MyRequestsService::notFound);
    FormBundleService.FormBundle b;
    try {
      b = formBundles.bundle(ctx, tableName, PORTAL_VIEW, id, false);
    } catch (ApiException e) {
      throw notFound();
    }
    // 읽기 전용: 클라이언트 스크립트·UI Policy·관련 목록 없이, 진행 표시줄만 (§B.4)
    FormBundleService.FormBundle readOnly =
        new FormBundleService.FormBundle(
            b.table(),
            b.label(),
            b.view(),
            b.resolvedFrom(),
            b.displayField(),
            b.layout(),
            b.fields(),
            new FormBundleService.Permissions(false, false, false),
            List.of(),
            new FormBundleService.Tabs(false, false, false, false, b.tabs().workflow(), false),
            List.of(),
            List.of(),
            List.of());
    Map<String, Value> values = new LinkedHashMap<>();
    for (String element : b.fields().keySet()) {
      FieldMeta f = source.table().activeField(element).orElse(null);
      if (f == null || !r.values().containsKey(element)) {
        continue;
      }
      values.put(
          element,
          new Value(
              RecordJsonValues.toJson(f, r.get(element)), r.displayValue(element).orElse(null)));
    }
    return new Detail(readOnly, values, row(source, r));
  }

  static final String PORTAL_VIEW = "portal";

  // ---------------------------------------------------------------- 조회 대상

  /** 활성 양식의 (테이블, 요청자 필드) 쌍. 보이지 않게 된 양식으로 낸 요청도 볼 수 있도록 보이는지는 따지지 않는다 */
  List<Source> sources(RecordContext ctx) {
    Map<String, List<RequestForms.Form>> byKey = new LinkedHashMap<>();
    for (RequestForms.Form f : forms.activeForms(ctx)) {
      byKey
          .computeIfAbsent(f.targetTable() + "|" + f.requesterField(), k -> new ArrayList<>())
          .add(f);
    }
    List<Source> out = new ArrayList<>();
    for (List<RequestForms.Form> group : byKey.values()) {
      if (out.size() >= MAX_SOURCES) {
        log.warn(
            "my requests: more than {} request form targets, the rest are ignored", MAX_SOURCES);
        break;
      }
      RequestForms.Form first = group.getFirst();
      TableMeta table =
          BusinessTables.target(dictionary, ctx.tenant(), first.targetTable()).orElse(null);
      if (table == null
          || PortalWriteHook.requesterField(table, first.requesterField()).isEmpty()) {
        continue;
      }
      String stateField = (String) first.raw().get("state_field");
      if (stateField == null || stateField.isBlank() || table.activeField(stateField).isEmpty()) {
        stateField = null;
      }
      List<String> closed =
          PortalWriteHook.splitList((String) first.raw().get("closed_states")).stream()
              .filter(v -> PortalWriteHook.STATE_VALUE.matcher(v).matches())
              .toList();
      // 한 테이블에 양식이 여럿이면 어느 양식으로 냈는지 모르므로 테이블 이름을 보인다
      String title = group.size() == 1 ? first.title() : translations.tableLabel(ctx, table);
      out.add(new Source(table, first.requesterField(), title, stateField, closed));
    }
    return out;
  }

  /**
   * @return 붙일 조건 ({@code ^…} 또는 빈 문자열). 이 쌍에 해당 상태가 있을 수 없으면 null
   */
  static String stateFilter(Source s, String state) {
    if (state == null || state.isBlank()) {
      return "";
    }
    boolean closed = "closed".equals(state);
    if (!closed && !"open".equals(state)) {
      throw new ApiException(
          HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", Msg.of("server.portal.state"));
    }
    if (s.stateField() == null || s.closedStates().isEmpty()) {
      // 완료 상태를 정하지 않은 양식의 요청은 모두 진행 중이다
      return closed ? null : "";
    }
    return "^" + s.stateField() + (closed ? "IN" : "NOT IN") + String.join(",", s.closedStates());
  }

  private Row row(Source s, RecordData r) {
    String number =
        s.table()
            .displayField()
            .map(f -> r.displayValue(f.element()).orElse(str(r.get(f.element()))))
            .orElse(null);
    String state = s.stateField() == null ? null : str(r.get(s.stateField()));
    String stateDisplay =
        s.stateField() == null ? null : r.displayValue(s.stateField()).orElse(state);
    return new Row(
        s.table().name(),
        r.sysId(),
        number,
        s.title(),
        state,
        stateDisplay,
        state != null && s.closedStates().contains(state),
        time(r.get("sys_created_on")),
        time(r.get("sys_updated_on")));
  }

  private static String time(Object v) {
    return v instanceof OffsetDateTime t ? (String) RecordJsonValues.toJson(null, t) : null;
  }

  private static String str(Object v) {
    return v == null ? null : String.valueOf(v);
  }

  static ApiException notFound() {
    return new ApiException(
        HttpStatus.NOT_FOUND, "REQUEST_NOT_FOUND", Msg.of("server.portal.requestNotFound"));
  }
}
