package com.vulnops.platform.updateset.pkg;

import java.util.List;

/** 패키지 manifest (ADR-004, P-01 §4). type: baseline / application / update_set. */
public record PackageManifest(
    String name,
    String scope,
    String version,
    String type,
    List<String> dependsOn,
    String createdOn,
    String checksum) {

  public PackageManifest {
    dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
  }

  public boolean isBaseline() {
    return "baseline".equals(type);
  }
}
