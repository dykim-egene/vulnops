package com.vulnops.platform.record;

import com.vulnops.common.Msg;

/** Table API {@code display_value} (P-10 §2) */
public enum DisplayMode {
  /** 값만 */
  FALSE,
  /** 참조·choice는 표시값 */
  TRUE,
  /** 값과 표시값 모두 */
  ALL;

  public static DisplayMode parse(String value) {
    if (value == null || value.isBlank() || "false".equals(value)) {
      return FALSE;
    }
    return switch (value) {
      case "true" -> TRUE;
      case "all" -> ALL;
      default ->
          throw RecordErrors.badRequest("INVALID_PARAMETER", Msg.of("server.record.displayValue"));
    };
  }
}
