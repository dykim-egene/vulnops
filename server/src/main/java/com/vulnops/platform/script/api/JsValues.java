package com.vulnops.platform.script.api;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;
import org.graalvm.polyglot.Value;
import tools.jackson.databind.json.JsonMapper;

/** Java ↔ JS 값 변환. 스크립트에는 원시값(문자열·숫자·불리언·null)만 넘긴다 — Java 컬렉션·객체를 그대로 노출하지 않는다. */
final class JsValues {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private JsValues() {}

  /** 레코드 값 → JS 원시값. 숫자는 number, 불리언은 boolean, 그 밖(UUID·날짜·JSON)은 문자열 */
  static Object toJs(Object value) {
    if (value == null || value instanceof String || value instanceof Boolean) {
      return value;
    }
    if (value instanceof Integer || value instanceof Long) {
      return value;
    }
    if (value instanceof BigDecimal d) {
      return d.doubleValue();
    }
    if (value instanceof Number n) {
      return n.doubleValue();
    }
    if (value instanceof Map<?, ?> || value instanceof Collection<?>) {
      return JSON.writeValueAsString(value);
    }
    return value.toString();
  }

  /** JS 값 → 레코드 엔진 입력 (원시값만) */
  static Object fromJs(Value value) {
    if (value == null || value.isNull()) {
      return null;
    }
    if (value.isBoolean()) {
      return value.asBoolean();
    }
    if (value.isNumber()) {
      if (value.fitsInLong()) {
        return value.asLong();
      }
      double d = value.asDouble();
      if (Double.isNaN(d) || Double.isInfinite(d)) {
        throw new ScriptApiException("A value that is not a number cannot be stored");
      }
      return BigDecimal.valueOf(d);
    }
    if (value.isString()) {
      return value.asString();
    }
    throw new ScriptApiException(
        "Only strings, numbers, booleans, null or a Record can be used as a value");
  }

  /** 비교·쿼리용 문자열 표현 */
  static String text(Object value) {
    if (value == null) {
      return "";
    }
    if (value instanceof BigDecimal d) {
      return d.stripTrailingZeros().toPlainString();
    }
    if (value instanceof Double d && d == Math.rint(d) && !Double.isInfinite(d)) {
      return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
    }
    return value.toString();
  }
}
