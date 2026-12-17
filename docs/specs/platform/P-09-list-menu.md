# P-09: 리스트 레이아웃, 메뉴/모듈, 내비게이션 (앱 셸)

> 상태: M1.5 셸 완료(데이터는 fixture), M5 §3·§4·§7 APPROVED (2026-12-02) · 마일스톤: M1.5(셸, fixture 데이터) / M5.1(메뉴·즐겨찾기·히스토리 서버 연결, 리스트 레이아웃) — M5 단계 구분은 P-08 §2 · 참조: core-schema.md(UI), client/CLAUDE.md, P-08

## 1. 목적
모든 화면이 공통으로 쓰는 **앱 셸**(상단 고정바 + 좌측 내비게이터 + 메인 콘텐츠)을 정의한다.
메뉴는 ServiceNow와 같은 방식으로 **애플리케이션 메뉴(`sys_app_application`) → 모듈(`sys_app_module`)** 2단 레코드로 정의하고, 앱 패키지로 배포한다. 메뉴 전용 코드는 만들지 않는다.

## 2. 화면 구성 (M1.5)
```
┌──────────────────────────────────────────────────────────────────────┐
│ [≡] VulnOps   [★ 즐겨찾기] [⟲ 히스토리]      [🔍 검색 ________]  [👤 사용자 ▾] │  상단바(고정, 48px)
├───────────────┬──────────────────────────────────────────────────────┤
│ [필터______][📌]│                                                      │
│ 전체│즐겨찾기│히스토리│                    Main                       │
│ ▾ 시스템 정의   │            (홈 페이지 설정에 따라 로딩)                 │
│    테이블       │                                                      │
│    딕셔너리     │                                                      │
│ ▸ 시스템 보안   │                                                      │
└───────────────┴──────────────────────────────────────────────────────┘
   좌측 내비게이터(280px)          메인 콘텐츠
```

### 2.1 상단바
| 요소 | 동작 |
|---|---|
| 메뉴 토글 `≡` | 내비게이터 열기/닫기. 고정 상태면 접기/펼치기 |
| 로고 `VulnOps` | 홈 페이지로 이동 (§2.4) |
| 즐겨찾기 `★` | 드롭다운: 즐겨찾기 목록, 클릭 시 이동. 마지막 항목 "내비게이터에서 관리"는 내비게이터의 즐겨찾기 탭을 연다 |
| 히스토리 `⟲` | 드롭다운: 최근 방문 페이지(최신순 최대 30개), 클릭 시 이동 |
| 전역 검색 | 입력 중 드롭다운에 **일치하는 모듈·히스토리** 표시(클라이언트 필터). Enter → `/app/search?q=` (M1.5는 "검색 준비 중" 자리표시자. 레코드 전문 검색은 별도 spec) |
| 사용자 메뉴 | 이름·이니셜 아바타. 드롭다운: 프로필, 환경 설정, (Impersonate — M3), 로그아웃. M1.5에서는 fixture 사용자, 항목은 비활성 |
| 스코프·Update Set 선택기 | Role이 있는 사용자(fulfiller)에게 표시. 스코프를 고르면 그 스코프의 세트만 보인다 (P-07 §2, 2026-12-09) |

### 2.2 좌측 내비게이터
- **고정(pinned)**: 메인 콘텐츠를 밀어내고 항상 표시. 📌 버튼으로 전환.
- **숨김(unpinned)**: 기본은 닫힘. `≡`로 열면 메인 콘텐츠 위 **오버레이 레이어**로 표시되고, 바깥 클릭·`Esc`·모듈 선택 시 닫힌다.
- 화면 폭 1024px 미만에서는 고정 설정과 관계없이 오버레이로 동작한다.
- 탭: **전체**(애플리케이션 메뉴 트리) / **즐겨찾기** / **히스토리**.
- 필터 입력: 애플리케이션·모듈 제목에 대해 대소문자 무시 부분 일치. 일치하는 모듈이 있는 애플리케이션은 자동 펼침, 일치 문자열 강조. 애플리케이션 제목이 일치하면 그 하위 모듈 전체 표시.
- 애플리케이션 펼침/접힘 상태는 세션 동안 유지.
- 모듈 행에 마우스를 올리면 ☆ 표시 → 클릭으로 즐겨찾기 추가/제거.
- 현재 경로와 같은 모듈은 강조(`aria-current="page"`).
- 구분선(SEPARATOR) 모듈은 소제목으로 렌더링하고 클릭되지 않는다.

