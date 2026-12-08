package com.vulnops.tenant;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import org.springframework.http.HttpStatus;

public class TenantNotFoundException extends ApiException {

  public TenantNotFoundException(TenantKey key) {
    this(key.value());
  }

  /** 형식이 잘못된 키도 404로 응답한다 (존재 여부 외의 정보를 주지 않음). */
  public TenantNotFoundException(String key) {
    super(HttpStatus.NOT_FOUND, "TENANT_NOT_FOUND", Msg.of("server.tenant.notFound"));
  }
}
