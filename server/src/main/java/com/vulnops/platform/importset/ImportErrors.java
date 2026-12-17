package com.vulnops.platform.importset;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import org.springframework.http.HttpStatus;

/** 데이터 가져오기 오류 (P-14 §8) */
final class ImportErrors {

  private ImportErrors() {}

  static ApiException parse(Msg message) {
    return new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_PARSE_ERROR", message);
  }

  static ApiException limit(Msg message) {
    return new ApiException(HttpStatus.BAD_REQUEST, "IMPORT_LIMIT_EXCEEDED", message);
  }

  static ApiException tooLarge(int maxMb) {
    return new ApiException(
        HttpStatus.CONTENT_TOO_LARGE,
        "IMPORT_FILE_TOO_LARGE",
        Msg.of("server.import.fileTooLarge", maxMb));
  }

  /** 없는 정의, 비활성 정의, Role이 없는 정의의 응답은 같다 */
  static ApiException sourceNotFound() {
    return new ApiException(
        HttpStatus.NOT_FOUND, "IMPORT_SOURCE_NOT_FOUND", Msg.of("server.import.sourceNotFound"));
  }

  /** 없는 가져오기와 남의 가져오기의 응답은 같다 */
  static ApiException setNotFound() {
    return new ApiException(
        HttpStatus.NOT_FOUND, "IMPORT_SET_NOT_FOUND", Msg.of("server.import.setNotFound"));
  }
}