### 2.3 메인 콘텐츠
- React Router `Outlet`. 셸 안의 라우트:

| 경로 | M1.5 동작 | 이후 |
|---|---|---|
| `/` | 홈 페이지로 리다이렉트 (§2.4) | 동일 |
| `/app/home` | "Main" 표시 | 홈페이지/대시보드 (별도 spec) |
| `/app/{table}/list?query=&view=` | 자리표시자(테이블명·쿼리 표시) | 범용 리스트 (M5) |
| `/app/{table}/new?view=` | 자리표시자(테이블명 표시) | 새 레코드 폼 (P-08, M5) |
| `/app/{table}/{sysId}?view=` | 자리표시자(테이블명·sysId 표시) | 범용 폼 (P-08, M5) |
| `/app/search?q=` | 자리표시자 | 전역 검색 |
| `/p/{page_id}?이름=값` | - | UI 페이지 (P-20). `show_shell=false`면 셸 없이 표시 |
| 그 밖의 `/app/*` | 셸 안의 "페이지를 찾을 수 없음" | 동일 |

- 경로 규칙: 한 단계(`/app/home`, `/app/search`)는 셸 고정 페이지, 두 단계 이상은 `/app/{table}/…`. 따라서 테이블 이름과 고정 페이지가 겹치지 않는다. `list`·`new`는 예약어이고 레코드는 UUID `sysId`로만 연다.
- 빈 값 파라미터(`query=`, `view=`)는 URL에서 생략한다.

- 페이지 이동 시 브라우저 제목을 `[{테넌트}] {페이지 제목} | VulnOps`로 바꾸고 히스토리에 기록한다. 테넌트는 `/auth/me`를 받기 전이면 생략한다.

### 2.4 홈 페이지 결정
우선순위: 사용자 설정 `sys_user_preference(name='vulnops.ui.home_page')` → 시스템 속성 `vulnops.ui.home_page` → 기본값 `/app/home`.
- 값은 `/app/`·`/p/`(UI 페이지, P-20)로 시작하는 내부 경로만 허용. 그 외 값은 무시하고 기본값 사용.
- M1.5에서는 fixture 설정을 쓰고, M5에서 Table API로 읽는다. 시스템 속성 레코드는 M5에서 baseline-system 패키지에 추가한다.

## 3. 메뉴 데이터 모델 (테이블 생성·관리 화면은 M5)
두 테이블 모두 메타데이터(`update_synch=true`, `sys_scope`/`sys_update_name`/`sys_policy` 보유) → Update Set 캡처·앱 패키지 대상.

### sys_app_application (애플리케이션 메뉴)
| 컬럼 | 타입 | 설명 |
|---|---|---|
| title | string(100) | 메뉴 제목 (필수) |
| order | integer | 정렬 (오름차순, 같으면 title) |
| roles | string(1000) | 쉼표로 구분한 Role 이름. 비면 로그인 사용자 전체 |
| active | boolean | 기본 true |
| hint | string(255) | 툴팁 |
| description | string(1000) | |

### sys_app_module (모듈)
| 컬럼 | 타입 | 설명 |
|---|---|---|
| title | string(100) | 모듈 제목 (필수) |
| application | reference → sys_app_application | 소속 메뉴 (필수) |
| order | integer | 메뉴 안 정렬 |
| link_type | choice | 아래 표 |
| name | string(80) | 대상 테이블 (LIST/NEW). 딕셔너리에 있는 테이블만 |
| filter | conditions | Encoded Query (LIST) |
| view_name | string(40) | 리스트·폼 뷰 |
| query | string(1000) | URL 인자 (URL 링크의 대상) |
| roles | string(1000) | 비면 애플리케이션 roles를 따름 |
| override_menu_roles | boolean | true면 애플리케이션 roles 대신 모듈 roles만 검사 |
| window_name | string(40) | `_blank`면 새 탭 (URL만) |
| active | boolean | 기본 true |
| hint | string(255) | 툴팁 |

