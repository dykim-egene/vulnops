# P-08: 폼/뷰/UI Policy/Client Script + 폼 디자이너 + 관리 화면

> 상태: APPROVED (2026-12-02) · M5.1 DONE · M5.2 DONE · M5.3 DONE (2026-12-03) · M7.1a 리치 텍스트 편집기 DONE (2026-12-04) · 마일스톤: M5.1(범용 폼) / M5.2(UI Policy·Client Script) / M5.3(폼 디자이너·관리 화면) / M7.1a(html 리치 텍스트 편집기, §6.5) · 참조: ADR-002, ADR-003, P-09(리스트·메뉴), `docs/platform/form-schema.md`, `docs/platform/client-script-api.md`

## 1. 목적
테이블을 만들면 **코드 없이 메타데이터만으로** 리스트/폼 화면이 동작하게 한다 (ROADMAP M5 완료 기준).
- 폼 레이아웃은 선언형 JSON(`sys_ui_form.layout`), 동적 동작은 UI Policy(코드 없음) → Client Script(Web Worker 샌드박스) 순으로 쓴다 (ADR-002).
- 플랫폼 관리 화면(딕셔너리·ACL·스크립트·Update Set·메뉴)도 같은 범용 렌더러 위에서 동작한다. 전용 화면은 §9의 것만 만든다.

## 2. M5 단계 (P-08 + P-09)
| 단계 | 범위 | 완료 기준 |
|---|---|---|
| **M5.1** 범용 렌더러 | 범용 폼(§5·§6), 범용 리스트·리스트 레이아웃·필터 빌더(P-09 §7), 메뉴·즐겨찾기·히스토리·홈 설정 서버 연결(P-09 §3·§4), Table API `view` 파라미터, 감사 히스토리 탭 | 새 테이블을 만들고 메뉴 모듈을 추가하면 리스트/폼에서 CRUD 가능 |
| **M5.2** 동적 폼 | UI Policy(§7), Client Script Worker 샌드박스(§8, ADR-003 클라이언트 PoC), Monaco 스크립트 필드 | 정책·스크립트로 표시/필수/읽기전용·값 변경, PoC 체크리스트 통과 |
| **M5.3** 디자이너·관리 | 폼 디자이너(§10), 관리 메뉴·기본 폼/리스트 레코드(§9), Update Set 상세·Remote·버전 diff 화면 | 관리자가 UI에서 테이블→필드→폼→메뉴를 만들고 Update Set으로 Export |

- 단계마다 PR 1개, 단계 시작 전 해당 절의 구현 계획(파일 목록·순서)을 승인받는다.
- 다른 spec에서 M5로 넘긴 항목: 딕셔너리 관리 화면(P-02), Table API `view`(P-03), 사용자·그룹·Role 관리 화면과 사용자 참조 위젯(P-04), ACL 관리 화면(P-05), 스크립트 편집기·`.d.ts`·"이 Include를 사용하는 스크립트"(P-06), Update Set 상세·Remote·버전 화면(P-07), 감사 히스토리 UI(P-11).

## 3. 권한
| 대상 | 읽기 | 쓰기 |
|---|---|---|
| UI 메타데이터(§4 테이블, 메뉴) | 폼/리스트 번들 API는 system 컨텍스트로 읽음. Table API 직접 조회는 admin | admin |
| 레코드 데이터 | 기존 ACL(P-05) 그대로. 화면은 번들의 권한 정보로 버튼·읽기전용을 표시할 뿐이고 최종 판단은 서버 | 〃 |
- Client Script·UI Script 소스는 해당 폼을 여는 모든 사용자 브라우저로 전달된다. 소스에 비밀값을 넣지 않는다 (편집 화면에 경고 표시).

## 4. 데이터 모델
모두 메타데이터 테이블(`update_synch=true`, `sys_scope`/`sys_update_name`/`sys_policy`) → Update Set 캡처·앱 패키지 대상. Flyway expand 마이그레이션으로 단계별 추가.

| 테이블 | 단계 | 핵심 컬럼 | 비고 |
|---|---|---|---|
| sys_ui_view | M5.1 | name(unique, `^[a-z][a-z0-9_]{0,39}$`), title | baseline에 `default` 뷰. 빈 뷰 이름 = `default` |
| sys_ui_form | M5.1 | table(string 80), view(reference sys_ui_view), layout(json), active | (table, view) unique. layout 형식: `form-schema.md` |
| sys_ui_policy | M5.2 | table, short_description, conditions(conditions), view(선택, 비면 모든 뷰), on_load(기본 true), reverse_if_false(기본 true), inherit(기본 false), order(기본 100), active | |
| sys_ui_policy_action | M5.2 | ui_policy(reference), field, visible / mandatory / read_only (choice: `true`/`false`/`leave`, 기본 `leave`) | (ui_policy, field) unique |
| sys_client_script | M5.2 | name, table, view(선택), type(choice: onLoad/onChange/onSubmit), field(onChange만 필수), order(기본 100), script(script), inherit(기본 false), active, description | |
| sys_ui_script | M5.2 | name(unique), script(script), global(boolean), active, description | M5는 `global=true`만 로드 (§8.4) |

### 딕셔너리 확장 (P-02 변경, M5.1)
- `sys_dictionary.attributes` string(1000) 추가: `key=value` 쉼표 구분. 허용 키만 저장(그 외 400 `errors[].field=attributes`).

| 키 | 값 | 용도 |
|---|---|---|
| `dependent` | 같은 테이블의 필드 이름 | conditions·field_name 위젯이 대상 테이블을 이 필드 값에서 얻는다. 값이 `table.field` 형식이면 `.` 앞부분 (ACL `name`) |
| `widget` | `table_name` / `field_name` | string 필드를 테이블 선택·필드 선택 위젯으로 렌더링 |
| `script_api` | `server` / `client` / `rest` / `event` / `page` | script 필드의 Monaco 자동완성 정의(`.d.ts`) 선택. 기본 `server` |
| `language` | `html` / `css` / `javascript` | script 필드의 내용 종류와 편집기 언어. 기본 `javascript`, `html`·`css`는 구문 검사를 하지 않는다 (P-20 §2) |

- baseline 패키지에서 코어 메타데이터 필드에 attributes를 지정한다 (예: `sys_script.collection` → `widget=table_name`, `sys_script.condition` → `dependent=collection`, `sys_client_script.script` → `script_api=client`). **테이블 이름으로 분기하는 클라이언트 코드 금지** (client/CLAUDE.md) — 화면 동작은 이 속성으로만 결정한다.

## 5. 폼 해석 규칙
### 5.1 뷰·레이아웃 선택
1. URL `view` 값(없으면 `default`)으로 `(table, view)` → 없으면 `(table, default)`
2. 없으면 상속 체인을 따라 부모 테이블에서 같은 순서로 찾는다 (ADR-006)
3. 그래도 없으면 **자동 레이아웃**: 섹션 1개·2열, 딕셔너리 순서(element 이름순)의 활성 필드. 표준 컬럼(`sys_*`)·`collection`·`password2`는 제외, `sys_created_on/by`·`sys_updated_on/by`는 읽기전용으로 맨 끝에 1열 배치
- 레이아웃에 있지만 딕셔너리에서 삭제·비활성된 필드는 건너뛴다 (오류 아님, 디자이너에서 경고).
- 레이아웃에 없는 필드는 화면에 없지만 값은 유지된다 (PATCH는 바뀐 필드만 보낸다).

