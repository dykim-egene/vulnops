package com.vulnops.platform.script.api;

import com.vulnops.platform.rest.outbound.RestMessageService;
import java.util.List;
import java.util.Locale;
import org.graalvm.polyglot.HostAccess;

/**
 * {@code RestMessage.execute()} 결과 (P-10 §6.6). 읽기 전용이며 요청 정보·자격증명은 담지 않는다. prelude가 JS 객체로 감싼다.
 */
public final class OutboundResponseHandle {

  private final RestMessageService.Result result;

  OutboundResponseHandle(RestMessageService.Result result) {
    this.result = result;
  }

  @HostAccess.Export
  public int status() {
    return result.status();
  }

  @HostAccess.Export
  public String body() {
    return result.body();
  }

  /** 같은 이름이 여러 개면 쉼표로 잇는다. 없으면 null */
  @HostAccess.Export
  public String header(String name) {
    if (name == null) {
      return null;
    }
    List<String> values = result.headers().get(name.toLowerCase(Locale.ROOT));
    return values == null || values.isEmpty() ? null : String.join(", ", values);
  }

  @HostAccess.Export
  public boolean haveError() {
    return result.errorCode() != null;
  }

  @HostAccess.Export
  public String errorCode() {
    return result.errorCode();
  }

  @HostAccess.Export
  public String errorMessage() {
    return result.errorMessage();
  }
}
