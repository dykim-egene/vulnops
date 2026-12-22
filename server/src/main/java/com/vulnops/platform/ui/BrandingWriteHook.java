package com.vulnops.platform.ui;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import com.vulnops.platform.record.query.EncodedQuery;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 브랜딩 저장 규칙 (P-15 §A.2).
 *
 * <ul>
 *   <li>색은 {@code #RRGGBB}, 강조색은 흰 글자와 대비 4.5:1 이상. {@code color}·{@code gradient} 배경은 배경색 필요
 *   <li>문구의 제어 문자를 지운다 (안내 문구는 줄바꿈만 남긴다). 화면은 글자로만 그리므로 HTML은 그대로 둔다
 *   <li>활성은 테넌트에 하나: 한 건을 켜면 같은 쓰기에서 나머지를 끈다 (같은 Update Set에 캡처)
 * </ul>
 */
@Component
class BrandingWriteHook implements SchemaWriteHook {

  static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");
  static final double MIN_CONTRAST = 4.5;

  private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}&&[^\\n]]");
  private static final Pattern CONTROL_ALL = Pattern.compile("\\p{Cc}");

  private final ObjectProvider<RecordService> records;

  BrandingWriteHook(ObjectProvider<RecordService> records) {
    this.records = records;
  }

  @Override
  public boolean supports(String table) {
    return PublicBrandingService.TABLE.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData b = e.current();
    clean(b, "title", CONTROL_ALL);
    clean(b, "footer", CONTROL_ALL);
    if (b.get("message") instanceof String s) {
      b.put("message", CONTROL.matcher(s.replace("\r\n", "\n")).replaceAll(""));
    }
    List<FieldError> errors = new ArrayList<>();
    String accent = color(b, "accent_color", errors);
    if (accent != null) {
      double contrast = contrastWithWhite(accent);
      if (contrast < MIN_CONTRAST) {
        errors.add(
            new FieldError(
                "accent_color",
                Msg.of(
                    "server.branding.contrast",
                    String.format(Locale.ROOT, "%.1f", Math.floor(contrast * 10) / 10))));
      }
    }
    String background = color(b, "background_color", errors);
    if (background == null
        && List.of("color", "gradient").contains(b.get("background"))
        && errors.stream().noneMatch(f -> f.field().equals("background_color"))) {
      errors.add(new FieldError("background_color", Msg.of("server.branding.backgroundColor")));
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private static void clean(RecordData b, String field, Pattern control) {
    if (b.get(field) instanceof String s) {
      b.put(field, control.matcher(s).replaceAll(""));
    }
  }

  /** 소문자로 맞춘 색. 비어 있으면 null */
  private static String color(RecordData b, String field, List<FieldError> errors) {
    if (!(b.get(field) instanceof String s) || s.isEmpty()) {
      return null;
    }
    if (!COLOR.matcher(s).matches()) {
      errors.add(new FieldError(field, Msg.of("server.branding.color")));
      return null;
    }
    String lower = s.toLowerCase(Locale.ROOT);
    b.put(field, lower);
    return lower;
  }

  /** WCAG 2 대비 (흰색 대비) */
  static double contrastWithWhite(String hex) {
    double l =
        0.2126 * channel(hex.substring(1, 3))
            + 0.7152 * channel(hex.substring(3, 5))
            + 0.0722 * channel(hex.substring(5, 7));
    return 1.05 / (l + 0.05);
  }

  private static double channel(String hex) {
    double c = Integer.parseInt(hex, 16) / 255.0;
    return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
  }

  @Override
  public void afterSave(Event e) {
    if (e.operation() == Operation.DELETE || !Boolean.TRUE.equals(e.current().get("active"))) {
      return;
    }
    if (e.previous() != null && Boolean.TRUE.equals(e.previous().get("active"))) {
      return;
    }
    RecordService rs = records.getObject();
    var ctx = e.ctx().elevated();
    for (RecordData other :
        rs.query(
                ctx,
                PublicBrandingService.TABLE,
                EncodedQuery.parse("active=true^sys_id!=" + e.current().sysId()),
                RecordService.MAX_LIMIT,
                0,
                DisplayMode.FALSE)
            .rows()) {
      rs.update(
          ctx, PublicBrandingService.TABLE, other.sysId(), Map.of("active", false), null, false);
    }
  }
}
