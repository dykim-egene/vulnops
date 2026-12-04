# P-10: REST — Table API, Scripted REST, REST API Explorer, Outbound, 연계 인증

> 상태: APPROVED (M7, 2026-12-04) · 마일스톤: M2(Table API) / M7.1 Scripted REST · M7.2 OAuth · M7.3 Outbound·자격증명·원격 Update Set · M7.4 Explorer·OpenAPI · 참조: `.claude/rules/api-contract.md`, P-05(ACL), P-06(스크립트), `docs/platform/server-script-api.md`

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

## 5. 연계 인증 (M7)
- 연계 사용자: `sys_user.user_type=integration` (UI 로그인 불가)
- OAuth 2.0 Client Credentials: `sys_oauth_client`(client_id, secret_hash, user, scopes, token_ttl, allowed_ips) → Access Token(JWT) 발급 `POST /oauth/token`
- 정적 API Key는 지원하지 않는다 (2026-12-04 결정)
- 토큰 요청의 테넌트: client_id를 `{tenant}.{난수}` 형식으로 발급해 client_id에서 결정 (2026-12-04 결정)
- 클라이언트별 Rate limit, 호출 로그(`sys_api_log`: client, path, status, duration — 본문 저장 금지)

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
- [ ] OAuth 토큰으로 연계 사용자 권한 범위 내 CRUD, UI 로그인 시도 거부
- [ ] Outbound REST가 allowlist 밖 호스트·사설 IP 호출 시 차단

## 8. 범위 밖
- GraphQL, SOAP, Webhook 수신 전용 UI(추후), Import Set API(P-14)

## 9. 결정 로그
- 2026-11-26: 초안. 응답 래퍼는 `{result}` + 헤더 페이징으로 통일
- 2026-12-01: M2 Table API 범위를 CRUD+목록 쿼리로 한정. stats/openapi/batch·`view` 파라미터·`ws_access`는 M5/M7로 이월 (P-03 §7)
- 2026-12-04: M7 승인 (사용자 결정). 4단계·단계마다 PR: M7.1 Scripted REST(+x_vuln 전이 API) → M7.2 OAuth Client Credentials·호출 로그·Rate limit → M7.3 Outbound REST·sys_credential(AES-GCM, `VULNOPS_MASTER_KEY`)·SSRF·원격 Update Set 가져오기(P-07) → M7.4 REST API Explorer·테스트 케이스·OpenAPI 자동 생성·`ws_access`. OAuth 테넌트는 client_id(`{tenant}.{난수}`)로 결정. 정적 API Key 미지원. stats·batch는 필요해지는 시점(대시보드·P-15)으로 이월
- 2026-12-04: M7.1 Scripted REST 상세(§3). 공개(인증 없는) API는 지원하지 않는다. 트랜잭션은 레코드 엔진 호출 단위(요청 단위 원자성은 필요 시 별도 결정). 응답은 api-contract대로 `{result}` 래퍼
- 2026-12-04: M7.1 구현. 레코드 엔진 오류는 스크립트가 잡지 않으면 상태 코드 유지(전이 API가 BR을 복사하지 않고 그대로 409를 돌려주도록). 매칭은 가장 구체적인 경로 → 메서드 없으면 덜 구체적인 경로. baseline-core 1.9.0 / baseline-security 1.5.0(`*` rest_endpoint, 정의 테이블 admin·script_admin) / baseline-system 1.3.0(스크립트 > Scripted REST API 메뉴·폼)
