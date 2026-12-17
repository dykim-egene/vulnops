# P-10: REST — Table API, Scripted REST, REST API Explorer, Outbound, 연계 인증

> 상태: APPROVED (M7, 2026-12-04) · 마일스톤: M2(Table API) / M7.1 Scripted REST · M7.2 OAuth(§5, DONE) · M7.3 Outbound·자격증명·원격 Update Set(DONE) · M7.4 Explorer·OpenAPI·ws_access(DONE) · 참조: `.claude/rules/api-contract.md`, P-05(ACL), P-06(스크립트), `docs/platform/server-script-api.md`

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
| display_value | `false`(값) / `true`(표시값) / `all`(둘 다). 날짜 표시값은 테넌트 형식·사용자 TZ(P-19 §4.1)이므로 연계에서는 값(ISO UTC)을 쓴다 |
| exclude_reference_link | 참조 필드 링크 생략 |
| view | 폼/리스트 뷰 기준 필드 |

- 응답: `{ "result": [...] }`, 헤더 `X-Total-Count`, `Link`(next/prev)
- 모든 요청은 레코드 엔진 경로 통과 → ACL(테이블/필드), Business Rule, 감사, Update Set 캡처 동일 적용
- 테이블 접근 제어: `sys_db_object.ws_access=false`면 연계(OAuth) 토큰의 Table API 403 (§4.1)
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

## 4. REST API Explorer·테스트 케이스·OpenAPI·ws_access (M7.4)
### 4.1 `ws_access` (2026-12-04 결정: 테이블 플래그만)
- `sys_db_object.ws_access` boolean, 기본 true. false면 **OAuth(연계) 토큰**의 Table API·OpenAPI 요청이 그 테이블에 403 `WS_ACCESS_DENIED`. UI 세션은 영향 없음 (UI도 Table API를 쓰므로)
- 상속: 자식 테이블은 자기 값만 본다 (부모 값 상속 없음)
- baseline에서 false: `sys_credential`, `sys_oauth_client`, `sys_remote_instance`, `sys_api_log` (연계로 읽을 이유가 없는 보안 테이블). 그 밖은 Role+ACL로 판단
- OAuth client별 API 목록은 두지 않는다 — 연계 권한은 연계 사용자 Role + ACL + ws_access로 충분하다고 결정 (M7.2 결정 로그의 미결 항목 종료)

### 4.2 OpenAPI 자동 생성 (2026-12-04 결정: 라이브러리 없이 자체 생성)
- `GET /api/v1/openapi/table/{table}` — OpenAPI 3.1 JSON. 경로: list·get·create·update(PATCH/PUT)·delete, 쿼리 파라미터(§2), 응답 래퍼 `{result}`·RFC 9457 오류. 스키마는 딕셔너리 타입 → JSON Schema (string/integer/number/boolean, date-time, reference=uuid 문자열 + `x-reference`, choice=`enum`, 필수=mandatory, readOnly=read_only·표준 컬럼)
- **호출자가 read ACL로 볼 수 있는 필드만** 스키마에 넣는다 (스키마로 필드 존재를 알리지 않도록). 테이블 read 권한이 없으면 404
- `GET /api/v1/openapi/scripted/{scope}/{api_id}` — Scripted REST API의 operation(메서드·경로·경로 변수·roles 설명). 본문 스키마는 없음(`object`)
- 연계 토큰 허용 경로에 `/api/v1/openapi/` 추가 (ws_access·ACL 적용). 플랫폼 기능 API(updateset·auth 등) 문서화는 범위 밖 (api-contract 규칙은 별도 작업)

