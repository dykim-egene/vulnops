package com.vulnops.platform.mail;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import com.vulnops.common.Msg;
import com.vulnops.platform.record.RecordData;
import com.vulnops.platform.record.RecordErrors;
import com.vulnops.platform.record.pipeline.Operation;
import com.vulnops.platform.record.pipeline.SchemaWriteHook;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 메일 설정의 저장 규칙 (P-12 §B.1). 차단 IP는 DNS가 바뀔 수 있어 저장할 때가 아니라 연결할 때 검사한다. */
@Component
class MailAccountWriteHook implements SchemaWriteHook {

  private static final Set<Integer> PORTS = Set.of(465, 587, 2525);
  private static final int MAX_PORT = 65_535;
  private static final Pattern HOST =
      Pattern.compile("^[A-Za-z0-9]([A-Za-z0-9.-]{0,252}[A-Za-z0-9])?$");

  /** 바꾸면 저장된 비밀번호가 다른 서버로 갈 수 있는 필드 */
  private static final List<String> CONNECTION = List.of("host", "port", "security", "username");

  private final MailProperties props;

  MailAccountWriteHook(MailProperties props) {
    this.props = props;
  }

  @Override
  public boolean supports(String table) {
    return MailSettings.TABLE.equals(table);
  }

  @Override
  public void beforeSave(Event e) {
    if (e.operation() != Operation.WRITE) {
      throw new ApiException(
          HttpStatus.CONFLICT, "MAIL_ACCOUNT_SINGLE", Msg.of("server.mail.singleAccount"));
    }
    RecordData r = e.current();
    List<FieldError> errors = new ArrayList<>();
    for (String f : List.of("test_address", "reply_to", "from_address")) {
      String v = str(r.get(f));
      if (!v.isEmpty() && !MailAddresses.valid(v)) {
        errors.add(new FieldError(f, Msg.of("server.mail.address")));
      }
    }
    if (!str(r.get("from_name")).equals(MailAddresses.line(str(r.get("from_name")), 100))) {
      errors.add(new FieldError("from_name", Msg.of("server.mail.oneLine")));
    }
    if (!str(r.get("host")).isEmpty() && !HOST.matcher(str(r.get("host"))).matches()) {
      errors.add(new FieldError("host", Msg.of("server.mail.host")));
    }
    if (r.get("port") instanceof Number n && !portAllowed(n.intValue())) {
      errors.add(new FieldError("port", Msg.of("server.mail.port")));
    }
    if ("own".equals(r.get("server"))) {
      for (String f : List.of("host", "port", "from_address")) {
        if (str(r.get(f)).isEmpty()) {
          errors.add(new FieldError(f, Msg.of("server.field.required")));
        }
      }
    }
    // 비밀 필드는 이번 요청에 들어 있을 때만 값이 있다
    boolean moved =
        CONNECTION.stream().anyMatch(f -> !Objects.equals(e.previous().get(f), r.get(f)));
    if (moved && !str(r.get("username")).isEmpty() && str(r.get("password")).isEmpty()) {
      errors.add(new FieldError("password", Msg.of("server.mail.passwordAgain")));
    }
    if (!errors.isEmpty()) {
      throw RecordErrors.validation(errors);
    }
  }

  private boolean portAllowed(int port) {
    return props.allowPrivateNetworks() ? port > 0 && port <= MAX_PORT : PORTS.contains(port);
  }

  private static String str(Object v) {
    return v == null ? "" : v.toString().trim();
  }
}
