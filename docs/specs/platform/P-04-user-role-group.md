# P-04: 인증·사용자·Role·작업그룹 (Impersonate 포함)

> 상태: APPROVED · 마일스톤: **M2(인증)** / M3(Role·Group·Impersonate) / M7.6(고객 주소 §11) · 참조: ADR-001, P-01, `.claude/rules/security.md`, `.claude/rules/api-contract.md`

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

## 8. M3 범위 — Role·그룹·Elevate·Impersonate
### 8.1 유효 Role 계산 (요청마다, 캐시)
1. 직접 부여: `sys_user_has_role(user)` (granted_by=null 수동 부여)
2. 그룹: 사용자가 속한 활성 그룹(`sys_user_grmember` → `sys_user_group.active=true`)의 `sys_group_has_role`. 그룹 `parent` 체인을 따라 상위 그룹의 Role 중 `inherits=true`인 것도 하위 그룹 구성원에게 적용 (깊이 최대 10, 순환 무시)
3. 포함: 1·2의 Role에서 `sys_user_role_contains`를 재귀 전개 (순환은 방문 집합으로 차단, 깊이 최대 10)
4. `elevated_privilege=true` Role은 **세션에서 활성화한 경우에만** 포함 (8.2)
- 구현: 재귀 CTE 한 번 + 테넌트·사용자·세션 키 캐시 30초. Role·포함·그룹·멤버·그룹 Role 테이블이 바뀌면(RecordService 커밋 후) 해당 테넌트 캐시 전체 무효화 → 회수 즉시 반영
- 그룹 Role을 `sys_user_has_role`에 물리 복제(materialize)하지 않는다. `inherited`/`granted_by` 컬럼은 현재 사용하지 않음 (결정 로그)
- `/api/v1/auth/me`의 `roles`는 유효 Role 목록 + `elevated_roles`(활성화 가능한 것, 활성 여부)

### 8.2 Elevated Role
- 유효 Role 계산 시 elevated Role을 보유했어도 기본 비활성. `POST /api/v1/auth/elevate {roles:[...]}`로 현재 세션에서 활성화, `DELETE /api/v1/auth/elevate`로 해제
- 저장: `sys_user_session.elevated_roles`(text[], Flyway 추가). 세션 종료·refresh 만료 시 함께 소멸. 보유하지 않은 Role 요청 → 403 `ROLE_NOT_GRANTED`
- 활성화·해제는 `sys_audit`(P-11)에 기록 (`tablename=sys_user_session`, `fieldname=elevated_roles`)
- baseline의 `security_admin`이 대상. ACL 테이블(`sys_security_acl*`) 쓰기는 M3부터 `security_admin` 필요 (P-05 baseline 변경)

### 8.3 Impersonate
- `POST /api/v1/auth/impersonate {user}`: 요청자 실제 Role에 `admin` 필요(이미 impersonate 중이면 400 `ALREADY_IMPERSONATING`). 대상은 활성·비잠금·`user_type=human`이어야 함, 대상이 자기 자신이면 400
- 세션에 `impersonated_user`(uuid, Flyway 추가) 저장 → 새 access token 발급: `sub`=대상, `act={"sub": 원래 사용자}`(RFC 8693), 같은 `sid`. refresh 시에도 세션의 impersonate 상태를 유지
- impersonate 중: 대상 사용자의 유효 Role로 동작, **elevated 활성화 불가**(403), 다시 impersonate 불가, 감사·`sys_updated_by`는 대상 사용자 이름 + 감사 `reason`에 `impersonated by {원래 user_name}`
- 언어: 대상 사용자의 언어로 시작하고, 가장 중에 바꾸면 그 가장에만 적용한다 (P-19 §2.1)
- `POST /api/v1/auth/impersonate/end`: 원래 사용자 토큰 재발급. 시작·종료는 `sys_audit`에 기록
- 클라이언트: 사용자 메뉴에 "사용자 가장"(admin만 표시) + impersonate 중 상단바 배너와 "가장 종료"