### 4.3 Explorer 실행기 (2026-12-04 결정: 서버 실행)
- `POST /api/v1/rest-explorer/execute` `{method, path, query{}, headers{}, body, runAs}` → `{status, headers, body, durationMs}`. 권한: `rest_api_explorer` (admin 포함)
- 대상 경로는 `/api/v1/table/**`, `/api/v1/x/**`만. 서버가 자기 자신(`http://127.0.0.1:{server.port}`, 고정·사용자 지정 불가)으로 HTTP 요청 → 보안 필터·ACL·rate limit·호출 로그가 실제와 같게 적용된다. Outbound SSRF 설정과 무관. 환경 도메인이 있으면 `Host`는 호출자 테넌트의 고객 주소 (P-04 §11.4)
- `runAs`: 빈 값 = 현재 사용자(요청의 access token을 그대로 전달). `oauth_client:{sys_id}` = 그 client로 발급한 것과 같은 access token을 서버가 만들어 실행 — **admin + security_admin(elevated)** 필요, syslog에 기록. 이 경우 요청 IP는 127.0.0.1이라 allowed_ips가 있는 client는 거부될 수 있다(그대로 둔다)
- 금지 헤더: Authorization·Cookie·Host (인증은 runAs로만). 요청 본문 1MB, 응답 본문은 1MB까지 돌려주고 넘으면 잘라서 `truncated: true`
- 쓰기 메서드(POST/PUT/PATCH/DELETE)는 화면에서 항상 확인 모달 (환경 구분 없이)

### 4.4 테스트 케이스 (2026-12-04 결정: 메타데이터·이관)
| 테이블 | 성격 | 컬럼 |
|---|---|---|
| sys_rest_test_collection | 메타데이터(update_synch=true, 스코프) | name, description, active |
| sys_rest_test | 메타데이터(update_synch=true, 스코프) | collection(reference), name, order, http_method, path, query(JSON), headers(JSON), body, expected_status, assertions(JSON), extract(JSON), active |
| sys_rest_test_result | 운영 데이터(update_synch=false) | collection, test, run_id, run_as(표시용), status, passed, duration_ms, message |
- 템플릿 `${var}`: path·query·headers·body에 컬렉션 실행 변수를 치환. `extract` `{"id": "$.result.sys_id"}`로 응답에서 변수를 뽑아 다음 테스트에 쓴다 (CRUD 체인)
- `assertions` 배열: `{"path": "$.result.state", "op": "equals|not_equals|exists|not_exists|contains", "value": ...}`. JSONPath는 자체 구현 부분집합(`$`, `.field`, `[n]`)만 — 새 라이브러리 없음
- 실행: `POST /api/v1/rest-explorer/collections/{id}/run` `{runAs}` → 순서(order)대로 동기 실행, 한 컬렉션 최대 100건, 실패해도 계속. 결과는 `sys_rest_test_result`에 run_id로 묶어 저장하고 응답으로도 돌려준다. **응답 본문은 저장하지 않는다** (개인정보·비밀값 보존 방지 — 실패 메시지만)
- 결과 보존 기간 삭제는 P-12 (`vulnops.rest.test_result.retention_days`, 기본 30 — 속성만)

### 4.5 화면
- `/app/rest-explorer` (메뉴: 스크립트 > REST API Explorer, roles `rest_api_explorer`)
  - API 선택: Table API(테이블 선택 → 필드 목록·encoded query 입력) / Scripted REST(API·operation 선택 → 경로 변수 입력)
  - 요청 작성: method, query 파라미터, headers, body(JSON 에디터 — 기존 Monaco), runAs(현재 사용자 / OAuth client)
  - 결과: 상태·헤더·본문(포맷팅)·소요 시간. 코드 스니펫: cURL, JavaScript(fetch), Java(HttpClient), Python(requests) — 화면에서 생성, 토큰은 `<ACCESS_TOKEN>` 자리표시자
  - [테스트 케이스로 저장] → 컬렉션 선택. OpenAPI JSON 다운로드 버튼
- 테스트 컬렉션 폼(범용 폼 + 관련 리스트 테스트 + `RestTestCollectionPanel`: 실행·runAs 선택·최근 결과)

