package com.vulnops.platform.record;

import com.vulnops.common.ApiException;
import com.vulnops.common.ApiException.FieldError;
import java.util.List;
import org.springframework.http.HttpStatus;

/** 레코드 엔진 오류 (api-contract.md 에러 코드). */
public final class RecordErrors {

  private RecordErrors() {}

  public static ApiException tableNotFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "TABLE_NOT_FOUND", "Table not found");
  }

  public static ApiException recordNotFound() {
    return new ApiException(HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND", "Record not found");
  }

  public static ApiException forbidden() {
    return new ApiException(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Access denied");
  }

  /** 필드 ACL 거부 (P-05 §3.4): errors[].field에 거부된 필드 */
  public static ApiException forbiddenFields(List<String> fields) {
    return new ApiException(
        HttpStatus.FORBIDDEN,
        "ACCESS_DENIED",
        "Access denied",
        fields.stream().map(f -> new FieldError(f, "이 필드에 대한 권한이 없습니다")).toList());
  }

  public static ApiException modCountConflict() {
    return new ApiException(
        HttpStatus.CONFLICT, "MOD_COUNT_CONFLICT", "Record was changed by another update");
  }

  public static ApiException validation(List<FieldError> errors) {
    return new ApiException(
        HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Validation failed", errors);
  }

  public static ApiException invalidQuery(String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", message);
  }

  public static ApiException badRequest(String code, String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, code, message);
  }
}
