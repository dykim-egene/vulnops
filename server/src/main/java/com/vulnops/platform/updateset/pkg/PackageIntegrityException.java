package com.vulnops.platform.updateset.pkg;

/** 패키지 형식·체크섬·의존성·대상 스키마 검증 실패. 적용 전에 던지며, 이미 시작된 적용은 트랜잭션 롤백된다. */
public class PackageIntegrityException extends RuntimeException {

  public PackageIntegrityException(String message) {
    super(message);
  }
}