| Method | Path | 권한 |
|---|---|---|
| POST/DELETE | /api/v1/auth/elevate | access token (해당 Role 보유) |
| POST | /api/v1/auth/impersonate | 실제 사용자 admin |
| POST | /api/v1/auth/impersonate/end | impersonate 중인 세션 |

### 8.4 관리 화면
- 사용자·그룹·Role 관리 화면은 M5 범용 List/Form 사용. M3는 Table API(ACL 적용)로만 관리

### 8.5 인수 조건 (M3)
- [x] 그룹 Role이 구성원에게 적용, 멤버 삭제 후 다음 요청부터 미적용
- [x] 상위 그룹 Role(inherits=true)이 하위 그룹 구성원에게 적용, false면 미적용
- [x] Role 포함 전개(admin → itil 등), 순환 포함이 있어도 오류·무한루프 없음
- [ ] elevated Role 보유자도 활성화 전에는 `security_admin` ACL 통과 못 함, 활성화 후 통과 (유효 Role 반영은 완료, ACL 판정은 P-05에서 검증)
- [x] admin이 impersonate → 대상 권한으로 Table API 결과가 바뀜, 감사 reason 기록, 종료 후 원래 권한 (감사는 P-11 `AuditTests`)
- [x] admin 아닌 사용자의 impersonate → 403, impersonate 중 elevate → 403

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
  - (2026-12-02) 운영자 생성 경로: local 프로필 부트스트랩(`vulnops.platform.bootstrap-operator`, `VULNOPS_BOOTSTRAP_OPERATOR_PASSWORD`). 같은 `user_name`이 없을 때만 생성하고 비밀번호는 덮어쓰지 않음, 비어 있으면 건너뜀, 12자 미만이면 기동 중단. 기본(운영) 설정은 비활성 — DEV/PROD 운영자 생성 경로는 M10에서 결정
  - 로그인 속도 제한 초과는 429 `TOO_MANY_REQUESTS`. 클라이언트 IP는 `remoteAddr`(프록시 헤더 신뢰는 M10에서 결정)
  - `.env`의 `VULNOPS_JWT_SECRET`은 `VULNOPS_JWT_PRIVATE_KEY`(RS256 PEM)로 교체. compose는 비어 있으면 local 임시 키
  - 클라이언트: axios 대신 fetch 래퍼(`api/http.ts`) — 새 라이브러리 불필요. 테스트용 MSW 3.0.8 추가 (사용자 승인)
- 2026-12-01: §8(M3) 상세화·승인 (사용자). 유효 Role은 요청 시 재귀 CTE로 계산(그룹 Role 물리 복제 안 함, `sys_user_has_role.inherited/granted_by` 미사용), elevated Role은 세션 단위 활성화(`sys_user_session.elevated_roles`), Impersonate는 같은 세션에 `impersonated_user` + JWT `act` 클레임
- 2026-12-01: §8 구현 시 결정
  - `sys_user_session.elevated_roles`는 쉼표 구분 varchar(1000) (딕셔너리에 배열 타입이 없음). baseline-core 1.3.0
  - 가장 중 요청마다 실제 사용자가 여전히 admin인지 확인, 아니면 401. 가장 중인 세션의 이전 토큰(sub=실제 사용자)은 sub 불일치로 401
  - 가장 대상이 없거나 사용 불가 → 400 `INVALID_TARGET`, 가장 중 elevate → 403 `IMPERSONATING`, 가장 아닌데 end → 400 `NOT_IMPERSONATING`
  - Role 캐시 무효화: RecordService 쓰기 경로 8단계에 `RecordCommitListener`(커밋 후, 상속 체인 전체 테이블 기준) 추가. `sys_user` 변경도 테넌트 캐시 무효화
  - elevate·impersonate 감사는 P-11 구현 시 연결 (현재는 INFO 로그: tenant·user_name만)
