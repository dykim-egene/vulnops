package com.vulnops.platform.updateset.pkg;

import java.util.List;
import java.util.UUID;

/** 패키지 적용 결과. status: APPLIED(이력 기록됨) / UNCHANGED(같은 checksum이 이미 적용됨). */
public record PackageApplyResult(
    String packageName,
    String version,
    Status status,
    int inserted,
    int updated,
    int unchanged,
    List<Skipped> skipped) {

  public enum Status {
    APPLIED,
    UNCHANGED
  }

  /** 테넌트가 수정한 protected 레코드처럼 의도적으로 건너뛴 엔트리. */
  public record Skipped(String table, UUID sysId, String reason) {}

  public PackageApplyResult {
    skipped = List.copyOf(skipped);
  }
}
