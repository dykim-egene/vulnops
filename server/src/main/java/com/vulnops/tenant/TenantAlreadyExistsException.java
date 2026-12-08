package com.vulnops.tenant;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import org.springframework.http.HttpStatus;

public class TenantAlreadyExistsException extends ApiException {

  public TenantAlreadyExistsException(TenantKey key) {
    super(HttpStatus.CONFLICT, "TENANT_EXISTS", Msg.of("server.tenant.exists", key.value()));
  }
}