### 4.6 baseline
- 테넌트 Flyway `V202612081000__rest_explorer.sql` (sys_db_object.ws_access 추가 — expand, 세 테이블)
- baseline-core 1.12.0, baseline-security 1.8.0 (테스트 테이블 ACL: admin·rest_api_explorer read, admin·script_admin write), baseline-system 1.6.0 (메뉴·폼·속성)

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
- 속도 제한: IP 단위(`vulnops.auth.oauth-token-ip-rate-limit-per-minute`, 기본 120)를 먼저, 그다음 (IP, client_id) 키로 1분 고정 창 (애플리케이션 설정 `vulnops.auth.oauth-token-rate-limit-per-minute`, 기본 30 — 로그인 제한과 같은 위치) → 429 `{"error":"too_many_requests"}` + `Retry-After`. 실패 횟수 잠금은 두지 않는다 (잘못된 시도로 정상 연계를 끊는 DoS 방지)

### 5.4 토큰 검증
- Access token: JWT RS256, `aud=tenant`, `sub`=연계 사용자, `tenant`, `user_name`, `sid` 대신 `cid`(client sys_id). `sid`·`cid` 둘 다 있거나 둘 다 없으면 401
- `PrincipalService`가 세션과 같은 방식으로 client 상태를 짧게 캐시해 요청마다 확인: 테넌트 ACTIVE, client active, client.user = sub, user 활성·비잠금·integration. `sys_oauth_client`·Role 테이블이 바뀌면 커밋 후 무효화 → **비활성화·사용자 변경 시 기존 토큰 즉시 401**
- `AuthenticatedUser`에 `oauthClient`(sys_id, client_id) 추가, `sessionId`는 OAuth 주체에서 null
- 연계 토큰 허용 경로: `/api/v1/table/**`, `/api/v1/x/**`, `/api/v1/import/**`(P-14, 맵의 대상 테이블로 `ws_access` 확인)만. 그 밖의 `/api/v1/**`(auth·elevate·impersonate·ajax·메타데이터 UI API 등)는 403 `FORBIDDEN`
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

## 6. Outbound REST·자격증명·원격 Update Set (M7.3)
### 6.1 암호화 필드 타입 `password2` (딕셔너리 `ENCRYPTED`, 지금은 "아직 지원하지 않음"으로 막혀 있음)
- 레코드 엔진이 쓰기 시 암호화해 저장하고 **조회·쿼리 응답·리스트에서 뺀다**(`password`와 같은 경로). 감사는 `********`. 쿼리 조건으로 쓸 수 없다(400). 빈 문자열은 NULL로 저장. 화면은 `password`와 같은 쓰기 전용 입력 (`{field}_set` 표시는 구현하지 않음 — 결정 로그)
- 형식: `v{키버전}:{base64(iv 12B ‖ ciphertext ‖ tag 16B)}`, JDK `AES/GCM/NoPadding`, 매번 새 iv. AAD = `{tenant}|{table}|{sys_id}|{column}` (다른 레코드·테넌트로 값을 옮겨 붙이면 복호화 실패)
- 복호화는 플랫폼 내부(`CredentialResolver`)에서만. 스크립트·REST·로그·감사·Update Set·Export에 평문이 나가는 경로 없음

### 6.2 마스터 키
- 애플리케이션 설정 `vulnops.crypto.master-key`(환경변수 `VULNOPS_CREDENTIAL_MASTER_KEY`, 32자 이상 무작위 값 → HMAC-SHA256으로 AES-256 키 유도) + `active-key-version`(`VULNOPS_CREDENTIAL_KEY_VERSION`, 기본 1) + `previous-keys`(`VULNOPS_CREDENTIAL_PREVIOUS_KEYS`, `버전:값` 쉼표 구분)
- 키가 없거나 32자 미만이면 **기동 실패** (local·test 프로필은 compose `.env`/테스트 설정의 개발용 키). 키 값은 로그에 출력하지 않음
- 교체: 새 버전을 활성으로 두고 이전 키를 남긴 채 기동 → `POST /api/v1/credentials/rekey`(admin + `security_admin` elevated)가 테넌트의 모든 `password2` 값을 활성 키로 다시 암호화(엔진 system 쓰기, 감사 마스킹). 끝나면 이전 키 제거 가능. KMS 연동은 M10