### 5.2 폼 번들 API (M5.1)
`GET /api/v1/ui/form/{table}?view=&sys_id=` — 렌더링에 필요한 메타데이터를 한 번에 반환. 레코드 값은 Table API로 따로 읽는다 (`display_value=all`).
```json
{ "result": {
  "table": "x_vuln_finding", "label": "취약점", "view": "default", "resolved_from": "x_vuln_finding/default",
  "layout": { "...": "form-schema.md" },
  "fields": { "state": { "label": "상태", "type": "choice", "mandatory": true, "read_only": false,
              "max_length": 40, "choices": [{"value":"open","label":"열림"}], "reference": null,
              "attributes": {}, "default_value": "open", "can_read": true, "can_write": true, "table": "task" } },
  "permissions": { "create": true, "write": true, "delete": false },
  "related_lists": [ { "table": "sys_dictionary", "field": "name", "label": "필드", "view": "" } ],
  "tabs": { "history": true, "versions": false },
  "ui_policies": [], "client_scripts": [], "ui_scripts": []
} }
```
- `sys_id` 있으면 그 레코드 기준으로 record/field ACL(write·delete, condition·script 포함)을 평가하고, 없으면 create 기준. field read 거부 필드는 `fields`·`layout`에서 제외.
- `tabs.history`: 현재 사용자가 `/api/v1/audit` 조회 가능(대상 read ACL)하고 `no_audit=false`. `tabs.versions`: `update_synch=true` 테이블이고 admin.
- `ui_policies`·`client_scripts`는 M5.2부터 채운다 (M5.1은 빈 배열). `inherit=true`인 조상 테이블 것을 포함, view가 비었거나 일치하는 것만, `order` 오름차순.
- 없는 테이블 404 `TABLE_NOT_FOUND`, 테이블 read ACL 거부 403.
- 캐시: 메타데이터 변경 시 무효화되는 서버 캐시(딕셔너리 캐시와 같은 방식). ACL 평가는 캐시하지 않는다.

### 5.3 Table API `view` 파라미터 (P-03 이월분)
- `GET /api/v1/table/{table}?view=`: `fields`가 없으면 그 뷰의 **리스트 레이아웃 컬럼** + `sys_id`만 반환. 해석은 P-09 §7.2의 2~5단계만 쓰고 개인 설정(`sys_ui_list_user`)은 보지 않는다 (같은 호출이 사용자마다 다른 모양이 되지 않게). `fields`가 있으면 `view`는 무시.
- 단건 GET의 `view`: 폼 레이아웃에 있는 필드 + `sys_id`·`sys_mod_count`·`sys_class_name`.

## 6. 범용 폼 렌더러 (M5.1)
### 6.1 라우트·화면
- `/app/{table}/{sysId}?view=` 수정, `/app/{table}/new?view=&query=` 새 레코드. `query`(`a=1^b=2`, `=` 조건만)는 초기값으로 채운다 (관련 목록의 "새로 만들기"가 사용).
- 머리줄: `{테이블 label} – {표시값}`(새 레코드면 `새 레코드`), 버튼: **저장**(머무름), **저장 후 닫기**(이전 리스트로), **삭제**(확인 대화상자, delete 권한 있을 때). 권한 없는 버튼은 숨긴다.
- 섹션은 `form-schema.md` 순서대로 세로 배치, 2열 섹션은 폭 1024px 미만에서 1열.
- 폼 아래 탭: 관련 목록들 → 히스토리(감사) → 버전(메타데이터). 탭 내용은 선택할 때 로드.
- 새 레코드 기본값: 번들 `default_value`(정적 값만. `javascript:` 기본값은 서버가 insert 시 계산). 자동번호 필드는 "저장 시 생성" 자리표시자.
- 이동 시 변경 사항이 있으면 확인 대화상자 (라우터 blocker + `beforeunload`).

### 6.2 저장·오류
- 수정: 바뀐 필드만 `PATCH` + `If-Match: "{sys_mod_count}"`. 새 레코드: `POST` 후 `/app/{table}/{sysId}`로 `replace` 이동.
- 저장 전 클라이언트 검사(UX): 필수 필드 빈 값, `max_length`, 숫자·날짜 형식 → 필드 아래 메시지, 저장 중단. 서버가 다시 검증한다.
- 서버 오류 표시:

| 응답 | 화면 |
|---|---|
| 400/403 + `errors[].field` | 해당 필드 아래 메시지, 첫 오류 필드로 포커스 |
| 403 (필드 없음) | 폼 상단 오류 "권한이 없습니다" |
| 409 `sys_mod_count` 충돌 | "다른 사용자가 먼저 변경했습니다" + [다시 불러오기] (입력값 버림 확인) |
| 409 BR abort | 서버 `detail`을 폼 상단 오류로 (텍스트로만 렌더링) |
| 422 스크립트 구문 오류 | script 필드 아래 메시지 + Monaco 마커(줄/열) |
- 성공 시 상단 정보 메시지 "저장했습니다", `['record', table, sysId]`·해당 테이블 `['table', table, …]` 쿼리 무효화.

### 6.3 필드 위젯 레지스트리 (`platform/fields`)
딕셔너리 `type`(+ `attributes.widget`) → 컴포넌트. 모든 위젯은 `readOnly`·`mandatory`·`visible`·`message` 상태를 같은 props로 받는다.

| type | 위젯 | 비고 |
|---|---|---|
| string | 한 줄 입력 (`max_length` > 255면 여러 줄) | `widget=table_name`/`field_name`이면 선택 위젯 |
| integer / long / decimal | 숫자 입력 | decimal은 문자열로 주고받아 정밀도 보존 |
| boolean | 체크박스 | |
| choice | 선택 상자 (+ "-- 없음 --", 필수면 제외) | 번들 `choices`, 비활성 값이 현재 값이면 "(비활성)" 표시 |
| reference | 자동완성 입력 + 대상 레코드 열기 링크 | 대상 테이블 표시 필드 `LIKE` 검색 10건(250ms 디바운스), 대상 read ACL 적용. 표시값은 `display_value=all` |
| glide_date_time / glide_date | 날짜(시간) 입력 + 달력 | 사용자 TZ(`/auth/me` time_zone → `vulnops.sys.default_time_zone`)와 테넌트 형식(P-19 §4.1)으로 표시, UTC로 저장 |
| conditions | 조건 빌더 (P-09 §7.4와 같은 컴포넌트) | 대상 테이블은 `attributes.dependent` 필드 값. 미지정이면 원문 입력 |
| script | Monaco (M5.2, 그 전엔 고정폭 textarea) | `attributes.script_api`로 `.d.ts`, `attributes.language`로 html·css 편집 선택 (P-20). 지연 로드 |
| json | Monaco JSON 모드 (M5.2) | 저장 전 파싱 검사 |
| html | 읽기: DOMPurify sanitize 후 표시 / 편집: Tiptap 리치 텍스트 편집기 (M7.1a, §6.5. 그 전엔 textarea) | 지연 로드. 서버는 저장 시 sanitize |
| url / email | 입력 + 형식 검사 | url 링크는 http/https만 |
| password | 쓰기 전용 입력 (값 표시 안 함, "변경" 버튼) | 읽기 응답에 값 없음 (P-03) |
| GUID / sys_class_name | 읽기전용 텍스트 | |
| journal | "P-11 Journal 이후 지원" 읽기전용 자리표시자 | M8 |
| password2 / collection | 렌더링 안 함 | |
- 모르는 타입은 읽기전용 텍스트로 렌더링하고 콘솔 경고 (오류로 폼을 깨뜨리지 않는다).
- 라벨은 딕셔너리 `column_label`. 필수 표시 `*` + `aria-required`, 오류 메시지는 `aria-describedby`로 연결.

