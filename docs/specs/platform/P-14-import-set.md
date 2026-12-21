# P-14: 데이터 가져오기 (Import Set / Transform Map)

> 상태: DONE (2026-12-21) · 1~3단계 2026-12-17 · 4단계 x_vuln 1.5.0 2026-12-21 · 마일스톤: M9 · 참조: P-03 §5(쓰기 경로), P-05(ACL), P-06·ADR-003(스크립트), P-07, P-10 §5.4(연계 토큰), P-11 §A(감사), P-12 §A(작업 큐), P-13 §10(시험), A-01(첫 사용처), A-02(M13 CMDB 적재)
> 명칭: 테이블·API 이름은 현재 규칙대로 두고 서비스나우 고유 명칭 대체는 M12(ADR-007)에서 한다.

## 1. 목적
- 외부 파일(스캐너 결과, 자산 목록)을 올리면 **임시 행으로 저장 → 변환 규칙 적용 → 대상 테이블에 생성 또는 갱신**한다.
- 같은 데이터를 다시 가져와도 중복이 생기지 않는다. 일치 키로 기존 레코드를 찾아 갱신한다.
- 가져오기 정의는 메타데이터 레코드다. 새 스캐너는 Java 코드 없이 정의를 추가해 지원하고, Update Set·앱 패키지로 옮긴다.
- 첫 사용처는 취약점 관리(A-01)다. M13 CMDB도 같은 기능으로 적재한다.

## 2. 전체 흐름
```
파일 업로드 → 형식 확인·해석 → 임시 행(sys_import_row) → [미리 실행] → 실행(작업 큐, 50행 단위)
                                                              행마다: 맵 1(자산) → 맵 2(CVE) → 맵 3(취약점)
                                                              → 행별 결과·오류 → 완료 이벤트
```
- **저장은 모두 레코드 엔진을 거친다.** ACL, Business Rule, 감사가 화면에서 저장할 때와 똑같이 적용되고 끄는 옵션은 없다.
- **실행 사용자는 파일을 올린 사람**이다 (P-12 §A.3). 가져오기로 자기 권한보다 많은 일을 할 수 없다.

## 3. 데이터 모델
정의 3개는 메타데이터(`update_synch=true`, 스코프 보유), 실행 2개는 운영 데이터(`update_synch=false`)다.

### 3.1 sys_import_source (가져오기 정의)
| 컬럼 | 타입 | 설명 |
|---|---|---|
| name | string(100) | 화면에 보이는 이름. 필수 |
| api_name | string(100) | `{스코프}.{이름}`. unique, 만든 뒤 변경 불가. API 경로에 쓴다 |
| format | choice | `csv` / `xml` / `json` |
| charset | choice | `utf-8`(기본) / `ms949`. CSV만. BOM은 자동으로 제거 |
| delimiter | choice | `comma`(기본) / `semicolon` / `tab`. CSV만 |
| row_path | string(255) | 행이 되는 요소 (XML 필수, JSON은 최상위가 배열이면 비움, §4.2·4.3) |
| columns | json | 추출할 컬럼 `[{name, path}]`. CSV는 비우면 머리글 전체, XML·JSON은 필수. `path`를 비우면 `name`과 같다 |
| split_column | string(80) | 이 컬럼에 값이 여러 개면 값마다 행을 나눈다 (한 항목에 CVE가 여러 개일 때) |
| roles | string(255) | 이 정의로 가져올 수 있는 Role (쉼표 구분). 비우면 admin만 |
| active | boolean | 기본 true |
| description | string(1000) | |

### 3.2 sys_transform_map (변환 맵)
정의 하나에 맵을 여러 개 두고 `order` 순서로 실행한다. 앞 맵이 만든 자산을 뒤 맵이 참조할 수 있다.

| 컬럼 | 타입 | 설명 |
|---|---|---|
| name / source / order / active | | `source`는 sys_import_source 참조. `order` 기본 100 |
| target_table | string(80) | 대상 테이블 (§7.3의 제한) |
| match_filter | conditions | 일치 키로 찾을 때 더하는 조건. 예: 종료되지 않은 건만 |
| on_match | choice | `update`(기본) / `skip` |
| on_no_match | choice | `insert`(기본) / `skip` |
| on_empty_key | choice | 일치 키 값이 비었을 때 `error`(기본) / `skip` |
| before_script | script | 저장 직전에 실행 (§6) |

