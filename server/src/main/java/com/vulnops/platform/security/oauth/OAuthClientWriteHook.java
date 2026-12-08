package com.vulnops.platform.security.oauth;

import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.InvalidValueException;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * {@code sys_oauth_client} 저장 규칙 (P-10 §5.2): insert 시 client_id 생성({@code {tenant}.{난수}}), 연계 사용자만
 * 지정, token_ttl·rate_limit 범위, allowed_ips 형식. 오류는 400 {@code errors[].field}.
 */
@Component
public class OAuthClientWriteHook implements SchemaWriteHook {

  static final int MIN_TTL = 60;
  static final int MAX_TTL = 3600;
  static final int MAX_RATE = 100_000;
  private static final int CLIENT_ID_BYTES = 16;

  private final SecureRandom random = new SecureRandom();

  @Override
  public boolean supports(String table) {
    return OAuthClientStore.TABLE.equals(table);
  }

  /** client_id는 서버가 정한다. 입력값(시스템 컨텍스트 포함)은 덮어쓴다 — 테넌트 접두어가 틀리면 토큰 요청이 다른 테넌트로 갈 수 있다. */
  @Override
  public void beforeValidate(Event e) {
    byte[] bytes = new byte[CLIENT_ID_BYTES];
    random.nextBytes(bytes);
    e.current()
        .put(
            "client_id",
            e.ctx().tenant().value()
                + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() == Operation.DELETE) {
      return;
    }
    RecordData r = e.current();
    if (e.previous() != null
        && !String.valueOf(e.previous().get("client_id")).equals(r.get("client_id"))) {
      throw RecordErrors.validation(
          List.of(new FieldError("client_id", Msg.of("server.oauth.clientIdImmutable"))));
    }
    List<FieldError> errors = new ArrayList<>();
    if (r.get("user") instanceof UUID user && !integrationUser(e, user)) {
      errors.add(new FieldError("user", Msg.of("server.oauth.userType")));
    }
    if (r.get("token_ttl") instanceof Number ttl
        && (ttl.intValue() < MIN_TTL || ttl.intValue() > MAX_TTL)) {
      errors.add(new FieldError("token_ttl", Msg.of("server.oauth.tokenTtl", MIN_TTL, MAX_TTL)));
    }
    if (r.get("rate_limit_per_minute") instanceof Number rate
        && (rate.intValue() < 1 || rate.intValue() > MAX_RATE)) {
      errors.add(new FieldError("rate_limit_per_minute", Msg.of("server.field.range", MAX_RATE)));
    }
    try {
      IpAllowList.parse((String) r.get("allowed_ips"));
    } catch (InvalidValueException ex) {
      errors.add(new FieldError("allowed_ips", ex.msg()));
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private static boolean integrationUser(Event e, UUID user) {
    return e.jdbc()
        .sql("SELECT user_type FROM sys_user WHERE sys_id = ?")
        .param(user)
        .query(String.class)
        .optional()
        .map(OAuthClientStore.INTEGRATION::equals)
        .orElse(true); // 없는 참조는 딕셔너리 검증이 400으로 처리한다
  }
}