### 6.5 html 리치 텍스트 편집기 (M7.1a)
- 라이브러리: **Tiptap 3** (MIT 오픈소스 코어, ProseMirror 기반) — `@tiptap/react`, `@tiptap/pm`, `@tiptap/starter-kit`, `@tiptap/extension-link`, `@tiptap/extension-table`(표). 유료 Pro 확장·Tiptap Platform(협업·AI)은 쓰지 않는다
- 값 형식은 그대로 HTML 문자열 (`setContent`/`getHTML`). 저장 형식·딕셔너리 변경 없음
- 허용 요소(편집기 스키마 = 서버 허용 목록): 문단, 제목(h2~h4), 굵게·기울임·밑줄·취소선, 인라인 코드·코드 블록, 글머리·번호 목록, 인용, 구분선, 링크(http/https/mailto만, `rel="noopener noreferrer nofollow"`, 새 탭), 표. **이미지는 첨부(P-11, M8) 전까지 넣지 않는다** — 붙여넣은 이미지·base64 데이터 URL 제거
- 툴바는 직접 만든 React 컴포넌트(플랫폼 디자인·i18n `t()`), 붙여넣기는 스키마로 정리(Word·웹 서식 제거)
- Monaco처럼 지연 로드 청크(`loadRichText`)로 분리, 로드 전에는 sanitize된 읽기 표시
- 읽기 전용(ACL·UI Policy·딕셔너리)이면 편집기 대신 §6.3의 sanitize 표시. UI Policy read_only 변경 시 즉시 전환
- Client Script `form.getValue/setValue`는 HTML 문자열로 동작하고 편집기 내용과 동기화. onChange는 편집 중 매 입력이 아니라 디바운스(300ms) 후·포커스 아웃 시
- 서버 저장 시 sanitize (보안, §6.6)

### 6.6 html 필드 서버 sanitize (M7.1a)
- 레코드 엔진 3단계(딕셔너리 검증)에서 `internal_type=html` 필드 값을 허용 목록(§6.5와 같은 요소·속성)으로 정리해 저장한다. Table API·Scripted REST·스크립트(Record API)·패키지 Commit 모두 같은 경로 (단일 데이터 경로)
- 거부가 아니라 정리(제거)한다. 정리로 값이 바뀌면 감사에는 정리된 값이 남는다
- 화면 표시는 지금처럼 DOMPurify sanitize를 유지한다(이중 방어)
- 서버 라이브러리: **jsoup 1.24.x `Safelist`** (`platform/record/HtmlSanitizer`, 사용자 승인 2026-12-04). `RecordValidator.sanitizeHtml`을 insert·update의 3단계(검증) 직전에 호출 — BR before가 넣은 값도 정리된다

### 6.4 관련 목록·히스토리·버전 탭
- 관련 목록: 레이아웃 `related_lists` 항목마다 범용 리스트(P-09 §7)를 `{field}={현재 sys_id}` 고정 조건으로 임베드. "새로 만들기"는 `/app/{table}/new?query={field}={sys_id}`. 새 레코드 폼에서는 표시 안 함.
- 히스토리: `GET /api/v1/audit/{table}/{sys_id}` 그룹을 최신순 타임라인(사용자·시각·필드별 이전→이후 표시값). 20개씩 더 보기.
- 버전: `GET /api/v1/updateset/versions/…` 목록, 두 버전(또는 버전↔현재) 선택 → 필드별 diff 표, [이 버전으로 복원] (확인 대화상자, 현재 Update Set에 캡처됨을 안내).

## 7. UI Policy (M5.2)
- 조건(`conditions`)은 **클라이언트에서** 현재 폼 값으로 평가한다. 지원 연산자는 Encoded Query 화이트리스트(P-03 §6) 중 `SAMEAS`/`NSAMEAS` 포함 전부, `ORDERBY` 무시. dot-walk(`a.b`)는 저장 시 400 (폼 값만으로 평가 불가). 동적 값은 `javascript:gs.getUserID()`만 허용하고 현재 사용자 sys_id(`form.getUser().sys_id`)로 치환한다. 그 밖의 `javascript:` 값은 저장 시 400. 빈 조건 = 항상 참.
- 평가 시점: 로드 시(`on_load=true`인 정책만) + 어떤 필드든 값이 바뀔 때마다 전체 재평가. 
- 조건 참 → 액션 적용, 거짓 → `reverse_if_false`면 반대 값 적용(`leave`는 무시), 아니면 아무것도 안 함.
- 같은 필드에 여러 정책이 있으면 `order`가 큰 정책이 나중에 적용되어 이긴다. 그다음 Client Script(`form.setX`)가 덮어쓸 수 있다.
- 우선 규칙 (정책·스크립트 모두):
  1. field write ACL 거부 또는 딕셔너리 `read_only` → 항상 읽기전용 (해제 불가)
  2. 딕셔너리 `mandatory=true` → 필수 해제 불가
  3. 필수이면서 값이 빈 필드는 UI Policy·스크립트의 숨김·읽기전용 지정을 무시 (저장 불가 상태 방지). 단 규칙 1의 읽기전용은 그대로 유지한다
  4. 규칙 1로 사용자가 쓸 수 없는 필드는 클라이언트 필수 검사에서 제외한다. 필수 여부는 서버(BR·Data Policy·딕셔너리)가 판단하고, 거부되면 §6.2대로 표시한다
- 서버 저장 시 `conditions` 파싱·dot-walk·`javascript:` 값 검사, `sys_ui_policy_action.field`가 대상 테이블(상속 포함) 필드인지 검사 → 400.