### 3.3 sys_transform_entry (필드 매핑)
| 컬럼 | 타입 | 설명 |
|---|---|---|
| map / order / active | | `map`은 sys_transform_map 참조 |
| target_field | string(80) | 대상 필드. 맵 안에서 unique |
| value_from | choice | `column` / `constant` / `script` |
| source_column / constant_value / script | | `value_from`에 맞는 하나만 쓴다 |
| match_key | boolean | 일치 키. 여러 개면 모두 같아야 일치한다 |
| apply_on | choice | `both`(기본) / `insert` / `update`. 예: 상태·담당자는 새로 만들 때만 |
| on_empty | choice | 원본 값이 비었을 때 `ignore`(기본, 기존 값 유지) / `clear` / `error` |
| value_map | json | 값 바꾸기. 예 `{"4": "CRITICAL", "3": "HIGH"}` |
| reference_field | string(80) | 참조 필드일 때 대상 테이블에서 찾을 필드. 예 `cve_id`. 비우면 표시 필드 |
| on_invalid | choice | 참조가 없거나 선택 값이 목록에 없을 때 `error`(기본) / `ignore` |
| date_format / time_zone | string | 날짜 해석. 비우면 ISO-8601, 시간대가 없으면 테넌트 시간대 |
| truncate | boolean | 최대 길이를 넘으면 자르기. 기본 false(오류) |

### 3.4 sys_import_set (가져오기 1회)
number(`IMP`), source, file_name, file_size, state, requested_by, loaded_at, started_at, finished_at, total_rows, 결과별 건수(inserted·updated·unchanged·skipped·error), error
- 상태: `loaded`(임시 행 저장됨) → `queued` → `running` → `completed` / `completed_with_errors` / `cancelled` / `failed`
- 원본 파일은 저장하지 않는다. 첨부(P-11 §C, M8.1)가 생기기 전이고, 다시 실행할 때는 임시 행을 쓴다

### 3.5 sys_import_row (임시 행)
import_set, sequence(저장 순서, 1부터), row_number(원본에서 몇 번째 행인지. 나눈 행은 같은 번호), data(json: 컬럼 이름 → 문자열), state(`pending`·`done`·`error`·`skipped`), results(json: 맵마다 동작, 대상 테이블, 대상 sys_id), error
- 정의마다 임시 테이블을 만들지 않고 json 한 컬럼에 담는다. 서비스나우는 정의마다 테이블을 만들지만, 여기서는 스캐너 컬럼이 바뀔 때마다 런타임 DDL이 생기는 것을 피한다
- 대량이라 임시 행은 **고정 SQL로 묶어서 쓰고**, 감사와 BR 대상이 아니다(`no_audit=true`). 감사·첨부 본문과 같은 엔진 예외다 (§14 Q6). 대상 테이블에는 이 예외를 쓰지 않는다

## 4. 파일 해석
공통
- 값은 모두 문자열로 읽고 타입 변환은 매핑에서 한다. 앞뒤 공백은 지운다
- 상한(플랫폼 설정 `vulnops.import.*`, 고객이 바꿀 수 없음): 파일 25MB, 50,000행(나눈 뒤 기준), 컬럼 200개, 값 하나 64KB, 임시 행 전체 100MB(저장하는 JSON 기준). 하나라도 넘으면 아무것도 저장하지 않고 거부한다. 잘라서 받지 않는다
- 전체 크기 상한은 `../` 값과 `split_column`이 값을 행마다 복사하기 때문에 둔다. 64KB 값 하나가 50,000행에 복사되면 3GB가 된다
- `split_column`은 줄바꿈·쉼표·세미콜론으로 나누고 중복 값은 한 번만 쓴다
- 파일 형식은 정의의 `format`으로 정하고 요청의 Content-Type을 믿지 않는다. NUL 바이트가 있으면 거부하고 압축 파일은 받지 않는다
- 형식 오류는 줄 번호와 함께 400으로 알린다
- **새 라이브러리를 쓰지 않는다.** XML은 JDK의 StAX, JSON은 이미 쓰는 Jackson, CSV는 작은 해석기를 직접 만든다

### 4.1 CSV
- RFC 4180(따옴표 안의 줄바꿈·구분자·`""`). 첫 줄은 머리글이며 비었거나 중복된 머리글은 거부한다. 컬럼 수가 다른 행은 그 행만 오류로 남긴다

### 4.2 XML
- DTD와 외부 엔티티를 모두 끈다(XXE, 엔티티 폭탄). DOCTYPE이 있으면 거부한다. 중첩은 50단계까지
- 경로는 XPath가 아니라 아래 문법만 받는다: `이름`, `이름/이름`, `@속성`, `../`, `이름[@속성=값]`
- Nessus 예: `row_path`는 `/NessusClientData_v2/Report/ReportHost/ReportItem`

