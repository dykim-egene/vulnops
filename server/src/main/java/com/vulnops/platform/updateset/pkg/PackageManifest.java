package com.vulnops.platform.updateset.pkg;

import java.util.List;

/**
 * 패키지 manifest (ADR-004, P-01 §4). type: baseline / application / update_set.
 *
 * @param originEnv 내보낸 환경 이름 ({@code vulnops.instance.name}, P-07). baseline은 null
 * @param description Update Set 설명 (P-07). 없으면 null
 */
public record PackageManifest(
    String name,
    String scope,
    String version,
    String type,
    List<String> dependsOn,
    String createdOn,
    String checksum,
    String originEnv,
    String description) {

  public static final String TYPE_UPDATE_SET = "update_set";
  public static final String TYPE_APPLICATION = "application";

  public PackageManifest {
    dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
  }

  public PackageManifest(
      String name,
      String scope,
      String version,
      String type,
      List<String> dependsOn,
      String createdOn,
      String checksum) {
    this(name, scope, version, type, dependsOn, createdOn, checksum, null, null);
  }

  public boolean isBaseline() {
    return "baseline".equals(type);
  }
}
