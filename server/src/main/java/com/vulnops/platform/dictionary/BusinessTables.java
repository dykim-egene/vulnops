package com.vulnops.platform.dictionary;

import com.vulnops.tenant.TenantKey;
import java.util.Optional;

/**
 * 사용자가 고른 업무 테이블·필드에만 쓰기를 허용하는 기능(데이터 가져오기 P-14 §7.3, 요청 양식 P-15 §C.2)이 함께 쓰는 판정. 사용자·Role·
 * ACL·스크립트 같은 코어 테이블을 이 기능들로 바꾸는 길을 만들지 않는다.
 */
public final class BusinessTables {

  private BusinessTables() {}

  /** 업무 테이블만: 메타데이터가 아니고 상속 계층에 {@code sys} 테이블이 없다 */
  public static Optional<TableMeta> target(
      DictionaryService dictionary, TenantKey tenant, String name) {
    if (name == null) {
      return Optional.empty();
    }
    return dictionary
        .table(tenant, name)
        .filter(t -> !t.isMetadata() && t.hierarchy().stream().noneMatch(h -> h.startsWith("sys")));
  }

  /** 값을 넣을 수 있는 필드: 편집할 수 있는 일반 필드 */
  public static Optional<FieldMeta> editableField(TableMeta table, String name) {
    return table
        .activeField(name == null ? "" : name)
        .filter(
            f -> !f.isSystem() && !f.readOnly() && f.type().hasColumn() && !f.type().isSecret());
  }
}