| 컬럼 | path |
|---|---|
| host | `../@name` |
| host_ip | `../HostProperties/tag[@name=host-ip]` |
| plugin_id | `@pluginID` |
| cve | `cve` (여러 개면 줄바꿈으로 이어 붙이고 `split_column`으로 나눈다) |

- 앞에서부터 한 번만 읽으므로 `../` 값은 행보다 **앞에 나온 것만** 쓸 수 있다

### 4.3 JSON
- 최상위가 객체 배열이거나, `row_path`(예 `data.items`)가 배열을 가리켜야 한다. 컬럼 path는 점으로 내려간다(`asset.hostname`)

## 5. 변환 규칙
### 5.1 행 하나의 처리
1. 맵마다 매핑을 계산한다
2. `match_key` 필드와 `match_filter`로 기존 레코드를 찾는다
   - 0건 → `on_no_match`, 1건 → `on_match`
   - **2건 이상 → 행 오류.** 임의로 하나를 고르지 않는다
   - 키가 없는 맵은 항상 새로 만든다 (화면에서 경고)
   - 실행 사용자가 읽을 수 없는 레코드는 찾지 못한다. 이때 생기는 중복은 unique 제약이나 BR이 막는다
3. `before_script`를 실행하고 저장한다. 바뀐 값이 없으면 저장하지 않고 `unchanged`로 센다 (P-03)

### 5.2 행 단위 원자성
- 행 하나는 savepoint 하나다. 맵 3개 중 하나라도 실패하면 **그 행의 변경을 모두 되돌리고** 다음 행으로 간다. 자산만 생기고 취약점은 없는 상태를 남기지 않는다
- 이 방식으로 BR abort가 다른 행을 함께 되돌리던 A-01 §11의 문제를 없앤다

### 5.3 실행 (작업 큐)
- 50행씩 나눈 작업을 실행을 시작할 때 **한 번에 모두 등록한다.** 작업이 다음 작업을 만들면 깊이 제한 5(P-12 §A.3)에 걸린다
- 작업 방식은 트랜잭션이다. 묶음의 저장과 행 상태, 작업 완료를 함께 커밋하므로 서버가 꺼져도 중복 없이 이어서 실행된다
- 테넌트마다 **한 번에 하나의 가져오기만** 실행하고 나머지는 `queued`로 기다린다(같은 `group_key`). 두 가져오기가 동시에 같은 자산을 만드는 것을 막고, 작업 자리 하나를 다른 일에 남긴다
- 자동 번호의 카운터 행은 커밋할 때까지 잠긴다. 묶음이 길면 그동안 다른 사용자가 같은 번호를 쓰는 테이블에 저장하지 못하고 기다린다. 목표는 2초 이하이고 1단계 측정으로 50행으로 정했다. 2단계에서 실제 엔진으로 다시 쟀다 (결정 로그)
- 취소하면 남은 묶음을 실행하지 않는다. 이미 저장한 묶음은 되돌리지 않는다. 취소한 가져오기를 다시 실행하면 처리하지 않은 행부터 이어서 한다
- 실패한 행만 다시 실행할 수 있다. 정의를 고친 뒤에는 현재 정의로 실행한다. 파일 해석 오류 행은 다시 실행해도 같으므로 대상이 아니다
- 실행할 수 있는 상태: 실행은 `loaded`·`cancelled`, 실패한 행만 다시는 `completed_with_errors`·`failed`·`cancelled`. 그 밖에는 409 `IMPORT_INVALID_STATE`
- 묶음 작업이 끝내 실패하거나 서버가 꺼져 작업이 정리되면 가져오기를 `failed`로 둔다. 다시 실행하면 이어서 한다

### 5.4 미리 실행
- 앞 100행(또는 고른 행)을 실제와 같은 코드로 실행하고 **항상 롤백한다**(`inRolledBackTransaction`). 행마다 생성·갱신·건너뜀·오류와 바뀔 필드의 이전 값·새 값을 보여 준다
- 작업·이벤트·메일 등록도 함께 롤백된다. 외부 호출(`RestMessage`)은 롤백할 수 없으므로 미리 실행에서는 BR 안에서도 막고 `NOT_ALLOWED`를 돌려준다
- 제한 시간 30초. 넘으면 그때까지의 결과를 보여 준다
- 실행 중(`queued`·`running`)에는 미리 실행할 수 없다(409)

