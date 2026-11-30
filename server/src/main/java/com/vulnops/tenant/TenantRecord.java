package com.vulnops.tenant;

import java.time.OffsetDateTime;
import java.util.UUID;

public record TenantRecord(
    UUID sysId,
    String tenantKey,
    String name,
    TenantStatus status,
    String schemaName,
    OffsetDateTime createdOn,
    OffsetDateTime updatedOn) {

  public TenantKey key() {
    return TenantKey.of(tenantKey);
  }
}
