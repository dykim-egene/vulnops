package com.vulnops.tenant;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 테넌트 식별자. 스키마·DB 롤 이름의 재료이므로 생성 시점에 형식을 강제한다 (SQL 식별자로 안전).
 *
 * <p>스키마와 DB 롤 이름은 모두 {@code t_{key}}.
 */
public record TenantKey(String value) {

  public static final String PATTERN = "^[a-z][a-z0-9_]{1,29}$";
  private static final Pattern REGEX = Pattern.compile(PATTERN);

  /** 새 테넌트 키: 호스트 이름에 쓸 수 없는 {@code _}를 뺀다 (ADR-008). 이전에 만든 키는 {@link #PATTERN}을 따른다 */
  private static final Pattern ADDRESS = Pattern.compile("^[a-z][a-z0-9]{1,29}$");

  private static final Set<String> RESERVED =
      Set.of(
          "dev",
          "int",
          "stg",
          "prod",
          "ops",
          "www",
          "api",
          "app",
          "admin",
          "platform",
          "portal",
          "status",
          "mail",
          "smtp",
          "auth",
          "login",
          "sso",
          "cdn",
          "static",
          "assets",
          "docs",
          "help",
          "support",
          "localhost");

  public TenantKey {
    if (value == null || !REGEX.matcher(value).matches()) {
      throw new IllegalArgumentException("invalid tenant key");
    }
  }

  public static TenantKey of(String value) {
    return new TenantKey(value);
  }

  /** 고객 주소의 이름으로 쓸 수 있는지. 새 테넌트는 이 규칙을 지켜야 한다 (P-04 §11.5) */
  public static boolean usableInAddress(String value) {
    return value != null && ADDRESS.matcher(value).matches() && !RESERVED.contains(value);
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
