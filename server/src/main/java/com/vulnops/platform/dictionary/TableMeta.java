package com.vulnops.platform.dictionary;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 테이블 정의 (sys_db_object + 필드).
 *
 * @param fields element → 필드. 조상 필드 포함(루트 먼저), 활성·비활성 모두 (비활성은 읽기·쓰기에서 제외). 각 필드의 {@link
 *     FieldMeta#table()}이 소유 물리 테이블
 * @param hierarchy 루트 → 자기 테이블 순 이름 (상속이 없으면 자기 하나, ADR-006)
 * @param noAudit true면 sys_audit 기록 제외 (P-11 §A.2)
 */
public record TableMeta(
    UUID sysId,
    String name,
    String label,
    String superClass,
    boolean extendable,
    String numberPrefix,
    boolean updateSynch,
    Map<String, FieldMeta> fields,
    List<String> hierarchy,
    boolean noAudit) {

  public TableMeta {
    hierarchy = List.copyOf(hierarchy);
  }

  /** 감사 대상 테이블 */
  public TableMeta(
      UUID sysId,
      String name,
      String label,
      String superClass,
      boolean extendable,
      String numberPrefix,
      boolean updateSynch,
      Map<String, FieldMeta> fields,
      List<String> hierarchy) {
    this(
        sysId,
        name,
        label,
        superClass,
        extendable,
        numberPrefix,
        updateSynch,
        fields,
        hierarchy,
        false);
  }

  /** 상속 없는 테이블 */
  public TableMeta(
      UUID sysId,
      String name,
      String label,
      String superClass,
      boolean extendable,
      String numberPrefix,
      boolean updateSynch,
      Map<String, FieldMeta> fields) {
    this(
        sysId,
        name,
        label,
        superClass,
        extendable,
        numberPrefix,
        updateSynch,
        fields,
        List.of(name));
  }

  public String root() {
    return hierarchy.getFirst();
  }

  /** 상속 계층에 있는 다른 테이블이 소유한 필드인지 */
  public boolean isInherited(FieldMeta field) {
    return !field.table().equals(name);
  }

  public Optional<FieldMeta> field(String element) {
    return Optional.ofNullable(fields.get(element));
  }

  /** 활성이고 물리 컬럼이 있는 필드 */
  public Optional<FieldMeta> activeField(String element) {
    return field(element).filter(f -> f.active() && f.type().hasColumn());
  }

  public Collection<FieldMeta> allFields() {
    return fields.values();
  }

  public boolean has(String element) {
    return fields.containsKey(element);
  }

  /** 메타데이터 테이블: sys_scope·sys_update_name·sys_policy 보유 (core-schema.md) */
  public boolean isMetadata() {
    return has("sys_scope") && has("sys_update_name");
  }

  /** 참조 표시값 필드: display=true → number → name → 없음(sys_id) (P-02 §7) */
  public Optional<FieldMeta> displayField() {
    return fields.values().stream()
        .filter(f -> f.display() && f.active() && f.type().hasColumn() && !f.type().isSecret())
        .findFirst()
        .or(() -> activeField("number"))
        .or(() -> activeField("name"));
  }
}