## 8. Client Script (M5.2, ADR-003 클라이언트)
### 8.1 실행 모델
- 폼 하나당 전용 **모듈 Worker 1개** (`platform/script/clientScriptWorker.ts`, 같은 출처 파일. Blob/data URL Worker 금지). 폼을 떠나면 `terminate()`.
- 메인 스레드는 스크립트를 실행하지 않는다 (`eval`/`new Function` 금지 유지). Worker 안에서만 스크립트마다 `new Function`으로 감싸 개별 스코프에서 `onLoad`/`onChange`/`onSubmit` 함수를 꺼낸다.
- Worker는 폼 상태 사본(값·표시값·필드 상태)을 가지고 getter는 동기로 답한다. setter는 메인 스레드로 명령 메시지를 보내고 사본도 갱신한다. API·메시지 형식: `client-script-api.md`.
- 순서: 로드 → UI Policy(on_load) → onLoad 스크립트(order순). 필드 변경 → UI Policy 재평가 → 그 필드의 onChange(order순). 스크립트의 `setValue`도 onChange를 일으키며 연쇄 깊이 5에서 중단(경고).
- onSubmit: 저장 버튼 → 클라이언트 검사 → onSubmit 스크립트(order순, `boolean | Promise<boolean>`). 하나라도 `false`면 저장 중단.

### 8.2 격리 (PoC 대상)
- Worker 스크립트 응답에 전용 CSP 헤더: `default-src 'none'; script-src 'self' 'unsafe-eval'; connect-src 'none'; worker-src 'none'` (nginx·Vite dev 서버 설정). 페이지 CSP는 `script-src 'self'`(unsafe-eval 없음), `worker-src 'self'`.
- 방어 심화: 사용자 코드 실행 전 Worker 전역에서 `fetch`, `XMLHttpRequest`, `WebSocket`, `EventSource`, `importScripts`, `indexedDB`, `caches`, `BroadcastChannel`, `Worker`, `SharedWorker`를 제거(프로토타입 포함). 같은 출처 동적 `import()`는 CSP `script-src 'self'`로 막을 수 없지만, API는 메모리의 Bearer 토큰이 있어야 하므로(쿠키 인증 아님) Worker에서 보낸 요청은 401이 된다.
- Worker는 토큰·쿠키를 받지 않는다. 서버 호출은 `form.callInclude()` → 메인 스레드가 `/api/v1/ajax/{api}/{method}`(P-06, 사용자 권한·execute ACL) 호출. 폼당 동시 4건, 분당 60건 제한.
- 메인 스레드는 Worker 메시지를 허용 목록(`op`)·인자 타입·길이(메시지 1000자, 값 64KB)로 검증하고 그 외는 버린다. 스크립트가 만든 문자열은 모두 텍스트로 렌더링.
- 실행 시간: onLoad·onChange 호출 1건 1초, onSubmit 전체 10초. 초과 시 Worker를 종료·재생성하고 그 폼 세션에서 해당 스크립트를 비활성화.

### 8.3 오류 처리
- 스크립트 예외·시간 초과: 콘솔에 스크립트 이름·sys_id·줄, admin에게는 폼 상단 경고(스크립트 이름 링크). 일반 사용자에게는 표시 안 함.
- onSubmit 예외·시간 초과 → **저장 중단** + "화면 스크립트 오류로 저장하지 못했습니다" (§14 Q3).
- 저장 시 서버가 GraalJS로 구문 검사 (P-06 방식) → 422 + 줄/열.

### 8.4 UI Script
- `global=true`·`active=true` UI Script를 이름순으로 Client Script보다 먼저 Worker 전역 스코프에 로드한다 (공통 함수 정의용). 비전역 UI Script의 선택적 로드는 범위 밖.

### 8.5 PoC 체크리스트 (ADR-003 갱신)
- [x] Worker 안 사용자 코드에서 `document.cookie`, `localStorage` 접근 불가 (정의 안 됨)
- [x] `fetch`·`XMLHttpRequest`·`importScripts('https://…')`·`new WebSocket` 시도가 실패 (CSP + 전역 제거 둘 다 확인)
- [x] `import('https://…')`(다른 출처)가 실패하고, `import('/api/v1/table/sys_user')`(같은 출처)는 인증 없이 401로 끝난다
- [x] `new Worker(…)`·`new SharedWorker(…)` 생성 불가
- [x] 무한 루프 onChange가 1초 후 종료되고 폼은 계속 동작
- [x] Worker가 보낸 허용 목록 밖 메시지·HTML 문자열이 실행·렌더링되지 않음
- 검증 도구: **Playwright** E2E (jsdom에는 Worker 없음, §14 Q1). M5.2에서 설치하고 CI job 추가, 결과를 ADR-003에 기록 → `client/e2e/clientScriptSandbox.spec.ts`, CI `e2e` job, ADR-003 "클라이언트 PoC 결과" (2026-12-02)

## 9. 관리 화면 (M5.3)
### 9.1 범용 렌더러로 만드는 것
baseline 패키지에 메뉴(P-09 `sys_app_application`/`sys_app_module`)와 필요한 `sys_ui_form`/`sys_ui_list` 레코드만 추가한다. 화면 코드는 만들지 않는다.

| 메뉴 | 모듈 (LIST 대상) | 폼 레이아웃 핵심 |
|---|---|---|
| 시스템 정의 | 테이블(sys_db_object), 딕셔너리, Choice, 번호 규칙, 시스템 속성 | 테이블 폼 관련 목록: 필드(sys_dictionary.name), Choice |
| 시스템 보안 | 사용자, 그룹, Role, ACL | 사용자 폼 관련 목록: Role·그룹 멤버십 / ACL 폼 관련 목록: ACL Role |
| 시스템 UI | 뷰, 폼, 리스트 레이아웃, UI Policy, Client Script, UI Script, 애플리케이션 메뉴, 모듈 | UI Policy 폼 관련 목록: 액션 / 애플리케이션 메뉴 폼 관련 목록: 모듈 |
| 스크립트 | Business Rule, Script Include, 시스템 로그(syslog), 백그라운드 스크립트(§9.2) | Script Include 폼 관련 목록: "이 Include를 사용하는 스크립트"(§9.3) |
| Update Set | 로컬 Update Set, 원격 Update Set, 가져오기(§9.2) | Update Set 폼 관련 목록: 엔트리 |
- 메뉴 roles는 모두 `admin` (스크립트 메뉴는 `admin,script_admin`, 단 백그라운드 스크립트 모듈은 `admin` — P-06 API가 admin 전용).

### 9.2 전용 화면 (`platform/admin`)
플랫폼 `sys_` 테이블 전용 **폼 확장 패널**은 `platform/admin`의 레지스트리로만 등록한다 (앱 `x_` 테이블은 등록 불가 — client/CLAUDE.md 원칙 유지).

| 화면 | 위치 | 동작 |
|---|---|---|
| Update Set 상세 | `sys_update_set` 폼 확장 패널 | [완료], [Export], 엔트리별 payload JSON diff (이전 버전 ↔ 엔트리) |
| 원격 Update Set | `sys_remote_update_set` 폼 확장 패널 | [Preview] → 문제 목록(유형·코드·설명)과 해결 선택(accept/skip) → [Commit](error 남으면 비활성) → [Back out]. 각 버튼 확인 대화상자 |
| 가져오기 | `/app/updateset-import` | 파일 선택(.json, 10MB) → `POST /api/v1/updateset/import` → 원격 세트 폼으로 이동 |
| 백그라운드 스크립트 | `/app/script-background` | Monaco(server) + [실행] → P-06 백그라운드 API 결과·로그 표시. admin만 (P-06 `POST /api/v1/script/background`와 같은 권한) |
| 폼 디자이너 | `/app/form-designer?table=&view=` | §10 |
- 한 단계 경로는 셸 고정 페이지 규칙(P-09 §2.3)을 따른다. 하이픈은 테이블 이름에 쓸 수 없으므로 겹치지 않는다.

