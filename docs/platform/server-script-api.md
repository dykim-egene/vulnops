# 서버 스크립트 API 레퍼런스

> Business Rule, Script Include, ACL script, 백그라운드 스크립트(P-06), Scripted REST(P-10 M7.1)와 Scheduled Job(이후)에서 공통으로 사용하는 API.
> ServiceNow GlideRecord/GlideSystem 개념을 따르되 이름은 플랫폼 고유로 쓴다. 모든 호출은 실행 사용자의 ACL을 적용받는다.
> 구현: `server/.../platform/script/` (prelude `resources/script/prelude.js`, 호스트 객체 `script/api/`). 샌드박스: ADR-003.

## Record (GlideRecord 대응)
```js
const r = new Record('x_vuln_finding');
r.addQuery('severity', 'CRITICAL');
r.addEncodedQuery('state!=closed^due_date<javascript:gs.nowDateTime()');  // 지원 범위는 P-03
r.orderByDesc('sys_created_on');
r.setLimit(50);
r.query();
while (r.next()) {
  gs.info(r.getValue('number') + ' ' + r.getDisplayValue('assigned_to'));
}
const one = Record.get('x_vuln_finding', sysId);   // 없거나 ACL 거부 시 null
one.setValue('state', 'in_progress');
one.update();                                       // sys_mod_count 충돌 시 예외
```
| 메서드 | 설명 |
|---|---|
| addQuery(field, [op], value) / addOrCondition(field, [op], value) / addEncodedQuery(q) | 조건. op는 Encoded Query 연산자(`=`, `!=`, `<`, `<=`, `>`, `>=`, `IN`, `NOT IN`, `STARTSWITH`, `ENDSWITH`, `LIKE`, `NOT LIKE`, `ISEMPTY`, `ISNOTEMPTY`, `BETWEEN`, `SAMEAS`, `NSAMEAS`, `ANYTHING`). 배열 값은 `,`로 합침, 값 안의 `^`는 자동 이스케이프. addOrCondition은 바로 앞 조건과 OR |
| orderBy / orderByDesc / setLimit / setOffset | setLimit 기본·상한 1000 |
| query() / next() / hasNext() / getRowCount() | getRowCount = 이번 조회로 가져온 행 수 |
| get(sysId) / static Record.get(table, sysId) | 없거나 ACL 거부면 false / null |
| getValue(field) | 숫자 필드 → number, boolean → boolean, 그 밖(문자열·sys_id·날짜 ISO-8601 UTC·JSON) → string, 값 없음 → null |
| setValue(field, value) | 문자열·숫자·불리언·null 또는 Record(→ sys_id). 표준 컬럼(sys_*)은 거부 |
| getDisplayValue(field) / getRef(field) | 날짜 표시값은 테넌트 형식·실행 사용자 TZ(P-19 §4.1), 계산에는 getValue(ISO UTC). getRef는 참조 레코드 Record (없거나 ACL 거부면 null) |
| getUniqueValue() / getTableName() / getEncodedQuery() | |
| insert() / update() / deleteRecord() | 각각 BR·ACL·감사·Update Set 캡처 경로 통과. update()는 읽은 뒤 바뀌었으면 409 충돌 |
| isNewRecord() / isValidRecord() | |
| changes([field]) / changesTo(field, v) | BR의 current: previous와 비교. 그 밖: 이 객체에서 setValue한 필드 |
| setAbortAction(true) | before BR의 current 전용 → 409 `RECORD_ABORTED` (메시지 = gs.addErrorMessage 내용) |
| setWorkflow(false) | **지원하지 않음** (BR 우회 금지) |
## gs (GlideSystem 대응)
| 메서드 | 설명 |
|---|---|
| gs.info / warn / error / debug(...args) | syslog (최상위 실행이 끝날 때 별도 트랜잭션으로 기록 — 스크립트 오류로 롤백돼도 남는다). 한 실행 200건, 메시지 4000자 상한. 시스템 속성 `vulnops.syslog.min_level`보다 낮은 수준은 저장하지 않는다 |
| gs.getUserID() / gs.getUserName() / gs.hasRole(role) | 실행 사용자 (system 컨텍스트는 hasRole 항상 true) |
| gs.getProperty(name, [default]) | `sys_properties` 값(문자열). 서버 스크립트는 private 속성도 읽는다 |
| gs.nowDateTime() | 현재 UTC ISO-8601(초 단위, 예 `2026-12-01T09:00:00Z`) — Encoded Query 값으로 그대로 사용 가능 |
| gs.addErrorMessage(msg) | abort 시 응답 메시지 (폼 표시는 P-08) |
| gs.getMessage(key, [args]) | `sys_ui_message` 문구를 실행 사용자 언어로 (P-19). 호출한 스크립트의 스코프 → global, 사용자 언어 → 테넌트 기본 언어 → en 순으로 찾고 없으면 key. `args`는 배열 또는 값 하나이며 `{0}`, `{1}` 자리에 들어간다 |
| gs.eventQueue | 아직 없음 (P-12) |

