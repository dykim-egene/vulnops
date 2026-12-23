package com.vulnops.platform.record;

import com.vulnops.common.ApiException;
import com.vulnops.common.Msg;
import com.vulnops.platform.security.auth.AuthenticatedUser;
import com.vulnops.tenant.TenantKey;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * 레코드 엔진 호출의 실행 컨텍스트 (P-03 §3). 테넌트는 JWT에서 온 {@link AuthenticatedUser}로만 정해진다.
 *
 * <p>{@code system=true}는 서버 내부 전용 (로그인 처리, Package Loader, 기동 작업). 외부 입력·스크립트로 만들 수 없도록 생성 메서드를
 * 구분한다.
 *
 * @param impersonatorName Impersonate 중이면 실제 사용자 이름 (감사 reason, P-04 §8.3), 아니면 null
 * @param language 사용자 언어 (P-19 §2). null이면 테넌트 기본 언어
 * @param timeZone 사용자 시간대 (P-19 §4.1, 표시값에만 쓴다). null이면 테넌트 기본 시간대
 */
public record RecordContext(
    TenantKey tenant,
    UUID userSysId,
    String userName,
    Set<String> roles,
    boolean system,
    CaptureMode captureMode,
    boolean packageApply,
    String impersonatorName,
    String language,
    String timeZone) {

  public static final String SYSTEM_USER = "system";

  /** 패키지가 쓴 레코드의 sys_created_by/sys_updated_by. 이 값이 아니면 테넌트가 수정한 레코드로 본다 (P-01). */
  public static final String PACKAGE_USER = "system:package";

  /** Update Set 캡처 방식 (P-03 §8) */
  public enum CaptureMode {
    /** 현재 Update Set에 기록 */
    CURRENT,
    /** 기록하지 않음 (Package Loader 적용 등) */
    NONE
  }

  /** 현재 요청 사용자. 테넌트 사용자 인증이 없으면 401. */
  public static RecordContext currentUser() {
    AuthenticatedUser user =
        AuthenticatedUser.current()
            .orElseThrow(() ->
                new ApiException(
                    HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", Msg.of("server.auth.unauthorized")));
    return new RecordContext(
        user.tenant(),
        user.userSysId(),
        user.userName(),
        Set.copyOf(user.roles()),
        false,
        CaptureMode.CURRENT,
        false,
        user.impersonating() ? user.impersonator().userName() : null,
        user.language(),
        user.timeZone());
  }

  /** 서버 내부 작업용. 컨트롤러·스크립트 API에서 호출하지 않는다. */
  public static RecordContext system(TenantKey tenant) {
    return system(tenant, SYSTEM_USER);
  }

  /** 서버 내부 작업용 (작성자 이름 지정, 예: {@code system:provisioner}). */
  public static RecordContext system(TenantKey tenant, String actor) {
    return new RecordContext(
        tenant, null, actor, Set.of(), true, CaptureMode.CURRENT, false, null, null, null);
  }

  /**
   * Package Loader 적용 (P-03 §9): system 권한, Update Set 캡처 없음, 작성자 {@value #PACKAGE_USER}. {@code
   * sys_policy} 입력을 받는 유일한 컨텍스트다.
   */
  public static RecordContext packageLoader(TenantKey tenant) {
    return new RecordContext(
        tenant, null, PACKAGE_USER, Set.of(), true, CaptureMode.NONE, true, null, null, null);
  }

  /**
   * 사용자 작업에 딸린 서버 내부 쓰기 (예: 테이블 생성 시 표준 필드 딕셔너리). system 권한으로 실행하되 사용자·캡처 방식은 유지해서 같은 Update Set에
   * 기록된다.
   */
  public RecordContext elevated() {
    return new RecordContext(
        tenant,
        userSysId,
        userName,
        roles,
        true,
        captureMode,
        packageApply,
        impersonatorName,
        language,
        timeZone);
  }

  /** 언어만 바꾼 컨텍스트. 활성 언어가 아니면 번역할 때 테넌트 기본 언어를 쓴다 (P-19) */
  public RecordContext withLanguage(String lang) {
    return new RecordContext(
        tenant,
        userSysId,
        userName,
        roles,
        system,
        captureMode,
        packageApply,
        impersonatorName,
        lang,
        timeZone);
  }

  /** 캡처 방식만 바꾼 컨텍스트 */
  public RecordContext withCaptureMode(CaptureMode mode) {
    return new RecordContext(
        tenant,
        userSysId,
        userName,
        roles,
        system,
        mode,
        packageApply,
        impersonatorName,
        language,
        timeZone);
  }

  public boolean hasRole(String role) {
    return roles.contains(role);
  }

  /** sys_created_by / sys_updated_by 값 */
  public String actor() {
    return userName;
  }
}
