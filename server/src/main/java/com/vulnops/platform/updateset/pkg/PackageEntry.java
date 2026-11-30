package com.vulnops.platform.updateset.pkg;

import java.util.UUID;
import tools.jackson.databind.node.ObjectNode;

/** 레코드 하나의 변경. payload는 표준 컬럼(sys_*)을 제외한 필드 값 전체. */
public record PackageEntry(
    String table, UUID sysId, String action, Integer baseModCount, ObjectNode payload) {

  public static final String INSERT_OR_UPDATE = "INSERT_OR_UPDATE";
  public static final String DELETE = "DELETE";
}
