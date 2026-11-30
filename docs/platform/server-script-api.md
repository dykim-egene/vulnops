# 서버 스크립트 API 레퍼런스 (초안)

> Business Rule, Script Include, Scripted REST, Scheduled Job에서 공통으로 사용하는 API.
> ServiceNow GlideRecord/GlideSystem 개념을 따르되 이름은 플랫폼 고유로 쓴다. 모든 호출은 실행 사용자의 ACL을 적용받는다.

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
| addQuery(field, [op], value) / addEncodedQuery(q) / addOrCondition | 조건 |
| orderBy / orderByDesc / setLimit / setOffset | |
| query() / next() / getRowCount() | |
| get(sysId) / static Record.get(table, sysId) | |
| getValue / setValue / getDisplayValue / getRef(field) | getRef는 참조 레코드 Record 반환 |
| insert() / update() / deleteRecord() | 각각 BR·ACL·감사·Update Set 캡처 경로 통과 |
| isNewRecord() / changes() / changesTo(field, v) / previous | Business Rule 전용 |
| setWorkflow(false) | **지원하지 않음** (BR 우회 금지) |

## gs (GlideSystem 대응)
`gs.info/warn/error(msg)` → syslog / `gs.getUserID()`, `gs.getUserName()`, `gs.hasRole(role)` / `gs.getProperty(name, default)` / `gs.nowDateTime()` / `gs.eventQueue(name, record, p1, p2)` / `gs.addErrorMessage(msg)` (폼에 표시) / `gs.getMessage(key, args)` (다국어)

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
- 규칙: 스크립트의 마지막 표현식이 내보내는 값이다. 지연 로딩되며 같은 실행 컨텍스트 안에서 캐시된다.
- 순환 include 감지 시 예외.
- `access=package_private`이면 같은 스코프에서만 include 가능.
- `client_callable=true`인 Include만 클라이언트의 `callInclude(name, method, params)`로 호출 가능하며, 이때 `sys_security_acl(type=script_include, operation=execute)`를 검사한다.

## Business Rule 실행 컨텍스트
- 전역 변수: `current`, `previous`(update/delete), `action`(insert/update/delete/query)
- before에서 `current.setAbortAction(true)` → 저장 중단 + 메시지
- async는 커밋 후 작업 큐에서 실행 (사용자 = 트리거한 사용자)

## RestMessage (Outbound, M7)
```js
const res = new RestMessage('x_vuln.NvdApi', 'getCve').setParam('cve', 'CVE-2026-1234').execute();
res.getStatusCode(); res.getBody();
```