- 2026-12-01: P-11 §A 구현으로 elevate·impersonate 시작/종료를 sys_audit(`tablename=sys_user_session`, operation=event)에 기록. INFO 로그는 유지
  - 클라이언트: 가장 대상은 사용자 ID 입력 → Table API로 sys_id 조회 (사용자 선택 위젯은 M5 참조 필드)
- 2026-12-08: §11(M7.6) 승인·구현 (사용자). 화면은 공개 API `GET /api/v1/auth/site`로 고객 이름을 얻음, 주소 불일치는 기존 인증 실패와 같은 응답, Explorer는 검사 예외 없이 `Host`를 고객 주소로 보냄(Apache HttpClient 5), 새 키 규칙은 `TenantProvisioner`에서 검사
  - 주소 비교는 `TenantSite` 한 곳. 현재 요청을 알 수 없으면 거부한다
  - Vite 개발 프록시도 nginx처럼 브라우저의 `Host`를 그대로 보낸다(`changeOrigin: false`). 바뀐 `Host`로는 고객 주소를 알 수 없다

## 11. M7.6 고객 주소 (ADR-008 결정 4)
> 상태: APPROVED (2026-12-08 사용자 승인)

### 11.1 설정
- `vulnops.site.base-domain` (`VULNOPS_BASE_DOMAIN`): 환경 도메인. 예) 운영 `vulnops.example`, 개발 `dev.vulnops.example`
- 비어 있으면(기본값) 주소 검사를 하지 않고 로그인 화면에서 테넌트를 입력한다
- 소문자 호스트 이름만 허용. 프로토콜·포트·경로·와일드카드가 들어 있으면 기동 중단
- 로컬 시험: `VULNOPS_BASE_DOMAIN=localhost`로 두고 `http://demo.localhost:5173` 접속. refresh의 Origin 검사는 M10까지 정확 일치이므로 `VULNOPS_CORS_ALLOWED_ORIGINS`에도 이 주소를 넣는다

### 11.2 주소 해석
- `Host`가 `{고객}.{환경 도메인}`이고 `{고객}`이 11.5의 새 키 규칙에 맞으며 예약어가 아니면 고객 주소다. 포트와 대소문자는 무시한다
- 점이 더 있는 주소(`acme.dev.vulnops.example`을 운영 환경에 보낸 경우), 환경 도메인 자체, IP는 고객 주소가 아니다
- DB를 조회하지 않는다. 없는 고객의 주소도 같은 방식으로 해석되어 테넌트 존재 여부가 드러나지 않는다
- `X-Forwarded-Host`와 `Forwarded`는 쓰지 않는다
- **데이터 테넌트는 계속 JWT로만 정한다.** 주소는 거부에만 쓴다

### 11.3 검사와 오류 응답 (환경 도메인이 있을 때만)
| 요청 | 비교 대상 | 다를 때 |
|---|---|---|
| `/api/v1/**`, `/oauth/**` | 고객 주소인지 | 404 `UNKNOWN_HOST` (인증보다 먼저) |
| `POST /api/v1/auth/login` | 본문 `tenant` | 401 `INVALID_CREDENTIALS`. 실패 횟수를 올리지 않음 |
| `POST /api/v1/auth/refresh` | refresh token의 테넌트 | 401 `INVALID_CREDENTIALS`. 회전·세션 폐기 없음 |
| `POST /api/v1/auth/logout` | refresh token의 테넌트 | 204, 쿠키만 삭제. 세션은 폐기하지 않음 |
| `POST /oauth/token` | `client_id`의 테넌트 | 401 `invalid_client`. secret을 검증하지 않음 |
| Bearer 토큰 요청(세션·OAuth 모두) | JWT `tenant` | 401. 세션·사용자 조회 전에 거부 |
- 불일치는 새 오류 코드 없이 기존 인증 실패와 같은 응답을 쓴다
- 로그인·토큰 발급의 속도 제한은 불일치 요청에도 적용한다
- `/actuator/**`는 검사하지 않는다 (상태 확인은 IP로 들어온다). `/api/platform/**`의 주소 제한은 M10

