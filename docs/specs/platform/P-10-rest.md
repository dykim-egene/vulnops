# P-10: REST — Table API, Scripted REST, REST API Explorer, Outbound, 연계 인증

> 상태: APPROVED (M7, 2026-12-04) · 마일스톤: M2(Table API) / M7.1 Scripted REST · M7.2 OAuth(§5, DONE) · M7.3 Outbound·자격증명·원격 Update Set · M7.4 Explorer·OpenAPI · 참조: `.claude/rules/api-contract.md`, P-05(ACL), P-06(스크립트), `docs/platform/server-script-api.md`

## 1. 목적
- 모든 테이블 데이터(코어·앱·사용자 정의)를 REST로 C/R/U/D 할 수 있게 한다.
- 타 시스템 연계용 API를 관리자가 스크립트로 만들고, 플랫폼 안에서 테스트할 수 있게 한다.

## 2. Table API (M2, 자동 제공)
| Method | Path | 설명 |
|---|---|---|
| GET | /api/v1/table/{table} | 목록 |
| GET | /api/v1/table/{table}/{sys_id} | 단건 |
| POST | /api/v1/table/{table} | 생성 |
| PATCH | /api/v1/table/{table}/{sys_id} | 부분 수정 (`If-Match: {sys_mod_count}` 권장) |
| PUT | /api/v1/table/{table}/{sys_id} | 전체 수정 |
| DELETE | /api/v1/table/{table}/{sys_id} | 삭제 |
| GET | /api/v1/stats/{table} | 집계 (`count`, `group_by`, `sum/avg` 필드) |
| GET | /api/v1/openapi/table/{table} | 딕셔너리 기반 OpenAPI 문서 자동 생성 |

쿼리 파라미터
| 이름 | 설명 |
|---|---|
| query | Encoded Query (`severity=CRITICAL^stateIN1,2^ORDERBYDESCsys_created_on`) |
| fields | 반환 필드 목록 |
| limit / offset | 기본 20 / 최대 1000 |
| display_value | `false`(값) / `true`(표시값) / `all`(둘 다) |
| exclude_reference_link | 참조 필드 링크 생략 |
| view | 폼/리스트 뷰 기준 필드 |

- 응답: `{ "result": [...] }`, 헤더 `X-Total-Count`, `Link`(next/prev)
- 모든 요청은 레코드 엔진 경로 통과 → ACL(테이블/필드), Business Rule, 감사, Update Set 캡처 동일 적용
- 테이블 접근 제어: `sys_db_object.ws_access=false`면 Table API 비활성
- 일괄: `POST /api/v1/batch` (요청 최대 100건, 개별 결과 반환, 트랜잭션은 요청별)

## 3. Scripted REST (M7.1)
### 3.1 메타데이터 (update_synch=true, 스코프 보유, Update Set 캡처)
| 테이블 | 컬럼 |
|---|---|
| sys_ws_definition | name, api_id(소문자·숫자·`_`·`-`, 스코프 안에서 unique), default_version(기본 `v1`), active, description |
| sys_ws_operation | web_service_definition(reference), name, http_method(GET/POST/PUT/PATCH/DELETE), relative_path(`/`로 시작, `{param}` 세그먼트), version(기본 `v1`), script, roles(쉼표 구분 Role 이름), active, description. (definition, http_method, relative_path, version) unique |
- 스코프는 definition 기준. operation의 sys_scope는 definition과 같아야 한다 (다르면 400 `errors[].field=web_service_definition`)
- 저장 검사(400): api_id 형식, 버전 `v{n}`, http_method, relative_path 형식(경로 변수 이름 중복 불가). script 구문 오류는 422
- `requires_auth`는 두지 않는다: 항상 인증 필요 (공개 엔드포인트는 SecurityConfig permitAll 목록으로만 관리 — security.md)
- produces/consumes는 `application/json` 고정 (M7.1)

### 3.2 디스패치
- URL: `/api/v1/x/{scope}/{api_id}[/v{n}]/{relative_path}` — `v{n}` 세그먼트가 없으면 definition의 default_version
- 매칭: 세그먼트 수가 같은 operation 중 고정 세그먼트가 많은 것 우선(같으면 앞쪽 고정 세그먼트 우선). 가장 구체적인 경로에 요청 메서드가 없으면 덜 구체적인 경로에서 찾는다. 경로 일치 없음 404 `NOT_FOUND`, 경로는 맞고 메서드가 없음 405 `METHOD_NOT_ALLOWED`(`Allow` 헤더). 비활성 definition·operation은 없는 것으로 본다
- 권한 (모두 통과해야 실행):
  1. 인증 (JWT, M7.2부터 OAuth 토큰 포함)
  2. operation.roles가 있으면 유효 Role 중 하나 보유 (admin은 통과) → 아니면 403
  3. `rest_endpoint` ACL, operation `execute`, name `{scope}.{api_id}` → `*` (P-05 §3.1 방식). baseline `*` = Role 없음(인증 사용자 모두 허용, admin_overrides) → 실제 제한은 roles 또는 API별 ACL로
