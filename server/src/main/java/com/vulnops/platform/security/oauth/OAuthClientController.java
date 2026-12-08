package com.vulnops.platform.security.oauth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vulnops.common.ApiException;
import com.vulnops.common.ApiResult;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.DisplayMode;
import com.vulnops.platform.record.RecordContext;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.RecordService;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/v1/oauth/clients/{sys_id}/secret} — client secret 발급·재발급 (P-10 §5.2). 평문은 이 응답에서
 * 한 번만 돌려주고 저장하지 않는다(password 타입 → Argon2id 해시). 권한: 레코드 write ACL + {@code
 * security_admin}(elevated).
 */
@RestController
public class OAuthClientController {

  static final String SECURITY_ADMIN = "security_admin";
  private static final int SECRET_BYTES = 32;

  private final RecordService records;
  private final SecureRandom random = new SecureRandom();

  public OAuthClientController(RecordService records) {
    this.records = records;
  }

  public record SecretResult(
      @JsonProperty("client_id") String clientId,
      @JsonProperty("client_secret") String clientSecret) {}

  @PostMapping("/api/v1/oauth/clients/{sysId}/secret")
  public ResponseEntity<ApiResult<SecretResult>> issueSecret(@PathVariable UUID sysId) {
    AuthenticatedUser user =
        AuthenticatedUser.current()
            .orElseThrow(() ->
                new ApiException(
                    HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", Msg.of("server.auth.unauthorized")));
    RecordContext ctx = RecordContext.currentUser();
    // read ACL로 존재를 확인하고(없거나 못 보면 404), write ACL은 아래 빈 수정으로 확인한다
    RecordData client =
        records
            .get(ctx, OAuthClientStore.TABLE, sysId, DisplayMode.FALSE)
            .orElseThrow(RecordErrors::recordNotFound);
    if (!user.hasRole(SECURITY_ADMIN)) {
      throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", Msg.of("server.oauth.secretRole"));
    }
    records.update(ctx, OAuthClientStore.TABLE, sysId, Map.of(), null, false);

    byte[] bytes = new byte[SECRET_BYTES];
    random.nextBytes(bytes);
    String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    Map<String, Object> changes = new LinkedHashMap<>();
    changes.put("secret_hash", secret);
    changes.put("secret_issued_on", OffsetDateTime.now(ZoneOffset.UTC));
    // secret_hash·secret_issued_on은 읽기 전용이라 시스템 컨텍스트로 쓴다 (권한은 위에서 확인). 감사에는 값이 마스킹된다
    records.update(
        RecordContext.system(user.tenant(), user.userName()),
        OAuthClientStore.TABLE,
        sysId,
        changes,
        null,
        false);
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(ApiResult.of(new SecretResult((String) client.get("client_id"), secret)));
  }
}
