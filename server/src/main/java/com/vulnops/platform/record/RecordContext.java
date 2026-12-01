package com.vulnops.platform.record;

import com.vulnops.common.ApiException;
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
 */
public record RecordContext(
    TenantKey tenant, UUID userSysId, String userName, Set<String> roles, boolean system) {

  public static final String SYSTEM_USER = "system";

  /** 현재 요청 사용자. 테넌트 사용자 인증이 없으면 401. */
  public static RecordContext currentUser() {
    AuthenticatedUser user =
        AuthenticatedUser.current()
            .orElseThrow(
                () -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Unauthorized"));
    return new RecordContext(
        user.tenant(), user.userSysId(), user.userName(), Set.copyOf(user.roles()), false);
  }

  /** 서버 내부 작업용. 컨트롤러·스크립트 API에서 호출하지 않는다. */
  public static RecordContext system(TenantKey tenant) {
    return new RecordContext(tenant, null, SYSTEM_USER, Set.of(), true);
  }

  public boolean hasRole(String role) {
    return roles.contains(role);
  }

  /** sys_created_by / sys_updated_by 값 */
  public String actor() {
    return userName;
  }
}