### 6.3 `sys_credential` (운영 데이터: update_synch=false — 환경마다 따로 등록, 캡처·Export 안 함)
| 컬럼 | 설명 |
|---|---|
| name, active | |
| alias | 테넌트 안 unique, `^[a-z0-9_]+(\.[a-z0-9_]+)*$`, 최대 80자. REST 메시지·원격 인스턴스가 이 이름으로 찾는다 (2026-12-04 결정) |
| type | choice: `basic` / `api_key` / `oauth_client_credentials` |
| user_name | basic |
| header_name | api_key (기본 `Authorization`이 아니라 필수 입력, `Cookie`·`Host` 금지) |
| client_id, token_url | oauth_client_credentials. token_url도 §6.5 SSRF 검사 대상 |
| allowed_hosts | 필수. 이 자격증명을 보낼 수 있는 호스트(`api.example.com`, `*.example.com` 쉼표 구분). 요청 호스트와 OAuth token_url 호스트가 여기에 없으면 `CREDENTIAL` 오류 — REST 메시지 작성자가 다른 호스트로 secret을 빼내지 못하게 한다 |
| secret | `password2`: basic=비밀번호, api_key=키 값, oauth=client secret |
- ACL: admin(read/create/write/delete), `secret` 필드 write는 `security_admin` elevated 필요
- OAuth 토큰은 메모리 캐시(credential sys_id 기준, `expires_in - 30초`), credential 변경 커밋 후 무효화
- 관리 화면: 시스템 보안 > 연계 > 자격증명 (범용 리스트·폼, type별 UI Policy로 필드 표시)

### 6.4 `sys_rest_message` / `sys_rest_message_fn` (메타데이터: update_synch=true, 스코프 보유)
| 테이블 | 컬럼 |
|---|---|
| sys_rest_message | name(스코프 안 unique, API 이름 = `{scope}.{name}`), description, active, endpoint(기본 URL, `https://`만 — §6.5 예외 설정), credential_alias(빈 값 = 인증 없음) |
| sys_rest_message_fn | rest_message(reference), name(메시지 안 unique), http_method(GET/POST/PUT/PATCH/DELETE), path(`/cve/${cve}` 템플릿), query(템플릿 JSON 객체), headers(템플릿 JSON 객체), body(템플릿 문자열), timeout_ms(빈 값 = `vulnops.rest.outbound.timeout_ms`) |
- 템플릿 `${name}`: path·query 값은 URL 인코딩, headers·body는 그대로 치환. 없는 파라미터는 빈 문자열. 헤더 `Authorization`·`Cookie`·`Host`·`Proxy-*`는 정의·스크립트 모두 금지(인증은 credential로만)
- 관리 화면: 시스템 웹 서비스 > Outbound > REST 메시지 (범용 폼 + 함수 관련 리스트). 테이블 ACL: admin·script_admin

### 6.5 실행·SSRF 차단 (`OutboundHttpService`, Apache HttpClient 5 — 2026-12-04 결정)
- 허용 호스트: 시스템 속성 `vulnops.rest.outbound.allowlist` (쉼표 구분, `api.example.com` 정확 일치 또는 `*.example.com` 하위 도메인). **빈 목록 = 모두 차단** (2026-12-04 결정)
- 차단 IP: 루프백, 사설(10/8·172.16/12·192.168/16), 링크로컬(169.254/16, 메타데이터 엔드포인트), CGNAT 100.64/10, 0/8, 멀티캐스트·브로드캐스트·예약, IPv6 `::1`·`fc00::/7`·`fe80::/10`·IPv4-mapped/compat·NAT64(`64:ff9b::/96`). **allowlist에 있어도 차단.** 해제는 애플리케이션 설정 `vulnops.outbound.allow-private-networks`(기본 false, local·test만 true)로만 — 테넌트 admin은 풀 수 없다
- DNS rebinding: 커스텀 `DnsResolver`가 한 번 해석 → 모든 주소 검사 → 통과한 주소로만 연결 (URL에 IP 리터럴이 와도 같은 검사)
- `https`만 (`vulnops.outbound.allow-http`, 기본 false — local·test만 true). 리다이렉트 따르지 않음(3xx 그대로 반환). 프록시 없음
- 제한: 연결 5초, 응답 `timeout_ms`(속성 `vulnops.rest.outbound.timeout_ms` 기본 30000, 최대 60000. 스크립트에서는 남은 스크립트 실행 시간(`vulnops.script.sync-timeout`, 기본 5초)이 상한), 요청 본문 1MB, 응답 본문 5MB(초과 시 오류), 응답 헤더 중 `Set-Cookie`는 스크립트에 넘기지 않음
- 호출 로그: `sys_api_log`에 `api_type=outbound`로 기록 (client 빈 값, user = 실행 사용자, path = `host + 경로`(쿼리 제외), status(차단·오류는 0), duration_ms). 본문·헤더 저장 안 함. 차단 사유는 syslog(`outbound:{api}`)

