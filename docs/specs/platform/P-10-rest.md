# P-10: REST — Table API, Scripted REST, REST API Explorer, Outbound, 연계 인증

> 상태: DRAFT · 마일스톤: M2(Table API) / M7(나머지) · 참조: `.claude/rules/api-contract.md`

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

## 3. Scripted REST (M7)
- 정의: `sys_ws_definition`(scope, api_id, base_path, default_version, active) / `sys_ws_operation`(http_method, relative_path, script, requires_auth, acl, roles, produces/consumes, version)
- URL: `/api/v1/x/{scope}/{api_id}/{relative_path}` (버전 지정: `/api/v1/x/{scope}/{api_id}/v2/...`)
- 스크립트 시그니처:
```js
(function process(request, response) {
  const id = request.pathParams.id;
  const body = request.body;            // JSON 파싱 결과
  const r = Record.get('x_vuln_finding', id);
  if (!r) { response.setStatus(404); return; }
  response.setBody({ number: r.getValue('number'), state: r.getValue('state') });
})(request, response);
```
- `request`: pathParams, queryParams, headers, body, user / `response`: setStatus, setHeader, setBody, setContentType
- 스크립트에서 Script Include 사용 가능 (`include()`)
- Scripted REST 정의도 메타데이터 → Update Set 캡처 대상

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
- 정적 API Key는 지원하지 않거나 비활성 기본값 (결정 필요)
- 클라이언트별 Rate limit, 호출 로그(`sys_api_log`: client, path, status, duration — 본문 저장 금지)

## 6. Outbound REST (M7)
- `sys_rest_message`(endpoint, auth: none/basic/oauth/credential) + `sys_rest_message_fn`(method, path, headers, body template `${param}`)
- 자격증명은 `sys_credential`에 암호화 저장(마스터 키는 환경변수/KMS), 스크립트에 평문 노출 금지
- SSRF 방지: 허용 호스트 목록(`sys_properties: rest.outbound.allowlist`), 사설 IP 대역 기본 차단
- 스크립트: `new RestMessage('scope.Name', 'fn')` (server-script-api.md)

## 7. 인수 조건
- [ ] 사용자 정의 테이블 생성 직후 Table API로 CRUD 가능 (추가 코드 없음)
- [ ] read ACL 없는 필드는 응답에서 제외, write ACL 없는 필드 수정 시 403
- [ ] `If-Match` 불일치 PATCH 시 409
- [ ] Encoded Query `ORDERBYDESC` 정렬과 `IN`, `LIKE`, `ISEMPTY` 연산자 동작
- [ ] Scripted REST에서 include 사용, 정의된 roles 없는 사용자 호출 시 403
- [ ] Explorer에서 저장한 테스트 컬렉션 재실행 시 결과 이력 기록
- [ ] OAuth 토큰으로 연계 사용자 권한 범위 내 CRUD, UI 로그인 시도 거부
- [ ] Outbound REST가 allowlist 밖 호스트·사설 IP 호출 시 차단

## 8. 범위 밖
- GraphQL, SOAP, Webhook 수신 전용 UI(추후), Import Set API(P-14)

## 9. 결정 로그
- 2026-11-26: 초안. 응답 래퍼는 `{result}` + 헤더 페이징으로 통일
- 2026-12-01: M2 Table API 범위를 CRUD+목록 쿼리로 한정. stats/openapi/batch·`view` 파라미터·`ws_access`는 M5/M7로 이월 (P-03 §7)
