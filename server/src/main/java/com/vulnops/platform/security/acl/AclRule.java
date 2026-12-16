package com.vulnops.platform.security.acl;

import java.util.Set;
import java.util.UUID;

/**
 * 활성 {@code sys_security_acl} 규칙 하나 (P-05 §3.2).
 *
 * @param roles 연결된 Role 이름 ({@code sys_security_acl_role}). 비어 있으면 Role 조건 없음
 */
public record AclRule(
    UUID sysId,
    String name,
    String type,
    String operation,
    String condition,
    String script,
    boolean adminOverrides,
    Set<String> roles) {

  public static final String RECORD = "record";
  public static final String FIELD = "field";
  public static final String SCRIPT_INCLUDE = "script_include";
  public static final String REST_ENDPOINT = "rest_endpoint";
  public static final String UI_PAGE = "ui_page";

  public AclRule {
    roles = Set.copyOf(roles);
  }

  public boolean hasCondition() {
    return condition != null && !condition.isBlank();
  }

  public boolean hasScript() {
    return script != null && !script.isBlank();
  }
}