### 6.6 스크립트 API (server-script-api.md에 추가)
```js
const res = new RestMessage('x_vuln.NvdApi', 'getCve').setParam('cve', 'CVE-2026-1234').execute();
res.getStatusCode(); res.getBody(); res.getHeader('Content-Type'); res.haveError(); res.getErrorMessage();
```
- `setParam`, `setQueryParameter`, `setRequestHeader`, `setRequestBody`, `execute()`(동기만, 비동기는 P-12). 차단·시간 초과·연결 오류는 예외가 아니라 `haveError()=true`, `getStatusCode()=0`
- 실행 사용자와 관계없이 메시지·credential은 플랫폼이 읽는다(스크립트 작성 권한이 admin/script_admin이라 호출 권한은 스크립트 저장 시점에 통제). 스코프 간 호출 제한은 M12(P-18)
- 같은 스크립트 실행 안 호출 수 상한 `vulnops.rest.outbound.max_calls_per_execution`(기본 10, 넘으면 `haveError()` `CALL_LIMIT`)

### 6.7 원격 Update Set 가져오기 (P-07 §4, 2026-12-04 결정: 원본 Export API를 연계 토큰에 개방)
- **원본 측** (새 Role `update_set_source`, baseline-security): 연계 토큰 허용 경로에 `/api/v1/updateset/source/**` 추가
  - `GET /api/v1/updateset/source/sets` — complete 세트 목록(sys_id, name, scope, description, completed_on, entry 수)
  - `GET /api/v1/updateset/source/sets/{id}/export` — 기존 Export와 같은 JSON(원본 checksum 포함)
  - 권한: `update_set_source` 또는 admin
- **대상 측** `sys_remote_instance` (운영 데이터: update_synch=false): name, url(원본 기본 URL), credential_alias(type `oauth_client_credentials`만), active, last_retrieved_on
  - `POST /api/v1/updateset/remote-instances/{id}/test` — 토큰 발급 + 목록 1건 호출로 연결 확인
  - `GET /api/v1/updateset/remote-instances/{id}/sets` — 원본 목록 중계
  - `POST /api/v1/updateset/remote-instances/{id}/retrieve` `{ "setId" }` — Export를 받아(10MB 제한, §6.5 검사·allowlist에 원본 호스트 필요) 기존 `importPackage`로 Loaded 생성, `origin_env`=인스턴스 이름. 이후 Preview(checksum 검증 포함)·Commit·Back out은 기존 흐름 그대로
  - 권한: admin. 관리 화면: 시스템 > Update Set > 원격 인스턴스 (범용 폼 + `RemoteInstancePanel`: 연결 테스트, 원격 세트 목록·가져오기)

### 6.8 baseline
- 테넌트 Flyway `V202612071000__outbound_credential.sql` (sys_credential, sys_rest_message, sys_rest_message_fn, sys_remote_instance)
- baseline-core 1.11.0 (딕셔너리·choice), baseline-system 1.5.0의 속성 `vulnops.rest.outbound.*`, baseline-security 1.7.0 (`update_set_source` Role, 테이블·필드 ACL), baseline-system 1.5.0 (메뉴·리스트·폼·UI Policy)
- 새 의존성: `org.apache.httpcomponents.client5:httpclient5` (Spring Boot 버전 관리)