| link_type | 이동 경로 |
|---|---|
| LIST | `/app/{name}/list?query={filter}&view={view_name}` |
| NEW | `/app/{name}/new?view={view_name}` |
| HOMEPAGE | `/app/home` |
| URL | `query`. `/app/`·`/p/`로 시작하면 셸 안에서 이동, `https://`·`http://`면 새 탭(`rel="noopener noreferrer"`). 그 외 스킴(`javascript:` 등)은 렌더링하지 않음 |
| SEPARATOR | 이동 없음 (소제목) |

### 표시 규칙 (서버에서 적용, M5)
- 모듈 표시 = `active` && 애플리케이션 `active` && Role 조건 충족. Role 조건: `override_menu_roles`이면 모듈 roles만, 아니면 애플리케이션 roles와 (비어 있지 않은) 모듈 roles 모두. admin은 모든 Role 조건을 통과.
- 메뉴 표시는 UX일 뿐이다. 대상 데이터 접근은 ACL이 판단한다.
- 표시할 모듈이 하나도 없는 애플리케이션은 숨긴다.

### 즐겨찾기·히스토리 (M5)
| 테이블 | 컬럼 | 비고 |
|---|---|---|
| sys_ui_bookmark | user, title, url, module(reference, 선택), order | 사용자 데이터 (캡처 안 함, `no_audit=true`). 본인 것만 읽기/쓰기 |
| sys_ui_navigator_history | user, title, url, table_name, document_key, visited_on | 사용자 데이터 (`no_audit=true`). 사용자당 최신 100개 유지 |

- 고정 상태는 사용자 설정 `vulnops.ui.navigator.pinned`(true/false)로 저장.

## 4. API
- `GET /api/v1/ui/navigator` (M5): 현재 사용자에게 표시할 메뉴 트리. 서버가 §3 표시 규칙을 적용해 반환한다. 형식은 `.claude/rules/api-contract.md`(`result` 래핑, snake_case)를 따른다.
```json
{
  "result": {
    "applications": [
      { "sys_id": "…", "title": "시스템 정의", "hint": null,
        "modules": [
          { "sys_id": "…", "title": "테이블", "link_type": "LIST", "table": "sys_db_object",
            "filter": "", "view": "", "url": "/app/sys_db_object/list", "target": "self", "hint": null }
        ] }
    ]
  }
}
```
- `url`·`target`은 서버가 link_type 규칙으로 계산한다. 클라이언트도 같은 규칙으로 `url`을 다시 검증하고(`/app/`·`/p/` 또는 http/https만), 아니면 렌더링하지 않는다.
- 즐겨찾기·히스토리·사용자 설정은 Table API(`sys_ui_bookmark`, `sys_ui_navigator_history`, `sys_user_preference`)를 쓴다.
- **M1.5**: 위 `result`와 같은 형태의 fixture를 `client/src/api/navigation.ts`가 반환한다. 사용자·홈 설정도 fixture. M5에서 이 파일만 HTTP 호출로 바꾼다.

## 5. 클라이언트 구조 (M1.5)
```
client/src/
├── app/shell/      AppShell, TopBar, Navigator, MainContent(Outlet), 상단 드롭다운들, *.module.css
├── app/routes.tsx  §2.3 라우트
├── api/navigation.ts  메뉴 트리·현재 사용자·홈 설정 (M1.5 fixture)
└── shared/
    ├── i18n/       t(key, params) + ko 사전 (셸 문구)
    ├── icons/      인라인 SVG 아이콘 컴포넌트
    └── theme.css   CSS 변수 (색·간격·상단바/내비게이터 크기)
```
- 스타일: CSS Modules + CSS 변수. 새 라이브러리 없음.
- 쿼리 키: `['ui', 'navigator']`, `['ui', 'me']`, `['ui', 'homePage']`.
- 셸 상태(고정·열림·즐겨찾기·히스토리)는 React context. M1.5에서는 메모리에만 두고(새로고침 시 초기화), M5에서 서버에 저장한다.
- 메뉴 제목·사용자 입력은 텍스트로만 렌더링 (`dangerouslySetInnerHTML` 사용 안 함). 필터 강조는 문자열 분할로 구현.
- 접근성: `header`/`nav`/`main` 랜드마크, 토글 버튼 `aria-expanded`/`aria-controls`, 드롭다운·오버레이 `Esc` 닫기와 포커스 복귀, 키보드만으로 메뉴 이동 가능.