### 11.4 Explorer 자기 호출
- 계속 `127.0.0.1:{port}`로 연결하되 `Host`를 `{호출자 JWT의 테넌트}.{환경 도메인}`으로 보낸다. 검사를 건너뛰는 예외를 만들지 않아 실제 호출과 같은 경로를 지난다
- JDK `HttpClient`는 `Host` 지정을 막으므로 이미 쓰고 있는 Apache HttpClient 5로 바꾼다 (새 라이브러리 없음)
- 사용자가 `Host`를 지정하지 못하는 규칙(P-10 §4.3)은 그대로다

### 11.5 새 테넌트 키
- 새 테넌트는 `^[a-z][a-z0-9]{1,29}$`만 허용하고 예약어는 거부한다 → 400 `INVALID_TENANT_KEY`
- 예약어: `dev`, `int`, `stg`, `prod`, `ops`, `www`, `api`, `app`, `admin`, `platform`, `portal`, `status`, `mail`, `smtp`, `auth`, `login`, `sso`, `cdn`, `static`, `assets`, `docs`, `help`, `support`, `localhost`
- 검사 위치는 `TenantProvisioner`(운영자 API와 기본 테넌트 생성이 함께 지나는 곳). 환경 도메인 설정과 관계없이 적용한다
- 이미 등록된 키는 `_`가 있어도 계속 동작하고, 생성에 실패한 테넌트의 재시도도 허용한다. `TenantKey` 형식과 DB 제약은 바꾸지 않는다
- 환경 도메인이 있는데 주소로 쓸 수 없는 키의 활성 테넌트가 있으면 기동 시 경고 로그를 남긴다

### 11.6 클라이언트
- `GET /api/v1/auth/site` (공개, DB 조회 없음) → `{ result: { tenant: "acme" } }`. 환경 도메인이 없으면 `tenant: null`
  - 환경 도메인 설정을 서버 한 곳에만 두기 위한 API. 화면 빌드는 모든 환경에서 같다
- `tenant`가 있으면 입력란 대신 고객 이름을 글자로 보여 주고 그 값으로 로그인한다. `null`이면 지금처럼 입력한다
- 404 `UNKNOWN_HOST`면 로그인 폼 대신 "주소를 확인하세요" 안내를 보여 준다. 그 밖의 실패는 "서버에 연결할 수 없음"과 다시 시도 버튼
- 로그인 API의 본문 형식은 바꾸지 않는다

### 11.7 인수 조건
- [x] 고객 주소에서 테넌트 입력 없이 로그인
- [x] 주소와 테넌트가 다른 로그인·refresh·OAuth 토큰·세션 토큰 API·OAuth 토큰 API → 거부. 거부된 refresh token과 access token은 올바른 주소에서 계속 유효
- [x] 거부된 로그인은 `failed_attempts`를 올리지 않음
- [x] 고객 주소가 아닌 Host(환경 도메인 자체, 하위 단계가 더 있는 주소, IP, 예약어) → 404. `/actuator/health`는 200
- [x] 같은 주소에서 응답 데이터는 JWT의 테넌트 것이며 `X-Forwarded-Host`로 결과가 바뀌지 않음
- [x] 환경 도메인이 있을 때 Explorer 실행(본인, OAuth client 대행)과 테스트 컬렉션 실행 성공
- [x] 새 키의 `_`·예약어 거부, 기존 `_` 키 테넌트의 업그레이드·재시도 동작
- [x] 환경 도메인이 없으면 기존 동작 그대로 (기존 테스트 통과)
- [x] 로그인 화면: 고객 이름 표시 / 입력 / 잘못된 주소 / 연결 실패 (RTL + MSW)

### 11.8 범위 밖
- 신뢰 프록시 처리, 같은 주소 Origin 검사, 고객 주소의 운영자 API 차단 (M10)
