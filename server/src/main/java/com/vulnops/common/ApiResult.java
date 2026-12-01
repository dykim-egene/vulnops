package com.vulnops.common;

/** 성공 응답 래퍼 {@code { "result": ... }} (api-contract.md). */
public record ApiResult<T>(T result) {

  public static <T> ApiResult<T> of(T result) {
    return new ApiResult<>(result);
  }
}
