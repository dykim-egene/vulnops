package com.vulnops.platform.ui;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.dictionary.TableMeta;
import com.vulnops.platform.i18n.TranslationService;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.query.EncodedQuery;
import com.vulnops.platform.security.acl.AclEngine;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * UI 페이지 내용 (P-20 §4·§7). 보는 사람에게 {@code sys_ui_page} 테이블 권한을 주지 않으므로 system 권한으로 읽고, 열람 여부는 {@code
 * ui_page} ACL로만 판단한다. 공개 페이지는 ACL을 보지 않는다.
 */
@Service
public class UiPageService {

  public static final String TABLE = "sys_ui_page";
  static final String PUBLIC = "public";

  /**
   * @param messages 페이지의 Messages 필드에 적힌 키 → 사용자 언어 문구
   */
  public record Page(
      @JsonProperty("page_id") String pageId,
      String title,
      String access,
      @JsonProperty("show_shell") boolean showShell,
      String html,
      String css,
      String script,
      Map<String, String> messages) {}

  private final RecordService records;
  private final AclEngine acl;
  private final TranslationService translations;

  public UiPageService(RecordService records, AclEngine acl, TranslationService translations) {
    this.records = records;
    this.acl = acl;
    this.translations = translations;
  }

  /** 없는 페이지, 비활성 페이지, 권한 없는 페이지의 응답은 같다 */
  public Page page(RecordContext ctx, String pageId) {
    // 형식 검사가 먼저다: 아래에서 값을 encoded query에 넣는다
    if (!UiPageWriteHook.PAGE_ID.matcher(pageId).matches()) {
      throw notFound();
    }
    RecordContext system = ctx.elevated();
    RecordData page =
        records
            .query(
                system,
                TABLE,
                EncodedQuery.parse("active=true^page_id=" + pageId),
                1,
                0,
                DisplayMode.FALSE)
            .rows()
            .stream()
            .findFirst()
            .orElseThrow(UiPageService::notFound);
    boolean open = PUBLIC.equals(page.get("access"));
    if (!open && !acl.checkPage(ctx, pageId)) {
      throw notFound();
    }
    TableMeta table = records.table(system, TABLE);
    return new Page(
        pageId,
        translations.value(
            ctx, table, table.field("title").orElseThrow(), (String) page.get("title")),
        (String) page.get("access"),
        // 공개 페이지는 항상 셸 없이 표시한다 (§2)
        !open && Boolean.TRUE.equals(page.get("show_shell")),
        (String) page.get("html"),
        (String) page.get("css"),
        (String) page.get("script"),
        translations.messages(
            ctx,
            (UUID) page.get("sys_scope"),
            FormBundleService.messageKeys((String) page.get("messages"))));
  }

  private static ApiException notFound() {
    return new ApiException(
        HttpStatus.NOT_FOUND, "PAGE_NOT_FOUND", Msg.of("server.ui.page.notFound"));
  }
}
