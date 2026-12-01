# P-04: 인증·사용자·Role·작업그룹 (Impersonate 포함)

> 상태: APPROVED · 마일스톤: **M2(인증)** / M3(Role·Group·Impersonate) · 참조: ADR-001, P-01, `.claude/rules/security.md`, `.claude/rules/api-contract.md`

## 1. 목적
사용자가 테넌트에 로그인해 JWT를 받고, 이후 모든 요청의 테넌트·사용자·Role을 JWT로 결정한다.

## 2. 범위
- **M2**: 로그인/refresh/로그아웃/me, JWT 발급·검증, 로그인 실패 잠금, 테넌트 컨텍스트 연결, 운영자 로그인, 클라이언트 로그인 화면
- M3: Role 포함 관계, 그룹·그룹 Role, Impersonate, 사용자 관리 화면 (이 문서의 §8 — M3 착수 시 상세화)

## 3. 토큰 (M2)
| 항목 | 값 |
|---|---|
| 라이브러리 | `spring-boot-starter-oauth2-resource-server` (Nimbus JOSE) — 사용자 승인 2026-12-01 |
| Access token | JWT, 서명 RS256(Spring의 `NimbusJwtEncoder`). 유효 15분. 클라이언트 메모리에만 보관 |
| 클레임 | `iss=vulnops`, `aud=tenant` 또는 `aud=platform`, `sub`=user sys_id, `tenant`=tenant key, `user_name`, `jti`, `sid`(세션 id), `iat`, `exp` |
| Role | 토큰에 넣지 않음. 요청마다 `sys_user_has_role`에서 로드(테넌트·사용자별 짧은 캐시) → 권한 회수 즉시 반영 |
| Refresh token | 불투명 난수 256bit. httpOnly·Secure·SameSite=Strict 쿠키, Path=`/api/v1/auth`. 유효 8시간(서버 설정 `vulnops.auth.refresh-ttl`, 로그인 시점부터 절대 만료) |
| 저장 | `sys_user_session`(아래)에 SHA-256 해시만 |
| 회전 | refresh 때마다 새 토큰 발급 + 이전 토큰 폐기. **폐기된 토큰 재사용 감지 시 해당 세션 전체 폐기** |
| 서명 키 | `VULNOPS_JWT_PRIVATE_KEY`(PEM, .env / 운영은 SSM). local 프로필에서 미지정 시 기동 시 임시 키 생성 + 경고 로그 |

### sys_user_session (새 코어 테이블, Flyway + baseline 딕셔너리 갱신)
`user`(uuid), `refresh_hash`(varchar 64, unique), `previous_hash`(회전 직전 해시, 재사용 감지), `issued_on`, `expires_on`, `last_used_on`, `revoked_on`, `revoked_reason`, `client_ip`, `user_agent`(255자 절단) + 표준 컬럼. 운영 데이터(update_synch=false).

## 4. 로그인 흐름 (M2)
1. `POST /api/v1/auth/login` `{ tenant, user_name, password }`
2. tenant가 `platform_tenant`에 active로 존재해야 함. 없으면 **사용자 오류와 같은 401** (테넌트 존재 여부 노출 금지)
3. 해당 테넌트 컨텍스트로 `sys_user` 조회 → `active=true`, `locked_out=false`, `user_type=human` 확인
4. Argon2id 검증. 실패 시 `failed_attempts+1`, 시스템 속성 `vulnops.security.login.max_failed_attempts`(기본 5) 도달 시 `locked_out=true`, `locked_on=now()`. `vulnops.security.login.lockout_minutes`(기본 15) 경과 후 다음 로그인 시 자동 해제 (0이면 관리자 해제)
5. 성공 시 `failed_attempts=0`, 세션 생성 → `{ result: { access_token, expires_in, user: {sys_id, user_name, name, time_zone, language} } }` + refresh 쿠키
- 실패 응답은 원인과 무관하게 401 `INVALID_CREDENTIALS` 하나 (잠김·비활성 구분 노출 금지)
- 사용자 미존재 시에도 더미 해시 검증으로 응답 시간 균일화
- 같은 IP+tenant 로그인 시도 속도 제한: 분당 20회 (메모리, 단일 인스턴스)
- 로그에 비밀번호·토큰·요청 본문 출력 금지. 성공·실패는 user_name·tenant·IP만 기록

| Method | Path | 인증 | 설명 |
|---|---|---|---|
| POST | /api/v1/auth/login | 공개 | 로그인 |
| POST | /api/v1/auth/refresh | refresh 쿠키 | 토큰 회전 |
| POST | /api/v1/auth/logout | refresh 쿠키 | 세션 폐기 + 쿠키 삭제 |
| GET | /api/v1/auth/me | access | 현재 사용자·Role 목록 |
| POST | /api/platform/auth/login | 공개 | 운영자 로그인 (`platform_operator`, `aud=platform`, refresh 없음, 유효 15분) |
- 공개 경로는 SecurityConfig의 permitAll 목록에 추가 (`/api/v1/auth/login|refresh|logout`, `/api/platform/auth/login`)
- refresh·logout은 쿠키 기반이므로 `Origin` 헤더가 CORS 허용 목록에 있어야 함 (CSRF 방어)