- 라우팅 정보는 테넌트별 캐시, 두 테이블이 레코드 엔진으로 바뀌면 커밋 후 무효화

### 3.3 스크립트
- BR과 같이 함수 본문으로 실행, 인자 `request`, `response` (아래 IIFE 형식도 그대로 동작). 실행 사용자 = 호출자 (ACL 적용), 스코프 = definition 스코프 (`include` 검색)
```js
(function process(request, response) {
  const id = request.pathParams.id;
  const body = request.body;            // JSON 파싱 결과
  const r = Record.get('x_vuln_finding', id);
  if (!r) { response.setError(404, '취약점이 없습니다'); return; }
  response.setBody({ number: r.getValue('number'), state: r.getValue('state') });
})(request, response);
```
| request | 설명 |
|---|---|
| method, path | HTTP 메서드, 매칭된 relative_path 이후 실제 경로 |
| pathParams | `{param}` 값 (URL 디코딩) |
| queryParams | 이름 → 문자열 배열 |
| headers | 소문자 이름 → 값. `authorization`·`cookie`·`proxy-authorization`은 제외 |
| body | JSON 파싱 결과 (본문 없으면 null). JSON이 아니면 스크립트 실행 전 400 |
| user | `{ sysId, userName }` |

| response | 설명 |
|---|---|
| setStatus(code) | 200~599 (기본 200, 본문 없으면 204) |
| setHeader(name, value) | `X-*`, `Location`, `Cache-Control`만 허용 (그 밖은 스크립트 오류) |
| setBody(value) | JSON 직렬화 가능한 값 → 응답 `{ "result": value }` |
| setError(status, detail) | 400~599, RFC 9457 응답 (`code`=`SCRIPTED_REST_ERROR`) |
- 제한: 요청 본문 1 MiB(초과 413), 응답 본문 1 MiB(초과 500), 실행 시간·문장 수는 P-06 제한. 스크립트 오류·시간 초과는 500 일반 메시지, 상세는 syslog(`rest:{scope}/{api_id}`). 스크립트가 잡지 않은 레코드 엔진 오류(403 ACL, 409 BR abort·충돌 등)는 상태 코드·메시지를 그대로 응답한다
- 트랜잭션: `/ajax`·백그라운드 스크립트와 같이 레코드 엔진 호출마다 커밋 (요청 단위 원자성 없음 — 결정 로그)
- 관리 화면: 시스템 정의 > Scripted REST API (범용 리스트·폼, operation은 관련 목록, script는 Monaco + `request`/`response` 타입)

## 4. REST API Explorer (테스트 도구, M7)
- API 선택: Table API(테이블 선택 시 필드/쿼리 빌더 제공) 또는 Scripted REST(경로·파라미터 자동 표시)
- 요청 작성: method, path/query params, headers, body(JSON 에디터, 스키마 기반 자동완성)
- 실행: 현재 사용자 권한 또는 지정한 연계 사용자 토큰으로 실행 (`rest_api_explorer` 역할 필요)
- 결과: 상태 코드, 응답 헤더, 본문(포맷팅), 소요 시간
- 코드 스니펫: cURL, JavaScript(fetch), Java(HttpClient), Python(requests)
- 테스트 케이스 저장(`sys_rest_test`): 요청 + 기대 결과(상태 코드, JSONPath 단언) → 컬렉션 단위 일괄 실행, 결과 이력
- 운영 환경에서는 쓰기 메서드 실행 시 확인 모달

## 5. 연계 인증 (M7.2)
### 5.1 연계 사용자
- `sys_user.user_type=integration` (UI 로그인 불가 — P-04). OAuth 클라이언트가 지정하는 실행 사용자이며, 권한은 이 사용자의 유효 Role + ACL로만 판단한다
- `scopes`는 두지 않는다 (2026-12-04 결정). 경로 단위 노출 제한은 M7.4 `ws_access`에서 다시 정한다
- 정적 API Key는 지원하지 않는다 (2026-12-04 결정)