### 9.3 스크립트 편집 지원
- Monaco `.d.ts`: 서버(`Record`, `gs`, `include`, `current`/`previous` — `server-script-api.md`), 클라이언트(`form` — `client-script-api.md`). `client/src/platform/script/types/`에 정적 파일로 두고 API 문서와 함께 갱신.
- "이 Include를 사용하는 스크립트": `GET /api/v1/script/usages?api_name=` (admin/script_admin) → 서버 스크립트(`sys_script`·`sys_script_include`·`sys_security_acl`)는 `include('{api_name}')`, 클라이언트 스크립트(`sys_client_script`·`sys_ui_script`)는 `callInclude('{api_name}'` 문자열이 있는 레코드 목록 (따옴표 `'`·`"` 모두). 문자열 검색이며 동적 이름은 찾지 못한다고 화면에 표시.

## 10. 폼 디자이너 (M5.3)
- 진입: 폼 머리줄 메뉴 "폼 디자인"(admin) 또는 `/app/form-designer?table=&view=`.
- 화면: 좌측 팔레트(레이아웃에 없는 필드 목록 + 필터, [새 필드] → sys_dictionary 생성 대화상자), 중앙 캔버스(섹션: 제목·1/2열, 요소: 필드·spacer·annotation, 관련 목록 영역).
- 조작: @dnd-kit으로 팔레트→캔버스, 섹션 안·섹션 간 이동, 섹션 순서 변경. 키보드 대안: 요소 선택 후 위/아래/다른 섹션 이동 버튼 (`@dnd-kit` 키보드 센서 + 버튼).
- [저장]: `sys_ui_form` upsert(없으면 insert) → 현재 Update Set에 캡처. 서버가 `FormLayoutValidator`(form-schema.md 규칙 + 필드 존재 검사) → 400 `errors[].field=layout`.
- [미리보기]: 현재 레이아웃으로 범용 폼을 새 레코드 모드(저장 비활성)로 렌더링.
- 상속 테이블에서 부모 레이아웃을 쓰는 중이면 "부모 레이아웃 사용 중" 표시, 저장 시 이 테이블용 레코드를 새로 만든다.
- 동시 편집: 저장 시 `If-Match`, 409면 "다른 사용자가 변경함" + 다시 불러오기.

## 11. 클라이언트 구조
```
client/src/platform/
├── form/      FormPage, FormRenderer, formBundle(api), useFormState, uiPolicy(평가기), RelatedLists, HistoryTab, VersionsTab
├── fields/    registry.ts + 타입별 위젯
├── query/     encodedQuery.ts (파서·직렬화·클라이언트 평가기 — 리스트 필터·조건 위젯·UI Policy 공용)
├── script/    clientScriptWorker.ts, workerBridge.ts(메시지 검증), monaco/(지연 로드, types/*.d.ts)
├── designer/  FormDesigner
└── admin/     formExtensions.ts(레지스트리), UpdateSetPanel, RemoteUpdateSetPanel, ImportPage, BackgroundScriptPage
```
- 쿼리 키: `['ui', 'form', table, view, sysId]`, `['record', table, sysId]`, `['audit', table, sysId]`.
- 테스트: 렌더러는 딕셔너리/폼 JSON 픽스처 + **MSW**(P-09 결정 로그 재결정). 특정 앱 테이블에 의존하지 않는다.
- 라이브러리(2026-12-02 승인): `monaco-editor`(래퍼 없이 Vite worker 연결, 지연 로드 청크), `dompurify`, `@dnd-kit/core`, `@dnd-kit/sortable`(2026-12-03 추가 승인). 버전은 공개 2주 이상 지난 것으로 고정, `npm audit` 확인.

## 12. 인수 조건
### M5.1
> 검증: 서버 `UiTests`(Testcontainers), 클라이언트 `platform/form/FormView.test.tsx`·`platform/list/ListView.test.tsx`(MSW). 브라우저 수동 확인은 M5 인수(M5.3)에서.
- [x] 새 테이블(필드 5종: string·choice·reference·boolean·glide_date_time)을 Table API로 만들고 LIST 모듈을 추가하면, 코드 변경 없이 리스트 → 새로 만들기 → 저장 → 수정 → 삭제가 된다.
- [x] `sys_ui_form`이 없으면 자동 레이아웃, 부모 테이블 레이아웃이 있으면 그것을 쓴다. `view` 미존재 시 default로 대체.
- [x] field write ACL 거부 필드는 읽기전용, read 거부 필드는 화면에 없다. delete 권한이 없으면 삭제 버튼이 없다.
- [x] 다른 탭에서 먼저 수정한 레코드를 저장하면 409 안내와 다시 불러오기가 동작한다.
- [x] BR abort·필드 검증 오류가 각각 폼 상단·필드 아래에 표시된다.
- [x] 관련 목록에서 새로 만들기 시 참조 필드가 미리 채워진다.
- [x] 히스토리 탭에 감사 이력이 표시되고, 권한 없으면 탭이 없다.
- [x] Table API `view` 파라미터가 리스트/폼 레이아웃 필드만 반환한다.
- [x] html 필드의 `<script>`·이벤트 속성이 실행되지 않는다.
### M5.2
> 검증: 서버 `UiDynamicFormTests`(Testcontainers), 클라이언트 `query/evaluate.test.ts`·`form/uiPolicy.test.ts`·`script/workerBridge.test.ts`·`form/FormDynamic.test.tsx`(MSW + in-process Worker 런타임), Playwright `e2e/clientScriptSandbox.spec.ts`(실제 Worker·CSP·Monaco).
- [x] UI Policy로 조건부 표시/필수/읽기전용, `reverse_if_false`, order 우선순위, §7 우선 규칙(ACL 읽기전용·딕셔너리 필수 해제 불가)이 동작한다.
- [x] dot-walk 조건 UI Policy 저장 시 400.
- [x] onLoad/onChange/onSubmit 스크립트가 order순으로 실행되고, onSubmit `false`·Promise `false`면 저장되지 않는다.
- [x] `form.callInclude`가 client_callable Include를 사용자 권한으로 호출한다 (execute ACL 거부 시 reject).
- [x] §8.5 PoC 체크리스트 통과, 구문 오류 스크립트 저장 시 422와 Monaco 마커.
### M5.3
> 검증: 서버 `UiAdminTests`(관리 메뉴·기본 폼, 테이블→필드→폼→메뉴 → Export → 다른 테넌트 Import·Preview·Commit → 폼 번들·내비게이터, Include 사용처)·`UpdateSetTransferTests`(버전 복원 캡처), 클라이언트 `designer/designerModel.test.ts`·`designer/FormDesigner.test.tsx`(키보드 버튼·저장·409·400·부모 레이아웃)·`admin/AdminPanels.test.tsx`(Update Set 상세·원격·가져오기·Include 사용처·백그라운드·버전 탭)·`admin/jsonDiff.test.ts`, Playwright `e2e/formDesigner.spec.ts`(포인터 드래그).
- [x] 관리자가 UI만으로 테이블 생성 → 필드 추가 → 폼 디자인 → 메뉴 모듈 추가 → 해당 Update Set Export, 다른 테넌트에서 가져오기 → Preview → Commit 후 같은 화면이 동작한다. (2026-12-03 `docker compose` 전체 컨테이너에서 demo→target 브라우저 시연으로 인수, Back out까지 확인. 절차: `docs/guides/m5.3-browser-check.md`)
- [x] 폼 디자이너: 드래그와 키보드만으로 각각 필드 배치·섹션 이동이 가능하고, 잘못된 레이아웃(없는 필드·중복 필드)은 저장 거부.
- [x] 원격 Update Set 화면에서 문제 해결 선택 후 Commit, Back out이 동작한다.
- [x] 버전 탭에서 diff와 복원이 동작하고 복원이 현재 Update Set에 캡처된다.
- [x] 공통: server test, client test·lint·typecheck·build 통과. (+ e2e)

