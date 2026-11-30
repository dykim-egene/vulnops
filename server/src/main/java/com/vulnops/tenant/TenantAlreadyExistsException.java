package com.vulnops.tenant;

import com.vulnops.common.ApiException;
import org.springframework.http.HttpStatus;

public class TenantAlreadyExistsException extends ApiException {

  public TenantAlreadyExistsException(TenantKey key) {
    super(HttpStatus.CONFLICT, "TENANT_EXISTS", "tenant already exists: " + key.value());
  }
}