### 5.2 `sys_oauth_client` (운영 데이터: update_synch=false — 환경마다 따로 발급, Update Set 캡처 안 함)
| 컬럼 | 설명 |
|---|---|
| name, description, active | |
| client_id | 서버가 insert 시 생성 `{tenant}.{base64url 128bit}`, 읽기 전용·unique. 토큰 요청의 테넌트는 client_id 앞부분으로 결정 (refresh token과 같은 방식) |
| secret_hash | 딕셔너리 `password` 타입(read_only): secret(base64url 256bit)의 Argon2id 해시. 레코드 엔진이 조회·쿼리 응답에서 빼고 감사에는 `********`로 남긴다 → admin도 Table API로 읽거나 쓸 수 없다 |
| user | reference sys_user. `user_type=integration` 사용자만 (아니면 400 `errors[].field=user`) |
| token_ttl | 초, 기본 1800, 범위 60~3600 (범위 밖 400) |
| allowed_ips | IPv4/IPv6 CIDR 쉼표 구분, 빈 값 = 제한 없음. 형식 오류 400 |
| rate_limit_per_minute | 빈 값 = `vulnops.rest.rate_limit.default_per_minute`(기본 600), 1~100000 |
| secret_issued_on, last_used_on | 읽기 전용. last_used_on은 토큰 발급 시 갱신하되 5분 단위 (발급마다 감사·캐시 무효화가 일어나지 않도록) |
- Secret 발급: `POST /api/v1/oauth/clients/{sys_id}/secret` → `{ result: { client_id, client_secret } }`. 평문은 이 응답에서 **한 번만** 반환하고 저장하지 않는다. 권한: `admin` + `security_admin`(elevated). 재발급하면 이전 secret은 즉시 무효, 이미 발급된 access token은 만료까지 유효(즉시 차단은 active=false)
- 해시는 기존 `password` 타입(Argon2id)을 재사용한다 (구현 시 변경 — 결정 로그). 없는 client·secret 미발급일 때도 더미 해시를 검증해 응답 시간 차이를 없앤다. 토큰 요청의 CPU 비용은 (IP, client_id) 속도 제한으로 제한한다
- 관리 화면: 시스템 보안 > 연계 > OAuth 클라이언트 (범용 리스트·폼 + `formExtensions`의 `OAuthClientPanel`: Secret 발급/재발급 버튼, 패널 안에 1회 표시·복사·숨기기). 테이블 ACL: admin(read/create/write/delete)

### 5.3 토큰 발급 `POST /oauth/token` (SecurityConfig permitAll)
- `Content-Type: application/x-www-form-urlencoded`, `grant_type=client_credentials`. 쿼리스트링에 client_id·client_secret이 있으면 400 `invalid_request`, `scope`가 있으면 400 `invalid_scope`(scopes 미도입). 클라이언트 인증: `client_secret_basic`(Authorization: Basic) 또는 `client_secret_post`(본문 client_id·client_secret). 둘 다 오면 400 `invalid_request`
- 검사 순서: client_id 형식·테넌트 → 테넌트 ACTIVE → client active → secret → allowed_ips(요청 IP, 프록시 헤더 신뢰는 M10 결정 — P-04 ClientInfo와 같음) → user 활성·비잠금·integration
- 실패는 원인과 관계없이 401 `{"error":"invalid_client"}` (+ `WWW-Authenticate: Basic`), 상세 원인은 syslog(`oauth:{client_id}`). grant_type 오류는 400 `unsupported_grant_type`, 그 밖 형식 오류 400 `invalid_request`
- 성공: `200 {"access_token","token_type":"Bearer","expires_in"}` + `Cache-Control: no-store`. RFC 6749 형식이라 api-contract의 `{result}` 래퍼·RFC 9457 예외 (결정 로그). refresh token 없음
- 속도 제한: (IP, client_id) 키로 1분 고정 창 (애플리케이션 설정 `vulnops.auth.oauth-token-rate-limit-per-minute`, 기본 30 — 로그인 제한과 같은 위치) → 429 `{"error":"too_many_requests"}` + `Retry-After`. 실패 횟수 잠금은 두지 않는다 (잘못된 시도로 정상 연계를 끊는 DoS 방지)

