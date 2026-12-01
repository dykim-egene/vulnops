package com.vulnops.platform.dictionary;

import java.util.Set;

/**
 * 필드 정의 (sys_dictionary 한 행 + 필드 타입).
 *
 * @param table 이 필드를 소유한 물리 테이블 (상속 시 조상 테이블일 수 있음 — P-02)
 * @param maxLength string 계열의 최대 길이 (딕셔너리 값 → 없으면 필드 타입 기본 길이), 그 외 null
 * @param hasChoices 활성 sys_choice가 정의돼 있음 (integer 필드도 choice 목록을 가질 수 있음 — task.priority)
 */
public record FieldMeta(
    String table,
    String element,
    String label,
    String internalType,
    FieldType type,
    Integer maxLength,
    String reference,
    boolean mandatory,
    boolean readOnly,
    boolean unique,
    boolean display,
    String defaultValue,
    boolean active,
    boolean hasChoices) {

  /** 시스템이 관리하는 표준 컬럼. 입력은 무시한다 (insert의 sys_id는 예외 — P-03 §5). */
  public static final Set<String> SYSTEM_FIELDS =
      Set.of(
          "sys_id",
          "sys_created_on",
          "sys_created_by",
          "sys_updated_on",
          "sys_updated_by",
          "sys_mod_count",
          "sys_class_name",
          "sys_update_name",
          "sys_policy");

  public boolean isSystem() {
    return SYSTEM_FIELDS.contains(element);
  }

  /** choice 타입이거나 choice 목록이 있는 필드: 값 검증·표시값 대상 */
  public boolean isChoice() {
    return hasChoices || "choice".equals(internalType);
  }

  public boolean isReference() {
    return "reference".equals(internalType) && reference != null && !reference.isBlank();
  }
}