## 6. 스크립트
```js
// before_script (함수 본문): row = 원본 행(읽기 전용), target = 대상 레코드, action = 'insert' | 'update'
if (row.risk === '0') { transform.skip('Informational'); return; }
if (action === 'update' && String(target.getValue('state')) === '3') {
  target.setValue('state', 7);          // 조치했는데 다시 발견됨 → 재개
}
```
- 매핑 스크립트(`value_from=script`)는 `row`를 받아 값을 `return`한다
- `transform.skip(이유)`: 이 맵만 건너뛴다. `transform.skipRow(이유)`: 행 전체를 건너뛰고 앞 맵의 변경도 되돌린다. `transform.error(이유)`: 행 오류
- 실행 사용자 권한, 동기 스크립트 제한(5초)을 따른다. `include()`는 정의의 스코프에서 찾는다. `RestMessage`는 쓸 수 없다
- 저장 후 스크립트는 두지 않는다. after BR이나 워크플로우를 쓴다

## 7. 권한과 보안
### 7.1 권한
| 작업 | 권한 |
|---|---|
| 정의·맵·매핑 편집 | `admin`, `script_admin` (스크립트가 들어가므로) |
| 가져오기, 미리 실행, 실행, 취소 | 정의의 `roles` + admin. 실행·취소는 자기가 올린 것만 (admin은 모두) |
| 가져오기 결과와 임시 행 보기 | 올린 사람과 admin |

- 실행하는 사람에게 정의 테이블의 ACL을 열지 않는다. 화면은 §8의 API로 이름과 형식만 받는다
- 임시 행은 Table API로 admin만 읽고 아무도 쓸 수 없다

### 7.2 데이터
- 로그와 syslog에 행의 값을 남기지 않고 행 번호와 필드 이름만 남긴다
- 임시 행에는 원본 값이 평문으로 남는다. 개인정보 필드 암호화(P-22, M9.5)가 감사 이력과 함께 이 테이블도 다뤄야 한다

### 7.3 대상 테이블 제한
- `sys_`로 시작하는 테이블과 메타데이터 테이블은 대상이 될 수 없다. 사용자·Role·ACL·스크립트를 파일로 바꾸는 길을 만들지 않는다
- 비밀 타입 필드와 읽기 전용 필드, 표준 컬럼에는 매핑할 수 없다. 저장할 때 400

## 8. API
| Method | Path | 설명 |
|---|---|---|
| GET | /api/v1/import/sources | 내가 쓸 수 있는 정의 목록 |
| POST | /api/v1/import/sources/{api_name}/sets?file_name=&run= | 본문 = 파일. 201 + 가져오기. `run=true`면 바로 실행 |
| POST | /api/v1/import/sets/{id}/preview | 미리 실행. `{rows: [번호]}` 선택 |
| POST | /api/v1/import/sets/{id}/run | 실행. `{only: "error"}`면 실패한 행만. 202 |
| POST | /api/v1/import/sets/{id}/cancel | 취소 |
| GET | /api/v1/import/sets/{id} | 상태와 건수 |
| GET | /api/v1/import/sets/{id}/rows?state=&limit=&offset= | 행별 결과 |
| POST | /api/v1/import/definitions/{sys_id}/sample | 매핑 편집: 본문 = 예시 파일. 컬럼과 앞 10행, 저장하지 않음 (admin·script_admin) |

- multipart는 쓰지 않는다 (P-11 §C.3과 같음). 받는 동안 DB 연결을 잡지 않고, 평문을 디스크에 쓰지 않도록 메모리에서 해석한다. nginx도 이 경로는 본문을 임시 파일로 쓰지 않는다. 서버 전체의 동시 업로드는 2건이고 넘으면 429. 본문을 받는 시간은 2분까지다
- **연계 토큰도 쓸 수 있다.** 허용 경로에 `/api/v1/import/**`를 추가해 스캐너나 CI가 결과를 바로 올리게 한다. 정의의 `roles`와 ACL은 같고, 맵의 대상 테이블 중 하나라도 `ws_access=false`면 403이다
- 오류 코드: `IMPORT_SOURCE_NOT_FOUND` 404(권한 없음도 같음), `IMPORT_FILE_TOO_LARGE` 413, `IMPORT_PARSE_ERROR` 400, `IMPORT_LIMIT_EXCEEDED` 400, `IMPORT_INVALID_STATE` 409, `IMPORT_SET_NOT_FOUND` 404(남의 것도 같음), `IMPORT_BUSY` 429, `IMPORT_UPLOAD_TIMEOUT` 408, `IMPORT_SOURCE_IN_USE` 409(가져온 기록이 있는 정의 삭제), `IMPORT_DEFINITION_INVALID` 409(실행할 때 다시 검사한 정의가 맞지 않음), `IMPORT_UPLOADER_INACTIVE` 409(올린 사람이 비활성)

