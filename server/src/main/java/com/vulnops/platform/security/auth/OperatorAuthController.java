package com.vulnops.platform.security.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiResult;
import com.vulnops.platform.security.auth.OperatorAuthService.OperatorToken;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 플랫폼 운영자 로그인 (P-04 §4). {@code aud=platform} 토큰은 {@code /api/platform/**}에서만 쓸 수 있다. */
@RestController
public class OperatorAuthController {

  private final OperatorAuthService service;

  public OperatorAuthController(OperatorAuthService service) {
    this.service = service;
  }

  @PostMapping("/api/platform/auth/login")
  ApiResult<TokenResponse> login(
      @Valid @RequestBody LoginRequest body, HttpServletRequest request) {
    OperatorToken token =
        service
            .login(body.userName(), body.password(), ClientInfo.from(request))
            .orElseThrow(OperatorAuthService::invalidCredentials);
    return ApiResult.of(new TokenResponse(token.accessToken(), "Bearer", token.expiresIn()));
  }

  record LoginRequest(
      @JsonProperty("user_name") @NotBlank @Size(max = 100) String userName,
      @NotBlank @Size(max = 256) String password) {}

  record TokenResponse(
      @JsonProperty("access_token") String accessToken,
      @JsonProperty("token_type") String tokenType,
      @JsonProperty("expires_in") long expiresIn) {}
}