### M7.1a (리치 텍스트 편집기)
> 검증: 서버 `HtmlSanitizerTest`·`HtmlFieldSanitizeTests`(Testcontainers), 클라이언트 `fields/richtext/RichTextEditor.test.tsx`, Playwright `e2e/richText.spec.ts`(실제 Chromium·페이지 CSP).
- [x] html 필드가 Tiptap 편집기로 편집되고, 저장 값은 HTML 문자열이다. (한글 입력은 Playwright `keyboard.type`으로 확인 — 실제 IME 조합 입력은 브라우저 수동 확인 대상)
- [x] 허용 목록 밖 요소·속성(`<script>`, `on*`, `javascript:` 링크, `<img>`·base64)이 편집기 붙여넣기와 서버 저장(Table API·Record API) 모두에서 제거된다.
- [x] 읽기 전용(ACL·UI Policy)이면 sanitize된 표시로 바뀌고, Client Script `setValue`가 편집기에 반영된다.
- [x] 편집기 코드는 html 필드가 있는 폼을 열 때만 로드된다.

## 13. 범위 밖
UI Action(폼·리스트 사용자 정의 버튼 `sys_ui_action`) — M6에서 필요 시 부족 기능 목록에 올림(§14 Q2), 리스트 인라인 편집, 리치 텍스트 편집기의 이미지 삽입(P-11 첨부 이후), 비전역 UI Script 선택 로드, 폼 템플릿, 모바일 전용 뷰, 폼 문구 다국어(P-17), Journal·첨부(P-11 M8), Data Policy 화면, ACL 디버그 화면.

## 14. 결정된 질문 (2026-12-02, 모두 제안대로)
- **Q1** Client Script 샌드박스 PoC는 Playwright로 검증한다. M5.2에서 `@playwright/test` 설치(기술 스택 포함, 사용자 승인)·CI job 추가.
- **Q2** UI Action은 M5에 넣지 않는다. M6에서 취약점 앱에 필요하면 부족 기능 목록에 올린다. Update Set 화면 버튼은 §9.2 전용 패널로 해결.
- **Q3** onSubmit 스크립트 예외·시간 초과 시 저장을 막는다.
- **Q4** `sys_dictionary.attributes` 컬럼을 추가한다 (P-02 변경, expand 마이그레이션).
- **Q5** UI 메타데이터 편집 권한은 admin만. 별도 `ui_admin` Role은 두지 않는다.