## include() — Script Include 사용
```js
// sys_script_include: name=VulnUtils, api_name=x_vuln.VulnUtils
class VulnUtils {
  static severityFromCvss(score) {
    if (score == null) return null;
    if (score >= 9.0) return 'CRITICAL';
    if (score >= 7.0) return 'HIGH';
    if (score >= 4.0) return 'MEDIUM';
    if (score > 0)    return 'LOW';
    return 'INFO';
  }
}
// 스크립트 마지막 표현식 = 내보낼 심볼
VulnUtils;
```
```js
// 같은 스코프: include('VulnUtils') / 다른 스코프: include('x_vuln.VulnUtils')
const VulnUtils = include('VulnUtils');
current.setValue('severity', VulnUtils.severityFromCvss(current.getValue('cvss_score')));
```
- 규칙: 스크립트의 마지막 표현식이 내보내는 값이다 (스크립트를 블록 `{ … }`으로 감싸 실행 — `class`·`let`·`const`는 블록 안에 갇힌다). 지연 로딩되며 같은 실행 안에서 캐시된다.
- 이름만 쓰면 호출한 스크립트의 스코프 → `global` 순으로 찾는다. `api_name`은 저장 시 `{scope}.{name}`으로 자동 설정.
- 순환 include 감지 시 예외 (`순환 include: a → b → a`, syslog·백그라운드 결과에 표시).
- `access=package_private`이면 같은 스코프에서만 include 가능.
- `client_callable=true`인 Include만 클라이언트의 `callInclude(name, method, params)`로 호출 가능하며, 이때 `sys_security_acl(type=script_include, operation=execute)`를 검사한다.

## Business Rule 실행 컨텍스트
- 스크립트는 함수 본문으로 실행된다: 인자 `current`, `previous`(update/delete), `action`(insert/update/delete/query/display), `g_scratchpad`(display). `return`으로 조기 종료 가능.
- before의 `current.setValue()`는 엔진이 그대로 저장한다 (current.update() 불필요·금지). after에서는 값 변경 불가.
- delete BR의 `current`는 지울 레코드의 사본.
- query BR(when=query, 또는 before + action_query): `current.addQuery()`로 추가한 조건이 목록·단건 조회에 AND로 붙는다. system 컨텍스트 조회에는 적용하지 않는다.
- display BR: `g_scratchpad.x = …` (폼 전달은 P-08).
- 순서: 테이블 계층(부모 포함) BR 전체를 order → name 순. `condition`(Encoded Query, `javascript:` 값 가능)이 맞을 때만 실행.
- before에서 `current.setAbortAction(true)` → 저장 중단 + 409.
- 오류(예외·구문 오류·시간 초과): before·after 모두 트랜잭션 롤백, 응답은 500 `SCRIPT_ERROR`/`SCRIPT_TIMEOUT` 일반 메시지, 상세는 syslog.
- async BR은 저장이 커밋된 뒤 작업 큐(`sys_job`)에서 실행한다 (P-12 §A.4).
  - 조건은 저장할 때 검사한다. 실행 사용자는 저장한 사용자이고 Role은 실행할 때 다시 계산한다(elevate 제외). 로그인 처리처럼 사용자가 없는 플랫폼 내부 저장은 동기 BR과 같이 system으로 실행한다.
  - `current`는 실행 시점의 최신 레코드, `previous`는 저장할 때의 이전 값. `current.changes()`는 둘을 비교한다. 그 사이 레코드가 삭제됐거나 BR이 꺼졌으면 실행하지 않는다.
  - `current.update()`·`deleteRecord()`를 쓸 수 있고 호출마다 커밋된다. `setAbortAction`은 효과가 없고 syslog에 경고를 남긴다.
  - 제한 시간 60초(`vulnops.script.async-timeout`). 실패해도 자동 재시도하지 않는다 (`sys_job.state=failed`).
  - async BR이 다시 async BR을 일으키는 깊이는 5까지. 넘으면 등록하지 않고 syslog에 남긴다.
  - Update Set Commit·Back out과 Package Loader 적용 중에는 등록하지 않는다.