## 7. 인수 조건
- [ ] 사용자 정의 테이블 생성 직후 Table API로 CRUD 가능 (추가 코드 없음)
- [ ] read ACL 없는 필드는 응답에서 제외, write ACL 없는 필드 수정 시 403
- [ ] `If-Match` 불일치 PATCH 시 409
- [ ] Encoded Query `ORDERBYDESC` 정렬과 `IN`, `LIKE`, `ISEMPTY` 연산자 동작
- [x] Scripted REST에서 include 사용, 정의된 roles 없는 사용자 호출 시 403 (M7.1 `ScriptedRestTests`)
- [x] Explorer에서 저장한 테스트 컬렉션 재실행 시 결과 이력 기록 (변수 추출로 생성→조회→삭제 체인 포함)
- [x] `ws_access=false` 테이블은 OAuth 토큰으로 Table API·OpenAPI 403, UI 세션은 정상
- [x] OpenAPI 스키마에 read ACL 없는 필드가 나오지 않음
- [x] Explorer runAs OAuth client는 security_admin(elevated) 없으면 403, 실행 결과는 그 연계 사용자 권한으로 판정
- [x] OAuth 토큰으로 연계 사용자 권한 범위 내 Table API CRUD·x_vuln 전이 API 호출, 범위 밖 403, UI 로그인 시도 거부
- [x] client 비활성화 시 기존 토큰 즉시 401, allowed_ips 밖 요청·잘못된 secret은 401 `invalid_client`
- [x] `secret_hash`는 admin도 Table API로 조회·수정 불가, secret 평문은 발급 응답에만 존재
- [x] client rate limit 초과 시 429 + `Retry-After`, 연계 토큰으로 `/api/v1/auth/**` 호출 시 403
- [x] `sys_api_log`에 성공·실패 호출이 본문·쿼리스트링 없이 기록 (M7.2 `OAuthTests`)
- [x] Outbound REST가 allowlist 밖 호스트·사설 IP(메타데이터 IP·DNS rebinding 포함) 호출 시 차단, 빈 allowlist는 모두 차단
- [x] `password2` 값은 DB에 암호문으로만 저장되고 Table API·감사·Export·스크립트 어디에도 평문이 없으며, 키 교체(rekey) 후에도 복호화된다
- [x] REST 메시지를 Update Set으로 이관하면 대상 환경의 같은 alias credential로 인증된다
- [x] 원격 인스턴스에서 complete 세트를 가져와 Preview(checksum 검증)·Commit 가능, `update_set_source` 없는 연계 사용자는 403 (M7.3 `OutboundTests`·`OutboundHttpServiceTest`·`OutboundAddressPolicyTest`·`FieldCipherTest`)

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
- 2026-12-04: M7.3 상세(§6) 승인 (사용자 결정). 원격 가져오기는 원본 Export API를 연계 토큰에 개방(`/api/v1/updateset/source/**`, Role `update_set_source`, 원본 checksum 유지). HTTP 클라이언트는 Apache HttpClient 5(DnsResolver로 검사한 IP에만 연결). REST 메시지는 credential을 alias로 참조(환경별 credential, 캡처 안 함). 빈 allowlist = 모두 차단, 사설 IP는 애플리케이션 설정으로만 해제. 기본값: 호출 상한 10회/실행, 응답 5MB, 타임아웃 30초
- 2026-12-04: M7.3 구현 (baseline-core 1.11.0 / baseline-security 1.7.0 / baseline-system 1.5.0, `V202612071000__outbound_credential.sql`). 구현 중 변경: ① 마스터 키 환경변수는 이미 compose·`.env.example`에 있던 `VULNOPS_CREDENTIAL_MASTER_KEY`를 쓴다(기존 로컬 `.env`를 깨지 않도록). base64 32바이트 대신 32자 이상 값에서 HMAC-SHA256으로 키를 유도, 이전 키는 `VULNOPS_CREDENTIAL_PREVIOUS_KEYS`. ② 시스템 속성 이름은 기존 규칙대로 `vulnops.rest.outbound.*`. ③ `{field}_set` 표시와 credential type별 UI Policy는 넣지 않았다(폼은 password와 같은 쓰기 전용 입력, type별 필수 값은 저장 시 서버 검증). ④ 스크립트 안 호출 timeout은 남은 스크립트 실행 시간으로도 제한된다(동기 BR 기본 5초) — 긴 호출은 P-12 비동기에서. 호출은 DB 트랜잭션 안에서 동기로 실행되어 커넥션을 잡는다. ⑤ 원격 Export 응답은 Import와 같은 10MB까지 허용(일반 Outbound는 5MB). 원본 목록은 완료된 최상위 세트 최근 500개. ⑥ 차단·오류는 `sys_api_log`(status 0) + syslog(`outbound:{api}`)에 남긴다
- 2026-12-04: M7.3 코드 리뷰 반영 (사용자 결정). ① `sys_credential.allowed_hosts`(필수) 추가 — credential은 요청 호스트·OAuth token_url 호스트가 이 목록에 있을 때만 붙는다(REST 메시지 작성자가 다른 호스트로 secret을 빼내는 경로 차단). ② Outbound 호출은 DNS 확인·토큰 발급·본 요청이 한 기한을 나눠 쓴다. ③ rekey는 레코드별 실패를 건너뛰고 failed로 센다(다시 실행하면 남은 값만). ④ 폼 번들·자동 폼이 password2를 숨기지 않는다(쓰기 전용 입력). ⑤ (M7.2 보완) `/oauth/token`에 IP 단위 제한(`vulnops.auth.oauth-token-ip-rate-limit-per-minute`, 기본 120)을 먼저 적용 — client_id를 바꿔 가며 해시 검증을 반복시키는 요청 차단. `sys_api_log` method·client_ip는 컬럼 길이로 잘라 한 요청이 배치 기록 전체를 실패시키지 않게 한다
- 2026-12-04: M7.4 상세(§4) 승인 (사용자 결정). Explorer는 서버 실행기(자기 자신으로 HTTP, runAs OAuth client는 security_admin elevated), ws_access는 테이블 플래그만(OAuth 토큰에만 적용, client별 API 목록 없음 — M7.2 미결 항목 종료), OpenAPI는 라이브러리 없이 딕셔너리·Scripted REST에서 생성(호출자 read ACL 필드만), 테스트 컬렉션·케이스는 메타데이터(이관), 결과는 운영 데이터(본문 저장 안 함)
- 2026-12-04: M7.4 구현 중 결정. (1) OpenAPI 필드 노출 기준은 "조건 없이 통과하는 field read 규칙"(`canQueryField`와 같음) — 조건부 read 필드는 행마다 달라 스키마에서 뺀다. Scripted 문서도 호출자가 실행할 수 없는 operation(roles)은 넣지 않고, rest_endpoint ACL이 없으면 404. (2) runAs 토큰 TTL은 min(5분, client token_ttl), 발급마다 syslog INFO. 대상 client가 비활성·사용자 잠금이면 400 `INVALID_RUN_AS`. (3) 실행기 금지 헤더에 hop-by-hop·`Forwarded`·`X-Forwarded-*` 추가(client IP 위조 방지), 경로는 `.`·`..` 세그먼트·`%2e`·`%2f`·`%5c`·`{}` 거부. (4) 컬렉션 실행 전체 한도 5분(넘으면 남은 테스트는 실패로 기록), 실행 권한 오류(401·403)는 컬렉션 전체 실패. (5) 결과 저장은 system 컨텍스트(sys_created_by=실행자) — 결과 테이블에 create ACL을 두지 않는다. (6) 단언 값 비교는 값 노드끼리 문자열 비교(Table API 숫자·불리언 표기 차이 흡수). (7) Explorer 통합 테스트만 `RANDOM_PORT`(실제 포트로 자기 호출)
