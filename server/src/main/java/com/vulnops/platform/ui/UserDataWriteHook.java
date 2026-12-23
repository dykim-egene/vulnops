package com.vulnops.platform.ui;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 사용자 소유 UI 데이터 (P-09 §7.5): 즐겨찾기·내비게이터 히스토리·개인 리스트 설정·사용자 설정. ACL은 "본인 것만"을 판단하고, 이 훅은 BR로 끌 수 없는
 * 고정 규칙을 강제한다.
 *
 * <ul>
 *   <li>insert: {@code user}를 현재 사용자로 덮어쓴다 (system 컨텍스트 제외)
 *   <li>update: {@code user} 변경 400
 *   <li>{@code url}: {@code /app/} 같은 출처 상대 경로만
 *   <li>사용자 설정: admin이 아니면 {@code vulnops.ui.} 이름만 (현재 Update Set 등 다른 설정 보호)
 *   <li>히스토리: 사용자당 최신 {@value #HISTORY_LIMIT}개 유지
 * </ul>
 */
@Component
public class UserDataWriteHook implements SchemaWriteHook {

  public static final String BOOKMARK = "sys_ui_bookmark";
  public static final String HISTORY = "sys_ui_navigator_history";
  public static final String LIST_USER = "sys_ui_list_user";
  public static final String PREFERENCE = "sys_user_preference";
  public static final int HISTORY_LIMIT = 100;
  public static final String UI_PREFERENCE_PREFIX = "vulnops.ui.";

  private static final Set<String> TABLES = Set.of(BOOKMARK, HISTORY, LIST_USER, PREFERENCE);
  private static final Set<String> URL_TABLES = Set.of(BOOKMARK, HISTORY);

  private final ObjectProvider<RecordService> records;

  public UserDataWriteHook(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return TABLES.contains(table);
  }

  @Override
  public void beforeValidate(Event e) {
    RecordContext ctx = e.ctx();
    if (!ctx.system() && ctx.userSysId() != null) {
      e.current().put("user", ctx.userSysId());
    }
  }

  @Override
  public void beforeSave(Event e) {
    String table = e.table().name();
    if (e.operation() == Operation.DELETE) {
      // 삭제도 같은 이름 제한 (본인 현재 Update Set 설정 삭제 → 캡처가 기본 Update Set으로 바뀌는 것 방지)
      checkPreferenceName(e, e.previous());
      return;
    }
    RecordData cur = e.current();
    if (e.operation() == Operation.WRITE
        && !e.ctx().system()
        && !Objects.equals(e.previous().get("user"), cur.get("user"))) {
      throw invalid("user", Msg.of("server.ui.ownerImmutable"));
    }
    if (URL_TABLES.contains(table) && !isAppPath((String) cur.get("url"))) {
      throw invalid("url", Msg.of("server.ui.appPath"));
    }
    checkPreferenceName(e, cur);
    if (e.operation() == Operation.WRITE) {
      checkPreferenceName(e, e.previous());
    }
  }

  /** 사용자 설정: admin이 아니면 {@code vulnops.ui.} 이름만 쓰기·삭제 */
  private static void checkPreferenceName(Event e, RecordData row) {
    if (PREFERENCE.equals(e.table().name())
        && !e.ctx().system()
        && !e.ctx().hasRole("admin")
        && !String.valueOf(row.get("name")).startsWith(UI_PREFERENCE_PREFIX)) {
      throw RecordErrors.forbidden();
    }
  }

  @Override
  public void afterSave(Event e) {
    if (!HISTORY.equals(e.table().name()) || e.operation() != Operation.CREATE) {
      return;
    }
    Object raw = e.current().get("user");
    if (raw == null) {
      return;
    }
    // UUID로 다시 만들어 쿼리 문자열에 다른 문자가 들어가지 않게 한다
    UUID user = raw instanceof UUID u ? u : UUID.fromString(raw.toString());
    RecordContext system = RecordContext.system(e.ctx().tenant());
    // 레코드 엔진으로 읽는다 (단일 데이터 경로)
    EncodedQuery stale =
        EncodedQuery.parse(
            "user=" + user + "^ORDERBYDESCvisited_on^ORDERBYDESCsys_created_on^ORDERBYDESCsys_id");
    List<UUID> ids =
        records
            .getObject()
            .query(
                system, HISTORY, stale, RecordService.MAX_LIMIT, HISTORY_LIMIT, DisplayMode.FALSE)
            .rows()
            .stream()
            .map(RecordData::sysId)
            .toList();
    ids.forEach(id -> records.getObject().delete(system, HISTORY, id, null));
  }

  /**
   * {@code /app/}·{@code /p/}(UI 페이지, P-20)·{@code /portal}(포털, P-15 §B.3)로 시작하는 같은 출처 상대 경로.
   * {@code //}·{@code \}·공백·제어문자 불가. 클라이언트 {@code shared/url.ts}와 같은 규칙.
   */
  public static boolean isAppPath(String url) {
    if (url == null
        || !(url.startsWith("/app/") || url.startsWith("/p/") || isPortalPath(url))
        || url.contains("//")
        || url.contains("\\")) {
      return false;
    }
    // 클라이언트 /\s/와 같은 범위: isWhitespace는 U+00A0·U+2007·U+202F를, isSpaceChar는 U+FEFF를 빠뜨린다
    return url.chars()
        .noneMatch(c ->
            c <= 0x20
                || c == 0x7f
                || c == 0xfeff
                || Character.isWhitespace(c)
                || Character.isSpaceChar(c));
  }

  /** {@code /portal}, {@code /portal/…}, {@code /portal?…} ({@code /portalx}는 아님) */
  private static boolean isPortalPath(String url) {
    return url.equals("/portal") || url.startsWith("/portal/") || url.startsWith("/portal?");
  }

  private static RuntimeException invalid(String field, Msg message) {
    return RecordErrors.validation(List.of(new FieldError(field, message)));
  }
}