## 6. 인수 조건
### M1.5
- [x] `/` 접속 시 홈 페이지 결정 규칙(§2.4)에 따라 이동하고, 기본값일 때 메인 영역에 "Main"이 보인다.
- [x] 내비게이터가 fixture의 애플리케이션·모듈을 order 순으로 표시하고, SEPARATOR는 클릭되지 않는다.
- [x] 필터 입력 시 일치 모듈만 남고 해당 애플리케이션이 펼쳐진다. 일치가 없으면 "결과 없음".
- [x] 고정 ↔ 숨김 전환: 숨김 상태에서는 오버레이로 열리고 바깥 클릭·Esc·모듈 선택 시 닫힌다. 고정 상태에서는 모듈 선택 후에도 유지된다.
- [x] LIST/NEW 모듈 클릭 시 §3 규칙의 경로로 이동하고 해당 모듈이 강조된다. 허용되지 않은 스킴의 URL 모듈은 렌더링되지 않는다.
- [x] 페이지 이동이 히스토리(상단 드롭다운·내비게이터 탭)에 최신순으로 쌓인다 (같은 URL은 맨 위로 이동, 최대 30개).
- [x] 모듈 즐겨찾기 추가/제거가 상단 드롭다운·내비게이터 탭에 반영된다.
- [x] 전역 검색 입력 시 일치하는 모듈·히스토리가 보이고, Enter 시 `/app/search?q=`로 이동한다.
- [x] 사용자 메뉴에 fixture 사용자 이름이 보인다.
- [x] 셸 문구는 모두 `t()` 키를 쓴다.
- [x] client test·lint·typecheck 통과.

### M5
> M5.1 검증: 서버 `UiTests`, 클라이언트 `AppShell.test.tsx`·`ListView.test.tsx`.
- [x] 메뉴·모듈 레코드를 관리 화면(범용 리스트/폼)에서 만들면 새로고침 후 내비게이터에 반영된다. (범용 폼 `/app/sys_app_module/new` + navigator API. 관리 메뉴는 M5.3 baseline-system 1.2.0)
- [x] Role 조건(§3)에 맞지 않는 사용자에게 메뉴가 보이지 않는다 (서버 응답에서 제외).
- [ ] 메뉴 레코드 변경이 현재 Update Set에 캡처되고 앱 패키지로 Export된다. (캡처는 M5.1, Update Set Export → 다른 테넌트 Commit은 M5.3 `UiAdminTests`에서 확인. 앱 패키지(`x_` 스코프) Export는 M6 x_vuln 패키지에서 확인)
- [x] 즐겨찾기·히스토리·고정 상태가 새로고침·재로그인 후에도 유지되고, 다른 사용자의 것은 보이지 않는다.
- [x] 리스트 컬럼이 §7.2 해석 규칙대로 결정되고, 개인 컬럼 설정·페이지 크기가 새로고침 후 유지된다.
- [x] 필터 빌더로 AND/OR/그룹 조건을 만들면 URL `query`에 반영되고 breadcrumb 클릭으로 조건을 줄일 수 있다.
- [x] 컬럼 정렬·페이징이 `X-Total-Count`와 맞게 동작한다.
- [x] field read ACL 거부 필드는 컬럼·필터 필드 목록에 나오지 않는다.
- [x] 선택 삭제에서 일부 실패 시 실패 건과 사유가 표시된다.

## 7. 리스트 레이아웃 (M5.1)
### 7.1 데이터 모델
| 테이블 | 핵심 컬럼 | 비고 |
|---|---|---|
| sys_ui_list | table, view(reference sys_ui_view), columns(json), default_order(string 250, 예 `ORDERBYDESCsys_updated_on`), page_size(integer, 기본 20) | 메타데이터 (캡처·패키지 대상). (table, view) unique |
| sys_ui_list_user | user, table, view, columns(json), page_size | 사용자 데이터 (캡처 안 함, `no_audit=true`). 본인 것만 읽기/쓰기 — ACL·user 강제는 §7.5와 같음. (user, table, view) unique |
- `columns` 형식: `[{"field": "number"}, {"field": "assigned_to.name"}]` — dot-walk 최대 3단계(P-03), 최대 20개. 저장 시 딕셔너리로 필드 존재 검사 → 400 `errors[].field=columns`.

