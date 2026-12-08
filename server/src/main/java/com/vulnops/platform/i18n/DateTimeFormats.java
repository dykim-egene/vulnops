package com.vulnops.platform.i18n;

import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.script.SystemPropertyService;
import com.vulnops.tenant.TenantKey;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 날짜·시간 표시값 (P-19 §4.1). 형식은 테넌트 속성, 시간대는 사용자 → 테넌트 기본 → UTC, 월 이름·오전/오후는 사용자 언어를 따른다. 화면은 {@code
 * shared/format/datetime.ts}가 같은 규칙으로 그린다.
 */
@Component
public class DateTimeFormats {

  static final String PROP_DATE = "vulnops.sys.date_format";
  static final String PROP_TIME = "vulnops.sys.time_format";
  static final String PROP_TIME_ZONE = "vulnops.sys.default_time_zone";

  /** 고를 수 있는 형식. 첫 번째가 기본값이며, 속성에 다른 값이 있으면 기본값을 쓴다 */
  static final List<String> DATE_FORMATS =
      List.of(
          "yyyy-MM-dd",
          "yyyy/MM/dd",
          "yyyy.MM.dd",
          "MM/dd/yyyy",
          "dd/MM/yyyy",
          "dd.MM.yyyy",
          "dd-MM-yyyy",
          "dd MMM yyyy",
          "MMM dd, yyyy");

  static final List<String> TIME_FORMATS = List.of("HH:mm:ss", "HH:mm", "hh:mm:ss a", "hh:mm a");

  private final TranslationService translations;
  private final SystemPropertyService properties;

  public DateTimeFormats(TranslationService translations, SystemPropertyService properties) {
    this.translations = translations;
    this.properties = properties;
  }

  /** 한 요청에서 여러 값을 바꿀 때 재사용한다 */
  public Formatter formatter(RecordContext ctx) {
    Locale locale = Locale.forLanguageTag(translations.chain(ctx).getFirst());
    String date = choice(ctx.tenant(), PROP_DATE, DATE_FORMATS);
    String time = choice(ctx.tenant(), PROP_TIME, TIME_FORMATS);
    return new Formatter(
        DateTimeFormatter.ofPattern(date, locale),
        DateTimeFormatter.ofPattern(date + " " + time, locale).withZone(zone(ctx)));
  }

  private ZoneId zone(RecordContext ctx) {
    return zoneId(ctx.timeZone())
        .or(() -> property(ctx.tenant(), PROP_TIME_ZONE).flatMap(DateTimeFormats::zoneId))
        .orElse(ZoneOffset.UTC);
  }

  /** 사용자·속성 값은 자유 문자열이라 모르는 이름이면 건너뛴다 */
  private static Optional<ZoneId> zoneId(String name) {
    if (name == null || name.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.of(ZoneId.of(name.trim()));
    } catch (DateTimeException e) {
      return Optional.empty();
    }
  }

  private String choice(TenantKey tenant, String name, List<String> allowed) {
    return property(tenant, name).filter(allowed::contains).orElse(allowed.getFirst());
  }

  private Optional<String> property(TenantKey tenant, String name) {
    return properties.get(tenant, name).map(SystemPropertyService.Property::value);
  }

  public record Formatter(DateTimeFormatter date, DateTimeFormatter dateTime) {

    /** 날짜·날짜시간 값의 표시 문자열. 다른 타입이면 empty */
    public Optional<String> format(Object value) {
      return switch (value) {
        case OffsetDateTime t -> Optional.of(dateTime.format(t));
        case LocalDate d -> Optional.of(date.format(d));
        case null, default -> Optional.empty();
      };
    }
  }
}