## 9. 완료 알림과 정리
- 끝나면 이벤트 `import.completed`(parm1 = 상태, parm2 = 오류 건수)를 일으킨다. 메일은 알림(P-12 §B) 정의로 보낸다. 기본 알림은 올린 사람에게 보내며 꺼진 상태로 넣는다
- 보존: 끝난 가져오기와 임시 행은 `vulnops.import.retention_days`(기본 30일) 뒤 지운다(P-12 §A.6에 추가). 실행하지 않은 `loaded`도 같다
- **한 번에 많은 레코드가 생기면** async BR·워크플로우·SLA도 그만큼 실행된다. 알림 메일 중 레코드 등록·수정 알림은 보내지 않는다 (§14 Q4)

## 10. 화면
- **데이터 가져오기** (정의를 쓸 수 있는 사용자): 정의 선택 → 파일 선택·끌어다 놓기 → 읽은 행 미리보기 → [미리 실행] → [실행] → 진행률 → 결과 건수와 오류 행. 화면을 닫아도 실행은 계속된다
- **가져오기 이력**: 범용 목록 + 결과 패널(상태별 행, 원본 값, 만들어진 레코드 링크, [실패한 행 다시 실행], [취소])
- **가져오기 정의**(admin·script_admin): 범용 폼 + 매핑 편집 패널. 예시 파일을 올리면 컬럼 목록을 읽고, 원본 컬럼과 대상 필드를 표에서 연결한다. 이름이 같은 필드는 자동 연결을 제안한다. 예시 파일은 저장하지 않는다
- 문구는 en 원문 + `lang-ko`

## 11. A-01 적용 (x_vuln 1.5.0, 4단계에서 A-01 spec에 반영)
- 정의 `x_vuln.nessus`(XML)와 `x_vuln.findings_csv`(CSV 공통 양식), roles `x_vuln.analyst`
- 맵

| 순서 | 대상 | 일치 키 | 비고 |
|---|---|---|---|
| 100 | x_vuln_asset | hostname | |
| 200 | x_vuln_cve | cve_id | CVE가 없으면 건너뜀 |
| 300 | x_vuln_finding (CVE 있음) | asset + cve | `match_filter`: `active=true^ORstate=6` |
| 310 | x_vuln_finding (CVE 없음) | asset + scanner_ref | 위와 같음. CVE가 있으면 건너뜀 |

- 필드 추가: `scanner_ref`(스캐너의 항목 ID와 포트), `last_seen`(마지막으로 발견된 시각)
- **위험 수용(6) 건은 `active=false`지만 일치 대상에 넣는다.** 넣지 않으면 수용한 취약점이 스캔할 때마다 새로 생긴다. `last_seen`만 갱신한다
- 다시 발견됐을 때: open·in_progress·reopened는 갱신, resolved는 reopened로 전이, verified는 `last_seen`만 갱신(현재 전이 규칙에 verified → reopened가 없음), closed는 새 건 생성
- 주의
  - `state` 쓰기는 본인 할당 건이나 `x_vuln.admin`만 된다. analyst가 가져오면 남의 resolved 건의 재개가 행 오류가 된다 (§14 Q3)
  - 결재 중인 건은 `severity`·`cvss_score`가 잠겨 있어, 값이 달라지면 409로 행 오류가 된다. 결재가 끝난 뒤 실패한 행만 다시 실행한다
- 중복 방지 BR(`Dedupe on import`)은 그대로 둔다. 맵을 거치지 않는 입력의 안전장치다

## 12. 구현 순서 (단계마다 PR)
1. [x] 테이블, 해석기 3종, 업로드 API, 임시 행. 묶음 크기와 잠금 시간 측정 (2026-12-17)
2. [x] 변환 엔진(일치·참조·값 변환·스크립트), 실행·취소·재실행, 미리 실행, 이벤트, 레코드 알림 억제(P-12 §B), 보존 정리 (2026-12-17)
3. [x] 화면: 가져오기, 이력, 매핑 편집 (2026-12-17)
4. [x] A-01 1.5.0과 실제 형식의 예시 파일로 확인 (2026-12-21)

## 13. 인수 조건
해석
- [x] CSV: 따옴표 안의 줄바꿈·구분자, BOM, MS949 한글을 원본대로 읽음
- [x] XML: Nessus 형식에서 부모 요소의 값을 행에 넣고, CVE가 3개인 항목은 3행이 됨
- [x] DOCTYPE·외부 엔티티가 든 XML 거부. 크기·행·값 상한을 넘으면 거부하고 저장된 행 없음

