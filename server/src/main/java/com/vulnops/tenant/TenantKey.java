package com.vulnops.tenant;

import java.util.regex.Pattern;

/**
 * 테넌트 식별자. 스키마·DB 롤 이름의 재료이므로 생성 시점에 형식을 강제한다 (SQL 식별자로 안전).
 *
 * <p>스키마와 DB 롤 이름은 모두 {@code t_{key}}.
 */
public record TenantKey(String value) {

  public static final String PATTERN = "^[a-z][a-z0-9_]{1,29}$";
  private static final Pattern REGEX = Pattern.compile(PATTERN);

  public TenantKey {
    if (value == null || !REGEX.matcher(value).matches()) {
      throw new IllegalArgumentException("invalid tenant key");
    }
  }

  public static TenantKey of(String value) {
    return new TenantKey(value);
  }

  public String schemaName() {
    return "t_" + value;
  }

  public String roleName() {
    return schemaName();
  }

  /** 큰따옴표로 인용된 스키마/롤 식별자. 형식이 검증된 값이라 이스케이프할 문자가 없다. */
  public String quotedSchema() {
    return '"' + schemaName() + '"';
  }

  @Override
  public String toString() {
    return value;
  }
}