- `gs.startWorkflow(name, record, inputs)`: 수동·API 트리거 워크플로우를 시작하고 실행 sys_id를 돌려준다 (P-13 §14.1). `record`는 Record 객체 또는 null, `inputs`는 워크플로우가 선언한 입력 변수 객체다. 시작 API와 같은 검사(트리거 Role, 대상 레코드 읽기 권한과 조건, 입력, 진행 중 실행)를 하고 실패하면 오류다. 현재 트랜잭션에 들어가므로 저장이 롤백되면 실행도 없다.
- `gs.eventQueue(name, record, parm1, parm2)`: 등록부(`sysevent_register`)에 있는 이벤트를 발생시킨다 (P-12 §A.7). `record`는 Record 객체 또는 null, parm은 각각 4,000자까지다. 현재 트랜잭션에 들어가므로 저장이 롤백되면 이벤트도 없다. 등록하지 않은 이름이나 등록부와 다른 테이블의 레코드는 오류다. Update Set Commit·Back out 중에는 발생하지 않는다.
- 스크립트 액션(`sysevent_script_action`)의 스크립트는 `event`(name, table, document, parm1, parm2 — 읽기 전용)와 `current`(대상 레코드의 최신 값, 없으면 null)를 받는 함수 본문이다. 권한·제한 시간·재시도 규칙은 async BR과 같다.
- 예약 작업(`sysauto_script`)의 스크립트는 인자 없는 함수 본문이다 (P-12 §A.5). 정의의 `run_as` 사용자 권한으로 실행하고 레코드 저장은 호출마다 커밋된다. 제한 시간은 정의에서 정한다(기본 60초, 최대 300초). `gs.info` 등의 로그는 syslog와 실행 기록(`sysauto_run.log`, 4,000자)에 남는다.
- Package Loader 적용 중에는 스크립트 BR을 실행하지 않는다.

## ACL script · condition 동적 값
- ACL `script`: 함수 본문, 인자 `current`(판정 대상 레코드 사본, execute ACL은 null). `answer = true` 또는 `return true`. 오류·시간 초과는 거부.
- condition의 `javascript:표현식`(예 `opened_at>javascript:gs.nowDateTime()`)은 실행 사용자로 평가해 값으로 치환한다. 표현식 안에 `^`를 쓸 수 없다.

## 제한 (ADR-003, `vulnops.script.*` 운영 설정)
- 최상위 실행(중첩된 BR·include·ACL script 포함) 5초(상한 30초), 문장 수 1억, BR 중첩 깊이 10, 전체 프레임 50.
- 저장 시 구문 검사: `internal_type=script` 필드와 condition의 `javascript:` 표현식 → 실패면 422 `SCRIPT_SYNTAX_ERROR` (`errors[].message`에 줄·열).
- 전역은 `Record`, `gs`, `include`와 표준 JS 내장 객체만. `Java`, `Packages`, `load`, `print`, `require` 없음.

## 플랫폼 API
- `POST /api/v1/script/validate` `{script, type?}` (admin·script_admin) — type: business_rule(기본)/script_include/acl/background/expression
- `POST /api/v1/script/background` `{script}` (admin) → `{result, error, line, logs[], durationMs}`. 본문은 sys_audit(`sys_script_background`)에 기록. `vulnops.script.background-enabled=false`면 404. RecordService 호출마다 커밋된다 (오류 전 변경은 남음)
- `POST /api/v1/ajax/{apiName}/{method}` 본문 = 인자 JSON → `{result}`. client_callable 아니면 403 `NOT_CLIENT_CALLABLE`, execute ACL(`type=script_include`, name = apiName → `*`) 거부면 403. baseline은 `*` execute = admin

## Scripted REST operation (P-10 §3, M7.1)
- `sys_ws_operation.script`는 BR처럼 **함수 본문**으로 실행된다: 인자 `request`, `response`. `return`으로 조기 종료.
- 실행 사용자 = 호출자 (Record API에 ACL 적용), 스코프 = API(definition) 스코프 → `include('Name')`은 그 스코프 → global 순.
```js
// POST /api/v1/x/x_vuln/findings/{id}/transition  body {"state": 2}
const r = Record.get('x_vuln_finding', request.pathParams.id);
if (!r) { response.setError(404, '취약점을 찾을 수 없습니다'); return; }
r.setValue('state', request.body.state);
r.update();                       // BR abort → 409 RECORD_ABORTED, ACL 거부 → 403 (잡지 않으면 그대로 응답)
response.setBody({ number: r.getValue('number'), state: r.getValue('state') });   // → {"result": {...}}
```
| request (동결된 JS 값) | 설명 |
|---|---|
| method / path | HTTP 메서드 / `/api/v1/x/{scope}/{api_id}[/v{n}]` 이후 경로 |
| pathParams | `{param}` 값 (URL 디코딩) |
| queryParams | 이름 → 문자열 배열 |
| headers | 소문자 이름 → 값 (`authorization`·`cookie`·`proxy-authorization` 제외) |
| body | JSON 본문 (없으면 null) |
| user | `{ sysId, userName }` |

