# P-09: 리스트 레이아웃, 메뉴/모듈, 내비게이션 (앱 셸)

> 상태: M1.5 셸 완료(데이터는 fixture), M5 남음 · 마일스톤: M1.5(셸, fixture 데이터) / M5(메뉴 관리·데이터 연결·리스트 레이아웃) · 참조: core-schema.md(UI), client/CLAUDE.md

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
| (예약) 스코프·Update Set 선택기 | admin에게만 표시. M5에서 추가 (P-07 캡처가 M2에 생긴 뒤) |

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
| 그 밖의 `/app/*` | 셸 안의 "페이지를 찾을 수 없음" | 동일 |

- 경로 규칙: 한 단계(`/app/home`, `/app/search`)는 셸 고정 페이지, 두 단계 이상은 `/app/{table}/…`. 따라서 테이블 이름과 고정 페이지가 겹치지 않는다. `list`·`new`는 예약어이고 레코드는 UUID `sysId`로만 연다.
- 빈 값 파라미터(`query=`, `view=`)는 URL에서 생략한다.

- 페이지 이동 시 브라우저 제목을 `{페이지 제목} | VulnOps`로 바꾸고 히스토리에 기록한다.

### 2.4 홈 페이지 결정
우선순위: 사용자 설정 `sys_user_preference(name='vulnops.ui.home_page')` → 시스템 속성 `vulnops.ui.home_page` → 기본값 `/app/home`.
- 값은 `/app/`로 시작하는 내부 경로만 허용. 그 외 값은 무시하고 기본값 사용.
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
| URL | `query`. `/app/`로 시작하면 셸 안에서 이동, `https://`·`http://`면 새 탭(`rel="noopener noreferrer"`). 그 외 스킴(`javascript:` 등)은 렌더링하지 않음 |
| SEPARATOR | 이동 없음 (소제목) |

### 표시 규칙 (서버에서 적용, M5)
- 모듈 표시 = `active` && 애플리케이션 `active` && Role 조건 충족. Role 조건: `override_menu_roles`이면 모듈 roles만, 아니면 애플리케이션 roles와 (비어 있지 않은) 모듈 roles 모두. admin은 모든 Role 조건을 통과.
- 메뉴 표시는 UX일 뿐이다. 대상 데이터 접근은 ACL이 판단한다.
- 표시할 모듈이 하나도 없는 애플리케이션은 숨긴다.

### 즐겨찾기·히스토리 (M5)
| 테이블 | 컬럼 | 비고 |
|---|---|---|
| sys_ui_bookmark | user, title, url, module(reference, 선택), order | 사용자 데이터 (캡처 안 함). 본인 것만 읽기/쓰기 |
| sys_ui_navigator_history | user, title, url, table_name, document_key, visited_on | 사용자 데이터. 사용자당 최신 100개 유지 |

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
- `url`·`target`은 서버가 link_type 규칙으로 계산한다. 클라이언트도 같은 규칙으로 `url`을 다시 검증하고(`/app/` 또는 http/https만), 아니면 렌더링하지 않는다.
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
- [ ] 메뉴·모듈 레코드를 관리 화면(범용 리스트/폼)에서 만들면 새로고침 후 내비게이터에 반영된다.
- [ ] Role 조건(§3)에 맞지 않는 사용자에게 메뉴가 보이지 않는다 (서버 응답에서 제외).
- [ ] 메뉴 레코드 변경이 현재 Update Set에 캡처되고 앱 패키지로 Export된다.
- [ ] 즐겨찾기·히스토리·고정 상태가 새로고침·재로그인 후에도 유지되고, 다른 사용자의 것은 보이지 않는다.

## 7. 리스트 레이아웃 (M5 착수 시 작성)
- `sys_ui_list`(테이블·뷰별 컬럼), 개인 리스트 설정, 리스트 필터 빌더(Encoded Query), 페이지 크기, 정렬.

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
