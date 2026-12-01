package com.vulnops.platform.record;

import com.vulnops.platform.dictionary.FieldMeta;
import com.vulnops.platform.dictionary.FieldType;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 입력 값(JSON 값 또는 쿼리 문자열) ↔ 필드 타입 Java 값 변환, ResultSet 읽기. 변환 실패는 {@link ConversionException}.
 *
 * <p>빈 문자열은 null로 본다 (string 계열 포함). 시간은 UTC로 정규화한다.
 */
public final class ValueConverter {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private ValueConverter() {}

  public static Object convert(FieldMeta field, Object raw) {
    if (raw == null || (raw instanceof String s && s.isEmpty())) {
      return null;
    }
    FieldType type = field.type();
    if (type != FieldType.JSON && (raw instanceof Map || raw instanceof List)) {
      throw new ConversionException("객체·배열 값은 허용되지 않습니다");
    }
    try {
      return switch (type) {
        case STRING, PASSWORD, ENCRYPTED -> String.valueOf(raw);
        case INTEGER -> toBigDecimal(raw).intValueExact();
        case LONG -> toBigDecimal(raw).longValueExact();
        case DECIMAL -> toBigDecimal(raw);
        case BOOLEAN -> toBoolean(raw);
        // 서버 내부 호출은 이미 변환된 값을 넘길 수 있다
        case DATE_TIME ->
            (raw instanceof OffsetDateTime t ? t : OffsetDateTime.parse(text(raw)))
                .withOffsetSameInstant(ZoneOffset.UTC);
        case DATE -> raw instanceof LocalDate d ? d : LocalDate.parse(text(raw));
        case UUID -> raw instanceof UUID u ? u : UUID.fromString(text(raw));
        case JSON -> raw instanceof String s ? validJson(s) : JSON.writeValueAsString(raw);
        case NONE -> throw new ConversionException("값을 저장할 수 없는 필드입니다");
      };
    } catch (ArithmeticException | NumberFormatException e) {
      throw new ConversionException("숫자 형식이 아니거나 범위를 벗어났습니다");
    } catch (DateTimeParseException e) {
      throw new ConversionException("ISO-8601 날짜/시간 형식이 아닙니다");
    } catch (IllegalArgumentException e) {
      throw new ConversionException("sys_id(UUID) 형식이 아닙니다");
    } catch (JacksonException e) {
      throw new ConversionException("JSON 형식이 아닙니다");
    }
  }

  /** ResultSet 컬럼 → Java 값 */
  public static Object read(ResultSet rs, String column, FieldType type) throws SQLException {
    Object v =
        switch (type) {
          case STRING, PASSWORD, ENCRYPTED, JSON -> rs.getString(column);
          case INTEGER -> rs.getObject(column, Integer.class);
          case LONG -> rs.getObject(column, Long.class);
          case DECIMAL -> rs.getBigDecimal(column);
          case BOOLEAN -> rs.getObject(column, Boolean.class);
          case DATE_TIME -> rs.getObject(column, OffsetDateTime.class);
          case DATE -> rs.getObject(column, LocalDate.class);
          case UUID -> rs.getObject(column, UUID.class);
          case NONE -> null;
        };
    if (v instanceof OffsetDateTime t) {
      return t.withOffsetSameInstant(ZoneOffset.UTC);
    }
    return v;
  }

  private static String text(Object raw) {
    if (raw instanceof String s) {
      return s.trim();
    }
    throw new ConversionException("문자열 값이 필요합니다");
  }

  private static BigDecimal toBigDecimal(Object raw) {
    if (raw instanceof Boolean) {
      throw new NumberFormatException();
    }
    return new BigDecimal(String.valueOf(raw).trim());
  }

  private static Boolean toBoolean(Object raw) {
    if (raw instanceof Boolean b) {
      return b;
    }
    return switch (String.valueOf(raw).trim()) {
      case "true" -> Boolean.TRUE;
      case "false" -> Boolean.FALSE;
      default -> throw new ConversionException("true 또는 false여야 합니다");
    };
  }

  private static String validJson(String s) {
    JSON.readTree(s);
    return s;
  }

  /** 변환 실패. 메시지는 클라이언트에 그대로 보여도 되는 내용만. */
  public static final class ConversionException extends RuntimeException {
    public ConversionException(String message) {
      super(message);
    }
  }
}