### 5.4 토큰 검증
- Access token: JWT RS256, `aud=tenant`, `sub`=연계 사용자, `tenant`, `user_name`, `sid` 대신 `cid`(client sys_id). `sid`·`cid` 둘 다 있거나 둘 다 없으면 401
- `PrincipalService`가 세션과 같은 방식으로 client 상태를 짧게 캐시해 요청마다 확인: 테넌트 ACTIVE, client active, client.user = sub, user 활성·비잠금·integration. `sys_oauth_client`·Role 테이블이 바뀌면 커밋 후 무효화 → **비활성화·사용자 변경 시 기존 토큰 즉시 401**
- `AuthenticatedUser`에 `oauthClient`(sys_id, client_id) 추가, `sessionId`는 OAuth 주체에서 null
- 연계 토큰 허용 경로: `/api/v1/table/**`, `/api/v1/x/**` 만. 그 밖의 `/api/v1/**`(auth·elevate·impersonate·ajax·메타데이터 UI API 등)는 403 `FORBIDDEN`
- allowed_ips는 토큰 발급 때뿐 아니라 **API 요청마다** 다시 확인한다 (유출된 토큰을 다른 곳에서 쓰지 못하게, 바꾸면 커밋 후 바로 적용) → 403 `FORBIDDEN`
- 처리: `IntegrationApiFilter`(Bearer 인증 직후) — 경로 → IP → rate limit → 호출 로그. 응답에 `X-Request-Id`(호출 로그 request_id와 같음)

### 5.5 Rate limit
- OAuth 주체에만 적용 (UI 사용자는 M7.2 범위 밖). client별 1분 고정 창, 메모리(단일 인스턴스). 다중 인스턴스 공유(Redis/DB)는 M10에서 결정
- 초과: 429 RFC 9457 `code=RATE_LIMITED` + `Retry-After`(초). 모든 OAuth 응답에 `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`(epoch 초) — CORS expose 헤더에 추가
- 적용 시점: 인증 직후, 디스패치 전 (거부된 요청도 호출 로그에 남김)

### 5.6 호출 로그 `sys_api_log` (운영 데이터: update_synch=false, no_audit=true)
| 컬럼 | 설명 |
|---|---|
| client | reference sys_oauth_client (토큰 발급 실패로 client를 못 찾으면 빈 값) |
| client_id_text | 요청에 온 client_id 문자열(최대 128자) — 실패 추적용 |
| user | reference sys_user |
| api_type | `token` / `table` / `scripted` / `other` |
| method, path | path는 **쿼리스트링 제외**, 최대 1024자 |
| status, duration_ms, client_ip, request_id | |
- 기록 대상: OAuth 토큰으로 인증된 요청 + `/oauth/token` 요청(성공·실패). UI 사용자 요청은 기록하지 않는다
- 본문·헤더·쿼리스트링 저장 금지 (security.md)
- 쓰기: `ApiLogWriter`가 비동기 배치·별도 트랜잭션으로만 (SyslogWriter와 같은 예외 경로, 엔진 쓰기는 system 전용). 읽기는 레코드 엔진 + ACL(admin read 전용). 인덱스 `sys_created_on`, `client`
- 보존 기간 삭제는 P-12 예약 작업에서 (`vulnops.rest.api_log.retention_days`, 기본 30 — 속성만 M7.2에 둔다)
- 관리 화면: 시스템 보안 > API 호출 로그 (리스트, 읽기 전용)

### 5.7 baseline
- 테넌트 Flyway `V202612061000__oauth_api_log.sql` (sys_oauth_client, sys_api_log)
- baseline-core 1.10.0 (딕셔너리·속성), baseline-security 1.6.0 (테이블·필드 ACL), baseline-system 1.4.0 (메뉴·리스트·폼)

## 6. Outbound REST (M7)
- `sys_rest_message`(endpoint, auth: none/basic/oauth/credential) + `sys_rest_message_fn`(method, path, headers, body template `${param}`)
- 자격증명은 `sys_credential`에 암호화 저장: JDK AES-GCM, 마스터 키는 환경변수 `VULNOPS_MASTER_KEY`(키 버전 저장, 교체 가능). KMS 연동은 M10. 스크립트에 평문 노출 금지
- SSRF 방지: 허용 호스트 목록(`sys_properties: rest.outbound.allowlist`), 사설 IP 대역 기본 차단
- 스크립트: `new RestMessage('scope.Name', 'fn')` (server-script-api.md)