### 7.2 컬럼 해석 규칙
1. 사용자 설정 `sys_ui_list_user(user, table, view)` → 2. `sys_ui_list(table, view)` → 3. `(table, default)` → 4. 상속 체인의 부모에서 2~3 반복 → 5. **자동**: 표시 필드(P-02 §7 규칙) + 딕셔너리 순 활성 필드 최대 6개(표준 컬럼·script·json·html·journal·password 계열 제외) + `sys_updated_on`
- field read ACL 거부 컬럼은 서버가 제외한다 (사용자에게 "숨김" 표시 없음).
- 정렬: URL `query`의 `ORDERBY…` → 없으면 `default_order` → 없으면 `ORDERBYDESCsys_updated_on`.

### 7.3 리스트 번들 API·데이터
- `GET /api/v1/ui/list/{table}?view=` → `{table, label, view, columns:[{field, label, type, sortable}], default_order, page_size, personalized, permissions:{create, delete}, filter_fields:[{field, label, type, choices?, reference?}]}`. `filter_fields`는 쿼리 가능한 필드(P-05 결정 로그 Q3 기준)만.
- 데이터: `GET /api/v1/table/{table}?query=&fields={columns}&display_value=all&limit=&offset=`, 총 건수는 `X-Total-Count`.
- 개인 설정 저장·초기화: Table API `sys_ui_list_user` (초기화 = 레코드 삭제).

### 7.4 화면 (`/app/{table}/list?query=&view=`)
```
┌ 취약점  [새로 만들기] [⚙ 컬럼]                      1-20 / 134  [◀][▶] [20▾] ┐
│ 필터: 전체 > 상태 = 열림 > 우선순위 <= 2   [▼ 조건 편집]                     │  breadcrumb
├──┬────────────┬──────────┬────────┬─────────────────────────────────────────┤
│☐ │ 번호 ▲      │ 상태      │ 담당자  │ …                                        │
│☐ │ VUL0001001 │ 열림      │ 홍길동  │                                          │
└──┴────────────┴──────────┴────────┴─────────────────────────────────────────┘
 선택한 2건: [삭제]
```
- **필터 빌더**: 행 = (필드, 연산자, 값). 행 간 AND / OR(`^OR`), 그룹 추가(`^NQ`). 필드 타입별 연산자·값 위젯(choice → 선택, reference → 자동완성, 날짜 → 날짜 입력, boolean → 참/거짓). dot-walk 필드 선택은 reference 필드 펼침(최대 3단계). 결과는 Encoded Query 문자열로 직렬화해 URL `query`에 반영(뒤로 가기로 이전 필터 복귀). 파서·직렬화는 `platform/query/encodedQuery.ts`(P-08과 공용).
- **breadcrumb**: 조건마다 클릭 시 그 지점까지만 남김. "전체"는 조건 제거(정렬은 유지).
- **정렬**: 컬럼 머리글 클릭 → 오름 → 내림 순환 (단일 정렬). `sortable=false`(json 등)는 클릭 불가.
- **페이지**: 크기 20/50/100 (최대 100, 개인 설정에 저장), 이전/다음, `1-20 / 134` 표시.
- **행**: 첫 컬럼(표시 필드) 링크 → `/app/{table}/{sysId}?view=`. reference 값은 대상 레코드 링크.
- **선택 삭제**: delete 권한 있을 때만. 확인 대화상자 → 건별 `DELETE` 순차 실행(배치 API는 M7), 실패 건은 사유와 함께 목록 표시.
- **컬럼 설정** `⚙`: 사용 가능 필드 ↔ 선택 컬럼(순서 변경) 대화상자 → 개인 설정 저장. admin은 [뷰 기본값으로 저장] 버튼으로 `sys_ui_list` 저장(Update Set 캡처).
- 빈 결과: "레코드가 없습니다". 403: "이 테이블을 볼 권한이 없습니다". 없는 테이블 404 → 셸의 "페이지를 찾을 수 없음".
- 관련 목록(P-08 §6.4)은 같은 컴포넌트를 고정 조건·축소 모드(필터 빌더 숨김, breadcrumb은 표시)로 임베드한다.
- 쿼리 키: `['ui', 'list', table, view]`, `['table', table, query, fields, limit, offset]`.