| response | 설명 |
|---|---|
| setStatus(code) | 200~599. 기본: 본문 있으면 200, 없으면 204 |
| setHeader(name, value) | `X-*`, `Location`, `Cache-Control`만 (그 밖은 스크립트 오류 → 500) |
| setBody(value) | JSON 직렬화 값 (Record 객체는 sys_id), 1 MiB 이하 |
| setError(status, detail) | 400~599, RFC 9457 오류 (`code`=`SCRIPTED_REST_ERROR`, `detail`) |
- 스크립트 오류·시간 초과는 500 일반 메시지(상세는 syslog `rest:{scope}/{api_id}`). 레코드 엔진 오류(403·404·409 등)는 상태 코드를 유지한다.
- 트랜잭션은 레코드 엔진 호출마다 커밋 (요청 단위 원자성 없음).
- 구문 검사 type: `rest_operation` (`POST /api/v1/script/validate`).

## 워크플로우 스크립트 스텝 (P-13 §7.1, M8.4d-1)
```js
// 함수 본문. inputs = 스텝 설정의 입력({{…}} 치환 후, 읽기 전용), outputs = 다음 스텝에 남길 값
var gr = new Record('sys_user');
gr.addQuery('user_name', inputs.requester);
gr.query();
outputs.manager = gr.next() ? String(gr.getValue('manager')) : null;
outputs.score = include('RiskScore').calc(inputs.severity);   // Script Include는 include()로
```
- 실행 사용자(워크플로우 `run_as` 또는 시작한 사용자) 권한으로 실행하고 ACL·BR이 그대로 적용된다
- 스텝 설정에 선언한 `outputs` 이름만 남는다. 기본 10초, 최대 60초
- `RestMessage`는 실행하지 않고 `haveError()=true`, 오류 코드 `NOT_ALLOWED`를 돌려준다. 외부 호출은 REST 스텝을 쓴다
- 스크립트 글에 `{{…}}`를 쓸 수 없다. 값은 입력으로 넘긴다

## 데이터 가져오기 스크립트 (P-14 §6, M9)
```js
// 변환 맵 before_script: row = 원본 행(읽기 전용), target = 저장할 레코드, action = 'insert' | 'update'
if (row.risk === '0') { transform.skip('Informational'); return; }
if (action === 'insert') target.setValue('state', 1);
// 필드 매핑 script(value_from=script): row를 받아 값을 return. null·undefined는 빈 값
return row.host.toLowerCase();
```
- `transform.skip(이유)` 이 맵만 건너뜀 / `transform.skipRow(이유)` 행 전체를 건너뛰고 앞 맵의 변경도 되돌림 / `transform.error(이유)` 행 오류. 스크립트가 끝난 뒤 엔진이 처리한다
- 실행 사용자(실행한 사람) 권한, `include()`는 정의의 스코프에서 찾는다. `RestMessage`는 `NOT_ALLOWED`
- 스크립트가 실패하면 행 오류이고 행에는 줄 번호만 남는다 (상세는 syslog)

## RestMessage (Outbound, M7.3 — P-10 §6)
```js
const res = new RestMessage('x_vuln.NvdApi', 'getCve')   // sys_rest_message scope.name + 함수 이름
  .setParam('cve', 'CVE-2026-1234')                      // 템플릿 ${cve} (path·query는 URL 인코딩)
  .setQueryParameter('resultsPerPage', 1)
  .setRequestHeader('Accept', 'application/json')        // Authorization·Cookie·Host·Proxy-* 금지
  .execute();                                            // 동기. 한 실행에서 vulnops.rest.outbound.max_calls_per_execution회까지
if (res.haveError()) gs.warn(res.getErrorCode() + ' ' + res.getErrorMessage());
res.getStatusCode(); res.getBody(); res.getHeader('Content-Type');
```
- 인증은 메시지의 `credential_alias`로 플랫폼이 붙인다. 스크립트는 자격증명 값을 읽을 수 없다
- 호스트는 시스템 속성 `vulnops.rest.outbound.allowlist`에 있어야 하고, 사설·루프백·메타데이터 IP는 항상 차단된다
- 차단·시간 초과·연결 오류는 예외가 아니라 `haveError()=true`, `getStatusCode()=0`. 오류 코드: `BLOCKED_HOST`, `BLOCKED_ADDRESS`, `TIMEOUT`, `CONNECTION`, `RESPONSE_TOO_LARGE`(5MB), `CREDENTIAL`, `INVALID_REQUEST`, `CALL_LIMIT`
- timeout은 함수의 `timeout_ms` → `vulnops.rest.outbound.timeout_ms` 순이며 남은 스크립트 실행 시간을 넘지 않는다