## 7. 인수 조건
- [ ] 사용자 정의 테이블 생성 직후 Table API로 CRUD 가능 (추가 코드 없음)
- [ ] read ACL 없는 필드는 응답에서 제외, write ACL 없는 필드 수정 시 403
- [ ] `If-Match` 불일치 PATCH 시 409
- [ ] Encoded Query `ORDERBYDESC` 정렬과 `IN`, `LIKE`, `ISEMPTY` 연산자 동작
- [x] Scripted REST에서 include 사용, 정의된 roles 없는 사용자 호출 시 403 (M7.1 `ScriptedRestTests`)
- [ ] Explorer에서 저장한 테스트 컬렉션 재실행 시 결과 이력 기록
- [x] OAuth 토큰으로 연계 사용자 권한 범위 내 Table API CRUD·x_vuln 전이 API 호출, 범위 밖 403, UI 로그인 시도 거부
- [x] client 비활성화 시 기존 토큰 즉시 401, allowed_ips 밖 요청·잘못된 secret은 401 `invalid_client`
- [x] `secret_hash`는 admin도 Table API로 조회·수정 불가, secret 평문은 발급 응답에만 존재
- [x] client rate limit 초과 시 429 + `Retry-After`, 연계 토큰으로 `/api/v1/auth/**` 호출 시 403
- [x] `sys_api_log`에 성공·실패 호출이 본문·쿼리스트링 없이 기록 (M7.2 `OAuthTests`)
- [ ] Outbound REST가 allowlist 밖 호스트·사설 IP 호출 시 차단

## 8. 범위 밖
- GraphQL, SOAP, Webhook 수신 전용 UI(추후), Import Set API(P-14)

## 9. 결정 로그
- 2026-11-26: 초안. 응답 래퍼는 `{result}` + 헤더 페이징으로 통일
- 2026-12-01: M2 Table API 범위를 CRUD+목록 쿼리로 한정. stats/openapi/batch·`view` 파라미터·`ws_access`는 M5/M7로 이월 (P-03 §7)
- 2026-12-04: M7 승인 (사용자 결정). 4단계·단계마다 PR: M7.1 Scripted REST(+x_vuln 전이 API) → M7.2 OAuth Client Credentials·호출 로그·Rate limit → M7.3 Outbound REST·sys_credential(AES-GCM, `VULNOPS_MASTER_KEY`)·SSRF·원격 Update Set 가져오기(P-07) → M7.4 REST API Explorer·테스트 케이스·OpenAPI 자동 생성·`ws_access`. OAuth 테넌트는 client_id(`{tenant}.{난수}`)로 결정. 정적 API Key 미지원. stats·batch는 필요해지는 시점(대시보드·P-15)으로 이월
- 2026-12-04: M7.1 Scripted REST 상세(§3). 공개(인증 없는) API는 지원하지 않는다. 트랜잭션은 레코드 엔진 호출 단위(요청 단위 원자성은 필요 시 별도 결정). 응답은 api-contract대로 `{result}` 래퍼
- 2026-12-04: M7.1 구현. 레코드 엔진 오류는 스크립트가 잡지 않으면 상태 코드 유지(전이 API가 BR을 복사하지 않고 그대로 409를 돌려주도록). 매칭은 가장 구체적인 경로 → 메서드 없으면 덜 구체적인 경로. baseline-core 1.9.0 / baseline-security 1.5.0(`*` rest_endpoint, 정의 테이블 admin·script_admin) / baseline-system 1.3.0(스크립트 > Scripted REST API 메뉴·폼)
- 2026-12-04: M7.2 상세(§5) 승인 (사용자 결정). scopes 미도입(권한 = 연계 사용자 Role+ACL, 경로 제한은 M7.4 `ws_access`), 호출 로그는 OAuth 요청·토큰 발급만, `sys_oauth_client`는 Update Set 캡처 안 함, 로그 보존 삭제는 P-12. 토큰 엔드포인트는 RFC 6749 응답 형식(api-contract 예외). client secret 해시는 SHA-256(고엔트로피 난수, Argon2 DoS 회피). 실패 잠금 없이 속도 제한만. Rate limit은 메모리 단일 인스턴스(M10 재결정)
- 2026-12-04: M7.2 구현 중 변경. ① `secret_hash`는 SHA-256 + 필드 ACL 대신 기존 딕셔너리 `password` 타입(Argon2id, 조회·쿼리 제외, 감사 마스킹)을 재사용한다. 비밀 필드 처리를 한 경로로 모으고 로그인 비밀번호와 같은 보호를 받기 위해서다. CPU 비용은 토큰 요청 속도 제한으로 막는다. ② allowed_ips는 API 요청마다 다시 확인한다. ③ 토큰 요청 속도 제한은 테넌트별 시스템 속성이 아니라 애플리케이션 설정(`vulnops.auth.oauth-token-rate-limit-per-minute`)으로 둔다. 요청 시점에는 테넌트가 아직 확인되지 않기 때문이다. ④ last_used_on은 5분 단위로 갱신한다