### 7.5 메뉴·즐겨찾기·히스토리 연결 (M5.1)
- 테이블: `sys_app_application`, `sys_app_module`(§3, 메타데이터), `sys_ui_bookmark`, `sys_ui_navigator_history`(사용자 데이터)를 Flyway + baseline-core 자기 기술 레코드로 추가.
- `GET /api/v1/ui/navigator` 구현(§4), `client/src/api/navigation.ts` fixture → HTTP 교체. fixture 메뉴는 baseline 패키지 레코드로 옮긴다.
- 사용자 데이터 테이블(`sys_ui_bookmark`, `sys_ui_navigator_history`, `sys_ui_list_user`)은 `no_audit=true` (페이지 이동마다 감사가 쌓이지 않게. `syslog`와 같은 방식).
- ACL: 로그인 사용자 create, read/write/delete는 조건 `user=javascript:gs.getUserID()`. before insert에서 `user`를 현재 사용자로 강제(다른 값이면 무시하고 덮어씀). before update에서 `user` 변경은 400 `errors[].field=user` (다른 사용자에게 레코드를 넘기지 못하게).
- `url`(즐겨찾기·히스토리)은 `/app/`로 시작하는 같은 출처 상대 경로만 허용(`//`·`\`·제어문자 불가), 그 외 400 `errors[].field=url`. 클라이언트도 같은 규칙으로 다시 검증하고 라우터 링크로만 렌더링한다 (§4 모듈 URL 검증 재사용). 외부 URL 즐겨찾기는 범위 밖.
- 히스토리 기록: 페이지 이동 시 클라이언트가 POST(같은 URL이 최신 항목이면 `visited_on`만 PATCH). 사용자당 100개 초과분은 after insert에서 오래된 것부터 삭제(엔진 경로, system 컨텍스트).
- 고정 상태·홈 페이지: `sys_user_preference`(`vulnops.ui.navigator.pinned`, `vulnops.ui.home_page`), 시스템 속성 `vulnops.ui.home_page`를 baseline-system에 추가 (§2.4).

## 8. 범위 밖
- 레코드 전문 검색(전역 검색 결과 페이지), 홈페이지/대시보드 위젯, 메뉴 제목 다국어(P-17), Impersonate(P-04), 다크 테마.

## 9. 결정 로그
- 2026-12-01: 초안. 셸을 M1.5로 앞당김 (ROADMAP 결정 참고). M2 전에는 로그인·Table API가 없으므로 메뉴·사용자·홈 설정은 client fixture로 공급하고, `api/navigation.ts`만 바꿔 M5에서 연결한다.
- 2026-12-01: 스타일은 CSS Modules + CSS 변수, 아이콘은 인라인 SVG. 새 라이브러리 없음.
- 2026-12-01: 메뉴는 ServiceNow 방식(애플리케이션 → 모듈, link_type, roles/override_menu_roles)을 따른다. 메뉴 트리는 서버가 Role 필터링 후 전용 API로 내려준다 (클라이언트에서 Role 판단 안 함).
- 2026-12-01: M1.5의 셸 상태는 메모리에만 둔다 (localStorage 미사용, M5에서 서버 저장).
- 2026-12-01: 화면 URL에 ServiceNow 고유 이름을 쓰지 않는다. prefix `/now/` → `/app/`, `{table}_list`·`{table}.do?sys_id=`·`sysparm_*`·`sys_id=-1` 대신 `/app/{table}/list?query=&view=`, `/app/{table}/{sysId}`, `/app/{table}/new`. REST(`/api/v1/table/{table}/{sys_id}`)와 같은 모양. 내부 이름(`sys_` 테이블, `sys_id`)은 이번 범위 밖.
- 2026-12-01: navigator API를 api-contract 규칙에 맞춤 — `/api/v1/ui/navigator`, `result` 래핑, snake_case 필드. M1.5 테스트는 MSW 대신 `api/navigation` 모듈을 `vi.mock`으로 대체한다 (fixture 결정, 네트워크 호출 없음). M5에서 HTTP로 바꿀 때 MSW 도입 여부를 다시 정한다.
- 2026-12-01: M1.5 구현 완료. 인수 조건은 `client/src/app/shell/AppShell.test.tsx`(통합)·`navigatorModel.test.ts`·`shared/url.test.ts`로 검증. 히스토리 제목은 현재 URL과 같은 모듈이 있으면 모듈 제목, 없으면 페이지 기본 제목(`{table} 리스트` 등). 404 페이지는 히스토리에 남기지 않는다.
- 2026-12-02: M5 §7 리스트 레이아웃·연결 초안. 리스트/폼 메타데이터는 번들 API(`/api/v1/ui/list|form/{table}`), 데이터는 Table API로 분리 (P-08 결정 로그). 클라이언트 테스트는 M5부터 MSW 사용 (M1.5의 `vi.mock` 결정 재결정). 메뉴 fixture는 baseline 패키지 레코드로 이전.
- 2026-12-02: M5 범위(§3·§4·§7) 승인 (P-08과 함께).
- 2026-12-02 (PR #22 리뷰 반영): 사용자 데이터 테이블 3개 `no_audit=true`, `user` 변경 금지(before update 400)와 `sys_ui_list_user`에 같은 ACL 적용, 즐겨찾기·히스토리 `url`은 `/app/` 상대 경로만 허용.
- 2026-12-02 (M5.1 구현): 사용자 소유 데이터 강제는 BR 레코드가 아닌 플랫폼 Java 훅 `UserDataWriteHook`으로 (사용자 결정 — BR 비활성화로 보호가 풀리지 않게, 히스토리 정리는 system 컨텍스트). 같은 규칙을 `sys_user_preference`에도 적용하고, admin이 아니면 `vulnops.ui.` 설정만 쓸 수 있다 (현재 Update Set 설정 보호). `url`은 `//`·`\`·공백·제어문자 불가 (클라이언트 `isAppPath`도 `//` 거부로 맞춤).
- 2026-12-02: fixture 메뉴는 baseline-system 1.1.0 레코드(레코드 엔진 경로)로 이전, 시스템 메뉴 roles=`admin`. `default` 뷰·`vulnops.ui.home_page` 속성도 baseline-system. `api/fixtures/navigator.ts` 삭제.
- 2026-12-02: 리스트 번들에 `view_sys_id`(개인 설정 저장), `display_field`, `available_fields`(컬럼 설정), `filter_fields[].reference_display` 추가. delete 표시는 빈 레코드 기준 판정이라 조건부 delete 규칙만 있는 테이블은 선택 삭제가 숨겨진다 (서버가 건별 판단). 셸은 서버 히스토리를 읽기 전 방문을 보류했다가 1건만 저장(중복 방지).
- 2026-12-02: 셸 틀 테스트(`AppShell.test.tsx`)는 `api/navigation` `vi.mock`을 유지하고 범용 리스트/폼은 스텁. 범용 렌더러 테스트는 MSW (`test/renderWithShell.tsx`), 기본 셸 핸들러는 `test/msw.ts`.
- 2026-12-02: `LoginPage.test` 간헐 실패(약 1/10)의 원인은 MSW 처리기가 없는 `GET /api/v1/updateset/current`였다. 이 요청이 실제 네트워크로 나가 로컬에서 떠 있던 서버(localhost:3000)가 401을 돌려줬고, refresh 후에도 401이라 세션 만료 처리 → 로그인 화면으로 바뀌었다. `test/msw.ts`에 기본 처리기를 추가하고, 마지막에 `http.all('*')`로 처리기 없는 요청을 501로 막아 테스트가 외부 서버에 의존하지 않게 함 (단독 30회·전체 5회 통과). 앞서 넣은 `issuedTokens`(발급 토큰 유지)는 실제 JWT 동작과 같아 유지.
- 2026-12-03: 브라우저 탭 제목 앞에 테넌트 키를 붙인다 (M5.3 인수 중 사용자 요청). 지금은 테넌트들이 같은 도메인이라 화면에서 구분이 안 되기 때문. 탭이 좁아도 보이도록 앞에 두고, 테넌트는 기존 `['ui','me']` 쿼리(`/auth/me`의 `tenant`)를 써 요청을 늘리지 않는다.
