package com.vulnops.platform.security.crypto;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiResult;
import com.vulnops.common.Msg;
import com.vulnops.platform.security.acl.AclEngine;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/v1/credentials/rekey} — 키 교체 후 재암호화 (P-10 §6.2). 권한: admin +
 * security_admin(elevated).
 */
@RestController
public class CredentialRekeyController {

  static final String SECURITY_ADMIN = "security_admin";

  private final CredentialRekeyService service;

  public CredentialRekeyController(CredentialRekeyService service) {
    this.service = service;
  }

  @PostMapping("/api/v1/credentials/rekey")
  public ApiResult<CredentialRekeyService.Result> rekey() {
    AuthenticatedUser user =
        AuthenticatedUser.current()
            .orElseThrow(() ->
                new ApiException(
                    HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", Msg.of("server.auth.unauthorized")));
    if (!user.hasRole(AclEngine.ADMIN) || !user.hasRole(SECURITY_ADMIN)) {
      throw new ApiException(
          HttpStatus.FORBIDDEN, "FORBIDDEN", Msg.of("server.credential.rekeyRole"));
    }
    return ApiResult.of(service.rekey(user.tenant(), user.userName()));
  }
}