변환
- [x] 같은 파일을 두 번 가져오면 두 번째는 새 레코드 0건, 바뀐 것이 없으면 감사도 없음
- [x] 앞 맵이 만든 자산을 같은 행의 뒤 맵이 참조. 뒤 맵이 실패하면 그 자산도 남지 않음
- [x] 한 행의 BR abort가 다른 행에 영향을 주지 않고, 오류 행에 BR 메시지가 남음
- [x] 일치가 2건이면 행 오류, 빈 키는 `on_empty_key`대로 처리
- [x] `apply_on`, `on_empty`, `value_map`, `on_invalid`, 날짜 형식·시간대가 각각 규칙대로 동작

실행
- [x] 묶음 처리 중 임대가 끊겨 다시 실행돼도 레코드가 중복되지 않음
- [x] 같은 테넌트의 가져오기 두 건은 차례로 실행되고, 다른 테넌트의 작업은 기다리지 않음 (묶음 작업은 모두 `group_key=import`. 차례 실행은 작업 큐의 group_key 규칙)
- [x] 취소 후 남은 묶음 미실행. 실패한 행만 다시 실행
- [x] 가져오기로 생기거나 바뀐 레코드의 등록·수정 알림은 발송되지 않고, 이벤트·SLA 알림은 발송됨
- [x] 미리 실행 후 레코드·번호·작업·이벤트·감사에 변화가 없고 외부 호출이 없음
- [ ] 10,000행(맵 3개)이 로컬에서 10분 안에 끝나고, 그동안 다른 사용자의 저장이 2초 넘게 기다리지 않음
  - 2026-12-17 측정: 215초로 10분 안. 묶음 200개 중 3개가 2초 초과(첫 묶음 3.2초·두 번째 2.0초는 워밍업, 1개 2.4초). 결정 로그 참고

권한
- [x] 올린 사람의 ACL로 저장. 대상 쓰기 권한이 없으면 행 오류
- [x] `roles`에 없는 사용자는 정의가 보이지 않고 업로드는 404. 남의 가져오기는 볼 수 없음
- [x] `sys_` 테이블과 비밀·읽기 전용 필드로의 매핑은 저장 거부
- [x] 연계 토큰으로 업로드·실행·결과 조회(업로드·조회는 1단계에서 확인, 실행은 2단계). `ws_access=false` 대상이 있으면 403
- [x] 다른 테넌트의 가져오기에 접근할 수 없음

이관·앱
- [x] 정의·맵·매핑은 Update Set으로 옮겨지고 임시 행은 캡처되지 않음
- [x] A-01: 스캐너 XML·CSV 가져오기 → 자산·CVE·취약점 생성. 다시 가져오면 갱신, resolved는 재개, 위험 수용 건은 중복 생성되지 않음 (M9 완료 기준)

## 14. 승인 때 정한 것 (2026-12-17)
| # | 질문 | 결정 |
|---|---|---|
| Q1 | Excel(xlsx)을 1차에 넣을까 | 제외. Apache POI 같은 새 의존성이 필요하다. CSV로 저장해 올린다 |
| Q2 | 파일 25MB·50,000행으로 충분한가. 실제 스캐너와 파일 크기는 | 25MB로 시작. 현재 nginx 상한과 같다. 더 크면 스캔을 나눠 올린다 |
| Q3 | analyst가 가져올 때 남의 resolved 건을 재개할 수 없는 문제 | 재개가 필요한 가져오기는 `x_vuln.admin`(또는 그 Role을 가진 연계 사용자)이 실행. ACL은 넓히지 않는다 |
| Q4 | 가져오기로 생긴 레코드마다 알림 메일을 보낼까 | 레코드 등록·수정 알림은 보내지 않고 완료 알림으로 대신한다. SLA 기한 알림과 이벤트 알림은 그대로 보낸다. 2단계에서 P-12 §B에 규칙을 추가한다 |
| Q5 | 이번 스캔에 없는 기존 취약점을 자동으로 해결 처리할까 | 1차 제외. 스캔 범위를 모르면 일부만 스캔했을 때 멀쩡한 건을 해결로 바꾼다. `last_seen`으로 목록에서 찾는다 |
| Q6 | 임시 행을 레코드 엔진 밖에서 묶어 쓰는 예외 | 허용. 최대 50,000행이고 업무 데이터가 아니다 |