## 15. 결정 로그
- 2026-12-02: 초안. M5를 M5.1(범용 렌더러·메뉴 연결) / M5.2(UI Policy·Client Script) / M5.3(디자이너·관리 화면) 3단계로 나누고 단계마다 PR 1개 (사용자 결정).
- 2026-12-02: 새 라이브러리 `monaco-editor`, `dompurify`, `@dnd-kit/core` 승인 (사용자 결정). Monaco는 래퍼 없이 직접 연결.
- 2026-12-02: 관리 화면은 범용 렌더러 + 메타데이터 레코드가 기본. 전용 화면은 Update Set 상세·원격·가져오기, 백그라운드 스크립트, 버전 diff, 폼 디자이너만 (사용자 결정). 전용 폼 패널은 플랫폼 `sys_` 테이블에만 등록 가능.
- 2026-12-02: 폼 메타데이터(레이아웃·정책·스크립트·권한)는 번들 API 1회 호출, 레코드 값은 Table API로 분리 — 레코드 엔진 단일 데이터 경로 유지, 메타데이터만 캐시.
- 2026-12-02: UI Policy 조건은 클라이언트 평가(dot-walk 금지). 서버 왕복 없이 필드 변경마다 재평가하기 위함. 클라이언트 검증은 UX이고 서버가 다시 검증 (ADR-003 공통).
- 2026-12-02: 승인. 미결 Q1~Q5를 제안대로 결정(§14). Playwright 도입 승인(M5.2).
- 2026-12-02 (PR #22 리뷰 반영): Table API `view`는 개인 리스트 설정을 보지 않음. UI Policy 조건의 `javascript:`는 `gs.getUserID()`만 허용(클라이언트 치환). 우선 규칙에 "쓸 수 없는 필드는 읽기전용 유지·클라이언트 필수 검사 제외" 추가. Worker에서 `Worker`/`SharedWorker` 제거·`worker-src 'none'`·`import()` PoC 항목 추가. 백그라운드 스크립트 화면은 admin만(P-06 API와 일치). Include 사용처 검색에 `callInclude(`·`sys_ui_script` 포함.
- 2026-12-02 (M5.1 구현): 폼·리스트 번들 API(`platform/ui`), Table API `view`, 범용 폼/리스트·필터 빌더·필드 위젯, 감사 히스토리 탭. baseline-core 1.7.0 / baseline-security 1.4.0 / baseline-system 1.1.0, `V202612031000__ui_metadata.sql`. 구현 중 결정:
  - 레이아웃 검증은 JSON Schema 라이브러리 없이 `FormLayoutValidator` 코드로 form-schema.md 규칙을 검사 (새 라이브러리 없음). `form-definition.schema.json` 파일은 만들지 않는다.
  - Table API `fields`에 dot-walk 경로 허용 (`owner.name`, 3단계) — 리스트 컬럼 dot-walk용. `RecordService.resolvePaths`가 단계마다 `get()`과 같은 ACL로 읽고, 못 읽으면 값을 비운다.
  - 단건 `view` 응답은 레이아웃 필드 + `sys_id`·`sys_mod_count`·`sys_class_name`(상속 테이블에만 있음).
  - 쓰기 경로 훅에 `beforeValidate`(insert 전용, BR before 뒤·검증 앞) 추가 — 사용자 소유 데이터의 `user` 강제용. 쓰기 경로 단계 순서는 그대로.
  - 이탈 확인: 앱이 선언형 `BrowserRouter`라 `useBlocker`를 쓸 수 없어 내부 링크 클릭 capture 확인 + `beforeunload`로 구현. 브라우저 뒤로 가기는 막지 못한다 (data router 전환 시 재검토).
  - 화면 TZ: `/auth/me` time_zone → `vulnops.sys.default_time_zone` → 브라우저 TZ. 일반 사용자가 읽을 수 있게 sys_properties read ACL(`vulnops.ui.*`·`vulnops.sys.default_time_zone`, `private=false`) 추가. 날짜시간 입력은 `YYYY-MM-DD HH:mm:ss` 텍스트(사용자 TZ).
  - 자동 폼의 표준 시간·작성자 필드는 별도 1열 섹션 `sys_info`. 폼 번들에 `display_field`, 필드에 `reference_display`·`auto_number` 추가 (표시값 검색·자동번호 자리표시자).
  - 버전 탭은 M5.3 (M5.1은 번들 `tabs.versions`만 계산). 확인 대화상자는 `window.confirm`.
  - `dompurify` 3.4.18 설치 (승인된 라이브러리, 공개 2주 경과 버전 고정, `npm audit --omit=dev` 0건).
- 2026-12-02 (M5.2 구현): UI Policy·Client Script·전역 UI Script·Monaco. baseline-core 1.8.0, `V202612041000__ui_policy_client_script.sql`. 구현 중 결정:
  - 새 테이블 4개의 권한은 기본 `*` ACL(admin 전용)로 충분해 baseline-security는 바꾸지 않았다. 번들 API는 system 컨텍스트로 읽어 모든 사용자에게 정책·스크립트를 전달한다.
  - UI Policy 조건 저장 검사(`DynamicFormWriteHook`)는 dot-walk·`gs.getUserID()` 밖 `javascript:` 값에 더해 **대상 테이블(상속 포함)에 없는 필드도 400**. Client Script `type=onChange`는 `field` 필수·존재 검사. 액션 `(ui_policy, field)` 중복은 400.
  - 번들 순서: `order` 오름차순, 같으면 가까운 테이블(자기 → 부모) 먼저. 액션은 사용자가 읽을 수 있는 필드만. 비전역 UI Script는 번들에 넣지 않는다.
  - 정책은 상태 없이 매번 전체 재평가(값 → 상태 순수 함수). 거짓 + `reverse_if_false=false`면 그 정책은 아무것도 지정하지 않으므로 앞 정책·딕셔너리 상태가 드러난다. 스크립트 `form.setX` 지정은 폼 세션 동안 유지되고 정책보다 우선한다.
  - Client Script 서버 구문 검사는 `ScriptKind.CLIENT`(`(function () { … })`로 감싸 GraalJS parse) — async·화살표 함수 등 브라우저 문법 허용.
  - 메시지 프로토콜 보강(`client-script-api.md`): `run`에 `script_sys_id`(스크립트 1건씩 실행해 시간 초과 스크립트 특정), `sync`는 `{fields}` 묶음, Worker → 메인 `ready` 추가. Worker 전역에서 `postMessage`도 지워 메시지 위조 차단.
  - onLoad·onChange의 반환 Promise는 기다리지 않는다(1초 제한은 동기 실행). 같은 필드 연속 입력의 onChange는 아직 시작하지 않았으면 하나로 합친다. callInclude 한도 초과는 `{status:429, code:'TOO_MANY_CALLS'}`로 reject.
  - UI Script 로드가 1초 안에 끝나지 않으면 그 폼에서 Client Script를 실행하지 않는다(폼은 동작).
  - Monaco: `monaco-editor` 0.57.0(0.58.0은 공개 2주 미만). 0.57.0이 의존하는 dompurify 3.4.15(low 취약점)는 npm `overrides`로 승인된 3.4.18에 맞췄다. `@playwright/test` 1.65.1. 서버·클라이언트 `.d.ts`는 `src/platform/script/types/`(앱 tsconfig 제외, `?raw`로 로드), 편집기 초점마다 해당 정의만 활성화. 의미 검사는 끄고(다른 스크립트 전역을 알 수 없음) 구문 검사·자동완성만.
  - CSP: 페이지 `style-src 'unsafe-inline'` 허용(Monaco, 사용자 승인). 값은 `client/config/csp.ts`(Vite dev·preview 플러그인)와 nginx 템플릿에 같이 둔다. dev 서버는 React Fast Refresh 인라인 스크립트 때문에 페이지 CSP를 붙이지 않고 Worker CSP만.
  - Playwright는 `vite build && vite preview` + `context.route` API 모킹으로 검증(서버 불필요, 사용자 결정). nginx 헤더 자체는 E2E 대상이 아니다.
- 2026-12-03 (M5.3 구현): 폼 디자이너·관리 메뉴·Update Set 상세/원격/가져오기·백그라운드 스크립트·버전 탭·Include 사용처. baseline-system 1.2.0 (마이그레이션 없음), `@dnd-kit/core` 6.3.1·`@dnd-kit/sortable` 10.0.0·`@dnd-kit/utilities` 3.2.2. 구현 중 결정:
  - `@dnd-kit/sortable`(+ 의존 `@dnd-kit/utilities`) 추가 승인 (사용자 결정). 섹션 안·섹션 간 정렬에 사용.
  - "이 Include를 사용하는 스크립트"는 관련 목록이 아니라 `sys_script_include` **폼 확장 패널**로 둔다 (참조 관계가 아닌 문자열 검색 API, 사용자 결정). `GET /api/v1/script/usages`는 `scope.Name`이면 짧은 이름(`include('Name')`)도 찾는다 — 같은 스코프 안 호출을 놓치지 않기 위함. 결과는 실행 사용자 ACL로 읽고 테이블당 200건까지(`truncated`).
  - 테이블 폼의 필드·Choice 목록도 **폼 확장 패널**(`sys_db_object`, 내장 리스트 + 새로 만들기 시 `name` 미리 채움). `sys_dictionary.name`·`sys_choice.name`이 참조가 아닌 테이블 이름 문자열이라 §9.1의 관련 목록(참조 관계)으로 표현할 수 없다. 패널에 "폼 디자인" 링크.
  - baseline-system 1.2.0: 새 메뉴 "시스템 UI"(뷰·폼·리스트 레이아웃·UI Policy·Client Script·UI Script·애플리케이션 메뉴·모듈), "스크립트"(roles `admin,script_admin`: BR·Script Include·시스템 로그, 백그라운드 스크립트 모듈은 roles `admin`), Update Set 메뉴에 "업데이트 세트 가져오기"(URL). 기존 시스템 정의·보안·속성 메뉴는 그대로(시스템 속성은 별도 메뉴 유지). 관련 목록이 있는 기본 `sys_ui_form` 7건(사용자·그룹·ACL·UI Policy·애플리케이션 메뉴·Update Set·원격 Update Set) — `password_hash`·원격 세트 `document`는 레이아웃에서 뺐다. `sys_ui_list`는 자동 컬럼으로 충분해 추가하지 않았다.
  - 디자이너는 저장된 `sys_ui_form`(Table API, admin)을 직접 편집하고, 없으면 번들의 해석된 레이아웃(부모·다른 뷰·자동)에서 시작해 이 테이블·뷰용 레코드를 새로 만든다. 저장 = Table API insert/PATCH(`If-Match`) → 레코드 엔진 경로라 Update Set 캡처. 서버 변경 없음(기존 `FormLayoutValidator`가 없는 필드·중복 필드 400).
  - 키보드 대안: 요소를 선택하면 위로·아래로·이전/다음 섹션·한 행 전체·제거 버튼, 섹션은 ↑↓ 버튼, 팔레트는 "추가" 버튼(추가할 섹션 선택). 드래그 손잡이는 dnd-kit 키보드 센서도 지원. 이동은 `aria-live`로 알린다.
  - 미리보기는 `FormSections`만 그린다(UI Policy·Client Script 미실행). 새 필드는 디자이너 안 양식으로 `sys_dictionary`를 만들고 번들을 다시 읽어 팔레트에 나온다(편집 중 레이아웃 유지).
  - Update Set 엔트리 diff의 "이전 버전" = 같은 레코드의 `sys_update_version` 중 이 세트가 출처가 아닌 최신 버전(없으면 새 레코드). 최상위 키 단위 텍스트 비교.
  - 원격 세트 문제 목록은 Preview 응답 또는 Table API(`sys_update_preview_problem`)로 읽는다(별도 GET API 없음). Commit은 해결 불가 error·미선택 문제가 있으면 비활성.
  - Update Set Export는 `result`로 감싸지 않은 JSON이라 `apiFetchRaw`(401 갱신 포함)를 추가했다.
  - dnd-kit은 드롭 직후 click 하나를 막는다(드롭이 버튼 클릭이 되지 않게) — 라이브러리 기본 동작으로 둔다.
  - 테이블(`sys_db_object`) 폼에는 디자이너 링크가 두 개다: 폼 상단 "폼 디자인"은 그 폼(=`sys_db_object`)의 레이아웃, 필드 패널 링크는 그 테이블의 레이아웃. 브라우저 시연에서 상단 링크로 들어가 [새 필드]를 만들어 코어 테이블에 필드가 생긴 사례가 있어, 필드 패널 링크 문구를 "이 테이블({table})의 폼 디자인"으로 구분했다.
- 2026-12-03 (M5.3 브라우저 인수): demo→target 전체 흐름(1.1~1.9)을 브라우저 창 두 개로 시연, 사용자 확인. 인수 중 수정:
  - Monaco `depends on UNKNOWN service ICodeLensCache` 등 페이지 오류: 0.57의 JSON·TS 언어 모드가 지연 로드(`jsonMode` → `internal/common/workers`)하며 에디터 contrib를 서비스 초기화 뒤에 등록해, 에디터를 다시 만들 때(저장·화면 이동) 발생. `monacoSetup.ts`에서 `monaco-editor/features/register.all`(0.57의 `editor.all` 대체)을 첫 에디터 생성 전에 import.
  - 브라우저 탭 제목에 테넌트 표시 `[{tenant}] {제목} | VulnOps` (같은 도메인에서 여러 테넌트를 열 때 구분, 사용자 요청). P-09 결정 로그 참고.
  - Back out은 Commit이 만든 테이블에 데이터가 있으면 409 `BACKOUT_DATA_EXISTS`로 거절하고, 비어 있으면 테이블째 삭제한다(구현 확인, 가이드 문구 수정).
- 2026-12-04: **html 리치 텍스트 편집기 도입 (§6.5·§6.6, 범위 밖 → M7.1a)**. 계기: 취약점 앱(A-01)의 조치 방법(remediation) 같은 html 필드를 textarea로 HTML 원문 편집하는 것은 실사용이 어렵다(데모 테넌트 설치 후 확인). 후보 비교(Tiptap·Lexical·Slate·Quill·CKEditor 5·TinyMCE) 후 사용자 결정:
  - **Tiptap 3 (MIT) 채택**. TinyMCE는 서비스나우가 쓰는 편집기라 유사성은 가장 높지만 7부터 GPLv2+ 또는 상용이고 자체 호스팅에도 라이선스 키가 필요해, 상용 SaaS에는 사실상 구매가 필요하다. CKEditor 5도 같은 이유로 제외. Lexical은 1.0 전이라 API 변경이 잦고 HTML 연동 작업이 많으며, Slate는 저수준·한글 IME 이슈 이력, Quill은 2024-11 이후 배포 없음으로 제외
  - 라이브러리 승인: `@tiptap/react`·`@tiptap/pm`·`@tiptap/starter-kit`·`@tiptap/extension-link`·`@tiptap/extension-table` (3.x, MIT). 툴바 UI는 직접 구현
  - **저장 시 서버 sanitize** (§6.6): 편집기 스키마·표시 시점 DOMPurify만으로는 Table API·스크립트의 직접 저장을 막지 못하므로, 레코드 엔진에서 같은 허용 목록으로 정리한다. 서버 라이브러리는 구현 계획 때 확정(승인 대상)
  - 이미지는 첨부(P-11, M8) 이후. 그 전에는 붙여넣은 이미지·base64 제거
  - 일정: **M7.1a** — PR #29(M7.1)·#30(로드맵) 머지 후 별도 PR, 그다음 M7.2. ROADMAP M7 섹션에는 그때 추가한다(#29와 충돌 방지)
- 2026-12-04 (M7.1a 구현):
  - 서버 sanitize 라이브러리는 **jsoup `Safelist`** (사용자 결정). OWASP Java HTML Sanitizer는 마지막 배포 2024-03·Guava 의존으로 제외. 허용 밖 태그는 내용만 남기고 제거, `a`에는 `rel="noopener noreferrer nofollow"`·`target="_blank"`를 강제한다
  - Tiptap 3 StarterKit에는 Link·Underline이 포함되어 있어 `StarterKit.configure({ link })`로 설정한다(`@tiptap/extension-link`는 승인 목록대로 직접 의존성 유지). StarterKit의 **TrailingNode는 끈다** — 문서 끝에 빈 `<p></p>`를 붙여 저장 값이 바뀐다
  - 편집 중 값 반영은 300ms 디바운스, 포커스 아웃·언마운트 시 즉시 반영(저장 버튼 클릭 전 blur로 반영됨). 외부 값 변경(Client Script `setValue`, 다시 불러오기)은 onChange 없이 편집기에 반영
  - 링크 입력은 `window.prompt`(http·https·mailto만). 전용 링크 대화상자는 필요해지면 개선
  - Tiptap 추가로 늘어난 npm audit 항목 없음
  - 접근성 속성(aria-invalid·required·describedby)은 `editorProps.attributes` 함수로 준다. effect에서 `editor.view.dom`에 접근하면 Tiptap 3은 마운트 전 예외를 던진다(jsdom에서는 드러나지 않고 실제 브라우저 e2e에서 발견)
  - jsoup는 **1.24.1**로 올렸다: 1.21.1에 CVE-2026-75140(HIGH, 깊은 중첩 HTML DoS, 1.23.2에서 수정)이 있어 PR #31 Trivy 스캔이 실패했다. 버전 확인은 Maven 검색 API가 아니라 `repo1.maven.org/.../maven-metadata.xml`로 한다(검색 인덱스가 오래됨)