## 5. 요청 처리 (M2)
- `JwtAuthenticationConverter`: `aud=tenant` 토큰 → `TenantContext(tenantKey)` + `UserContext(sysId, userName, roles)`. `/api/platform/**`는 `aud=platform`만 허용(`ROLE_PLATFORM_OPERATOR`), 테넌트 토큰으로 접근 불가. 반대도 불가
- 토큰의 `sid` 세션이 폐기됐으면 access token도 거부 (세션 상태 캐시 30초)
- 사용자가 비활성·잠김이면 다음 요청부터 401
- 테넌트 결정은 JWT 클레임만. 헤더·파라미터로 변경 불가

## 6. 클라이언트 (M2)
- `/login` 화면: tenant·사용자명·비밀번호. local 개발 시 tenant 기본값 `demo` (`VITE_DEFAULT_TENANT`)
- access token은 메모리(모듈 변수)에만. 새로고침 시 `/auth/refresh`로 복구
- API 클라이언트: 401 → refresh 1회 시도 → 실패 시 `/login?next=` 이동. 동시 401은 refresh 1회로 묶음
- 셸 사용자 메뉴의 로그아웃 연결, 사용자 표시를 `/auth/me`로 교체 (메뉴 데이터는 M5까지 fixture 유지)

## 7. 인수 조건 (M2)
- [x] demo 테넌트 admin 로그인 → access token, refresh 쿠키 발급
- [x] 비밀번호 5회 실패 → locked_out=true, 이후 올바른 비밀번호도 401 (응답 본문 동일)
- [x] 없는 테넌트·없는 사용자·틀린 비밀번호·잠김 → 모두 같은 401 응답
- [x] integration 사용자 UI 로그인 → 401
- [x] refresh 회전 후 이전 refresh 재사용 → 401 + 해당 세션 폐기
- [x] 로그아웃 후 access token(같은 sid) → 401
- [x] 테넌트 A 토큰으로 `/api/platform/**` → 403, 운영자 토큰으로 `/api/v1/table/**` → 403
- [x] 위조·만료·다른 키 서명 토큰 → 401
- [x] 로그 출력에 비밀번호·토큰 문자열이 없음 (테스트에서 로그 캡처 검사)
- [x] 클라이언트: 로그인 → 셸 진입, 새로고침 유지, 로그아웃 → /login (RTL + MSW)

## 8. M3 범위 (착수 시 상세화)
- Role 포함 관계(`sys_user_role_contains`) 전개, 그룹 Role 상속, `elevated_privilege` Role의 명시적 활성화
- Impersonate: admin만, 감사 기록, impersonate 중 elevated 불가
- 사용자·그룹 관리 화면은 M5 범용 폼 사용

## 9. 범위 밖
- SSO(SAML/OIDC), MFA, 비밀번호 재설정 메일(P-12 이후), 다중 인스턴스 속도 제한

## 10. 결정 로그
- 2026-12-01: 초안. JWT 라이브러리 = Spring OAuth2 Resource Server(Nimbus), 로그인 시 테넌트는 요청 본문, Access(15분)+Refresh(회전, httpOnly 쿠키, `sys_user_session`) (사용자 승인)
- 2026-12-01: spec 승인 (사용자). JWT RS256, 키는 `VULNOPS_JWT_PRIVATE_KEY`, local 미지정 시 임시 키
- 2026-12-01: M2 구현 시 결정
  - 잠금: 기존 baseline 시스템 속성(`vulnops.security.login.max_failed_attempts`/`lockout_minutes`)을 사용. 자동 해제를 위해 `sys_user.locked_on` 컬럼 추가
  - refresh token 형식 `{tenant}.{base64url 256bit}`: refresh 요청에는 JWT가 없으므로 테넌트 스키마를 찾기 위해 앞에 tenant를 둔다 (해시는 전체 문자열). 재사용 감지는 `previous_hash`(직전 1개)로, 그보다 오래된 토큰은 단순 401
  - 세션 만료는 로그인 시점부터 8시간 절대 만료 (refresh로 연장하지 않음)
  - 로그인 기록(실패 횟수·잠금·마지막 로그인)은 임시 직접 SQL이며 표준 컬럼(sys_updated_*, sys_mod_count)을 바꾸지 않는다 → P-03 §9 전환 대상
  - 테넌트 Role은 Spring 권한으로 섞지 않는다: 테넌트 토큰은 `ROLE_TENANT_USER`, 운영자는 `ROLE_PLATFORM_OPERATOR`만. Role은 `AuthenticatedUser.roles()`로 ACL 엔진이 판단
  - 운영자: refresh 없음, 5회 실패 잠금(해제는 DB 운영 작업), 요청마다 활성 여부 확인
  - 로그인 속도 제한 초과는 429 `TOO_MANY_REQUESTS`. 클라이언트 IP는 `remoteAddr`(프록시 헤더 신뢰는 M10에서 결정)
  - `.env`의 `VULNOPS_JWT_SECRET`은 `VULNOPS_JWT_PRIVATE_KEY`(RS256 PEM)로 교체. compose는 비어 있으면 local 임시 키
  - 클라이언트: axios 대신 fetch 래퍼(`api/http.ts`) — 새 라이브러리 불필요. 테스트용 MSW 3.0.8 추가 (사용자 승인)