## 15. 범위 밖
- 외부 주소·SFTP·DB에서 주기적으로 가져오기. 외부에서 올리는 쪽(§8 연계 토큰)을 먼저 쓴다
- 가져오기 되돌리기, 데이터 내보내기, CMDB 식별·조정 규칙(M13, A-02)
- 감사 묶음 저장 최적화(P-11 §A.5에서 넘어온 항목): 1단계 측정에서 목표를 못 맞출 때만 한다

## 16. 결정 로그
- 2026-12-17: 초안
- 2026-12-17: spec 승인 (사용자). §14 여섯 항목을 제안대로 확정: xlsx 제외, 25MB·50,000행, 재개는 `x_vuln.admin`이 실행, 레코드 등록·수정 알림 억제, 자동 해결 제외, 임시 행은 엔진 밖에서 묶어 쓰기
  - 실제로 쓸 스캐너와 파일 크기는 아직 확인하지 못했다. Nessus 형식을 가정했으며 4단계(A-01 정의) 전에 확인한다

- 2026-12-17: 1단계 구현 (baseline-core 1.39.0 / baseline-security 1.25.0 / baseline-system 1.33.0 / lang-ko 1.38.0, `V202612301000__import_set.sql`, `platform/importset`)
  - 사용자 결정: 임시 행 전체 크기 상한 100MB 추가, nginx에 `/api/v1/import/` 전용 블록(`proxy_request_buffering off`) 추가
  - **묶음 크기 50행.** 행마다 자산·CVE·취약점을 조회하고 만드는 트랜잭션(x_vuln 1.4.0, 로컬, 15회)의 시간: 50행 중앙값 1.1초·최대 1.3초, 100행 2.3초·2.9초, 200행 4.2초·6.1초. 행당 약 23ms라 10,000행은 4분 정도다. 목표를 맞췄으므로 감사 묶음 저장(§15)은 하지 않는다. 변환 엔진이 없어 조회와 저장만 흉내 낸 값이므로 2단계에서 `ImportBatchMeasurement`를 실제 엔진으로 바꿔 다시 잰다
  - `sequence` 컬럼 추가: 나눈 행은 `row_number`가 같아 순서와 묶음을 정할 수 없다
  - JSON은 최상위가 배열이면 `row_path`를 비운다
  - 매핑 검사는 맵의 대상 테이블이 필요하다. 이관에서 매핑이 맵보다 먼저 오면 건너뛰고, 맵을 저장할 때 딸린 매핑의 대상 필드를 검사한다
  - 정의를 지우면 맵·매핑도 지운다. 가져온 기록이 있으면 409이고 비활성으로 바꾼다
  - `run=true`는 2단계까지 400 `IMPORT_RUN_UNAVAILABLE`

- 2026-12-17: 2단계 구현 (baseline-core 1.40.0 / baseline-system 1.34.0 / lang-ko 1.39.0, `V202612311000__import_set_state_length.sql`)
  - 사용자 결정
    - 건수: 생성·갱신·변경 없음은 맵마다 **레코드** 수, 건너뜀·오류는 **행** 수
    - 선택 값: 값이 같거나 대소문자만 다르면 받는다. 표시 이름("High")은 찾지 않고 `value_map`으로 바꾼다
    - 참조를 찾았는데 2건 이상이면 `on_invalid`와 상관없이 행 오류
    - 실행할 수 있는 상태는 §5.3. 취소한 가져오기를 실행하면 남은 행을 이어서 처리한다
    - 기본 알림 `import.completed`는 꺼진 채로 넣고 `requested_by`에게, `send_to_self=true`로 보낸다 (실행 사용자가 올린 사람이라 꺼 두면 아무도 받지 못한다)
  - `sys_import_set.state`를 40자로 넓혔다. `completed_with_errors`(21자)가 1단계의 20자에 들어가지 않았다. 늘리기만 하므로 expand 단계다
  - 패키지 적용 순서에 `sysevent_register`를 `sys_choice` 다음으로 추가: 같은 패키지의 알림이 이벤트를 이름으로 참조하는데 테이블 이름 순으로는 알림이 먼저 저장됐다
  - 취소도 `import.completed`(parm1 = `cancelled`)를 일으킨다
  - 묶음은 실행 시각(`started_at`)을 들고 있고, 같은 실행의 묶음만 처리한다. 취소한 뒤 다시 실행해도 이전 실행의 남은 묶음은 아무것도 하지 않는다
  - 묶음 작업이 끝내 실패한 경우를 받는 곳이 작업 큐에 없어, 작업 정리(`reconcile`)에서 실행 중인데 남은 묶음 작업이 없는 가져오기를 `failed`로 둔다. 묶음은 8분이 지나면 멈추고 남은 행은 마지막 묶음이 `failed`(다시 실행 안내)로 처리한다
  - 변환 오류 행은 `results`를 빈 목록으로 남겨, `results`가 없는 파일 해석 오류 행과 구분한다 (실패한 행만 다시 실행의 대상)
  - 미리 실행의 외부 호출 차단은 `DryRun.runBlockingOutbound`: 워크플로우 모의 실행은 지금처럼 가짜 200을 받고, 미리 실행만 `NOT_ALLOWED`다
  - 레코드 알림 억제는 `common/QuietWrites`(스레드 범위). `NotificationTrigger`만 본다
  - 기본 알림 본문은 번역 값 상한(255자)에 맞춰 상태와 생성·갱신·오류 건수만 넣었다
  - 묶음과 미리 실행은 **올린 사람**의 권한으로 실행한다(§7.1). admin이 남의 가져오기를 실행해도 권한이 넓어지지 않는다. 올린 사람이 비활성이면 409 `IMPORT_UPLOADER_INACTIVE`
  - 취소는 정의가 꺼졌거나 Role이 바뀌어도 볼 수 있는 가져오기면 할 수 있다
  - **실제 엔진 측정** (`ImportBatchMeasurement`, x_vuln 1.4.0, 10,000행, 맵 3개: 자산·CVE·취약점, 로컬): 전체 215초(행당 21.6ms), 묶음 50행의 중앙값 0.99초·p95 1.64초·최대 3.2초. 2초를 넘은 묶음은 200개 중 3개: 서버 기동 직후의 첫 두 묶음(3.2초·2.0초, JIT·스크립트 컴파일)과 중간의 1개(2.4초). 1단계 추정(행당 23ms)과 같은 수준이라 묶음 크기는 50행으로 둔다
  - `run=true` 업로드는 실행할 수 있는 정의인지 먼저 검사한다. 맵이 없거나 정의가 맞지 않으면 409이고 파일을 저장하지 않는다

- 2026-12-17: 3단계 화면 (baseline-system 1.35.0 / lang-ko 1.40.0)
  - 메뉴: 애플리케이션 **Data Import**(Role 제한 없음) — 데이터 가져오기(`/app/data-import`), 가져오기 이력(본인 것만, ACL), 가져오기 정의·변환 맵(admin·script_admin). 쓸 수 있는 정의는 정의의 `roles`로 정해져 메뉴로 숨길 수 없으므로, 정의가 없으면 화면에서 알린다 (사용자 승인)
  - 예시 파일 읽기 API `POST /api/v1/import/definitions/{sys_id}/sample` 추가. 저장된 정의의 형식 설정으로 읽고(비활성 정의도), 업로드와 같은 크기·동시 업로드 제한을 쓴다
  - 가져오기 응답에 `pending_rows` 추가: 건수는 레코드 수라 진행률을 셀 수 없다
  - 매핑 편집 패널은 `value_from=column` 매핑의 컬럼과 일치 키만 표에서 고친다. 고정 값·스크립트와 세부 옵션은 매핑 레코드의 폼에서 고친다. 컬럼을 비우고 저장하면 그 매핑을 지운다
  - 이름이 같은 컬럼 제안은 필드 이름과 표시 이름을 대소문자·`_`·공백을 무시하고 비교한다. 제안은 저장해야 반영된다
  - 미리 실행 결과에는 레코드 링크를 두지 않는다 (롤백된 레코드)

- 2026-12-21: 4단계 A-01 x_vuln 1.5.0 (상세는 A-01 결정 로그)
  - 실제 스캐너 파일은 받지 못했다. Nessus v2 형식을 따른 **합성 예시 파일**(`server/src/test/resources/import/scan-sample.nessus`, 문서용 주소와 가짜 CVE)과 공통 CSV(`findings-sample.csv`)로 확인했다. 실제 파일을 받으면 같은 시험으로 다시 확인한다. Nessus가 아닌 스캐너는 공통 CSV로 바꿔 올리거나 정의를 추가한다
  - 공통 CSV 정의는 `columns`를 비워 머리글을 모두 읽는다. 컬럼을 지정하면 그 머리글이 모두 있어야 해서(§4.1) 스캐너마다 내보낸 CSV를 맞추기 어렵다. `split_column`인 `cve` 머리글만 필수다
  - 변환 엔진·화면은 바꾸지 않았다. 플랫폼 기능은 부족하지 않았다
