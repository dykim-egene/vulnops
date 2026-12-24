# P-15: 포털 + 요청 양식 + 고객별 브랜딩

> 상태: §A 브랜딩 APPROVED (2026-12-21) · 1단계 서버·2단계 로그인 화면·3단계 관리 화면 DONE · §B 포털·§C 요청 양식 APPROVED (2026-12-23) · 1단계 서버·2단계 포털 화면·3단계 관리 화면·4단계 x_vuln 1.6.0 DONE · 마일스톤: M9 · 참조: ADR-009(로그인 전 공개 API), ADR-008·P-04 §11(고객 주소), P-19(다국어), P-20(UI 페이지), P-07, P-11(첨부, M8.1)
> 명칭: 테이블·API 이름은 현재 규칙대로 두고 서비스나우 고유 명칭 대체는 M12(ADR-007)에서 한다. Record Producer는 "요청 양식"(ADR-007).

---

## §A 고객별 브랜딩

### A.1 목적
- 고객마다 로그인 화면(이후 포털)의 모양을 바꾼다: 제목, 강조색, 배경, 안내 문구(언어별), 배치.
- **정해진 항목만 바꾼다.** 비밀번호를 입력하는 화면이므로 자유 HTML·CSS·스크립트·외부 주소를 넣지 않는다(P-20 §11, ADR-009). 자유 구성이 필요하면 UI 페이지(P-20)를 쓴다.
- 브랜딩도 레코드라 Update Set으로 DEV → PROD에 옮긴다.
- 로고·배경 이미지 업로드는 첨부파일(P-11 §C, M8.1)이 생긴 뒤 추가한다(ROADMAP 2026-12-08 결정). 그 전에는 로고 자리에 제목 글자를 쓴다.

### A.2 데이터 모델
#### sys_branding (메타데이터: update_synch=true, 스코프 보유, global)
| 필드 | 타입 | 설명 |
|---|---|---|
| name | string(40) | 고유. 여러 건을 저장해 두고 바꿔 쓸 수 있다 (Q1) |
| active | boolean | 테넌트에 활성은 하나만. 한 건을 켜면 같은 쓰기에서 나머지를 끈다(함께 Update Set에 캡처). 모두 꺼져 있으면 플랫폼 기본 모양 |
| title | translated_field(80) | 로그인 화면 제목과 브라우저 탭 제목. 비어 있으면 고객 이름(테넌트 키) |
| message | translated_text(1000) | 로그인 폼 위·옆의 안내 문구. **일반 텍스트**, 줄바꿈만 유지. 링크·HTML 없음 |
| accent_color | string(7) | `#RRGGBB`. 버튼·강조선. 흰 글자와 대비 4.5:1 미만이면 저장 거부 |
| background | choice | `plain`(기본, 플랫폼 배경색) / `color`(단색) / `gradient`(강조색→배경색 두 색 그라데이션) |
| background_color | string(7) | `#RRGGBB`. `color`·`gradient`에서 사용 |
| layout | choice | `center`(기본, 가운데 카드) / `split_left`(왼쪽 안내 패널 + 오른쪽 폼) / `split_right`(반대) |
| footer | translated_field(200) | 화면 아래 한 줄 문구(저작권·연락처 등). 일반 텍스트 |

- 언어별 문구는 P-19의 번역 테이블(`sys_translated`·`sys_translated_text`)에 둔다. 원문은 테넌트 기본 언어(`vulnops.sys.default_language`)
- 저장 검사(`BrandingWriteHook`): 색 형식·대비, 길이, 제어 문자 제거. 실패는 다른 테이블과 같은 400 `VALIDATION_FAILED` + 필드(`errors[].field`)
- 제품명(Plinth)은 기본값에도 넣지 않는다(CLAUDE.md §1, 고객 데이터)

### A.3 적용 범위
| 화면 | 적용 |
|---|---|
| 로그인 화면 | 모든 항목 |
| 로그인 후 앱 셸 | 강조색, 상단 바 제목, 브라우저 탭 제목만 (Q3). 같은 공개 API를 사용자 언어로 호출. 그 밖의 셸 모양은 그대로 |
| 알림 메일 | 범위 밖 (P-12 §범위 밖 "고객별 메일 디자인") |
| 포털 | §B에서 정한다 |

- 오류 화면(주소 확인, 연결 실패)은 브랜딩 없이 플랫폼 기본 모양이다. 브랜딩 API도 실패했을 수 있기 때문이다
- 브랜딩 API가 실패하거나 느리면(1초) 기본 모양으로 로그인 폼을 보여 준다. 로그인을 막지 않는다

### A.4 API
| Method | Path | 인증 | 설명 |
|---|---|---|---|
| GET | /api/v1/public/branding?lang={code} | 없음 | 고객 주소의 활성 브랜딩. 없으면 같은 형식의 기본값 |

- 응답: `{ result: { title, message, footer, accent_color, background, background_color, layout } }`. 문구는 `lang`(활성 언어가 아니면 테넌트 기본 언어)으로 바꾼 값
- ADR-009 결정 2의 예외 범위 안이다
  - 테넌트는 고객 주소로 정한다. 환경 도메인이 없으면 항상 기본값(로컬 개발의 테넌트 입력 화면)
  - `active`인 `sys_branding` 한 건과 그 번역만 읽는다. 쓰기·스크립트 실행 없음
  - **없는 테넌트, 중지된 테넌트, 브랜딩이 없거나 꺼진 테넌트의 응답이 같다**(기본값, 200)
  - 속도 제한은 공개 페이지와 같은 IP별 분당 120회(429)를 함께 쓴다. 테넌트·언어별로 캐시하고 바뀌면 커밋 후 비운다. 응답은 `Cache-Control: no-store`
- OAuth 연계 토큰의 허용 경로에 넣지 않는다(P-10 §5.4)
- 편집은 Table API로 한다

### A.5 권한
- `sys_branding` 읽기·쓰기: `admin` (Q4, `security_admin` 불필요). 변경은 `sys_audit`에 남는다
- 일반 사용자는 Table API로 읽지 못한다. 화면은 §A.4 API로만 받는다
- Update Set Preview는 브랜딩 변경을 경고 없이 일반 변경으로 보여 준다(내용이 정해진 항목뿐이므로)

### A.6 화면
- 로그인 화면(`LoginPage`): 사이트 테넌트 조회와 함께 브랜딩을 받아 적용. 언어를 바꾸면 그 언어로 다시 받는다. 강조색은 화면 루트의 CSS 변수(`--color-accent` 등)로만 넣는다(인라인 스타일 문자열 조립 금지)
- 관리 화면: System UI > 브랜딩. 범용 폼 + 확장 패널(`BrandingPanel`)
  - 저장하지 않은 수정까지 반영한 **미리보기**(로그인 화면 컴포넌트를 입력 불가 상태로 렌더링), 언어 전환, 대비 경고
  - 목록에서 활성 레코드를 표시하고, 레코드가 없으면 [새 브랜딩]

### A.7 구현 순서
1. (DONE 2026-12-22) 테이블·딕셔너리·번역 필드, 저장 검사, ACL, 공개 API·캐시·속도 제한 (Flyway + baseline-core/security, lang-ko)
2. (DONE 2026-12-22) 로그인 화면·앱 셸(강조색·상단 바 제목) 적용 (RTL + MSW), E2E 1건(고객 주소에서 브랜딩 표시)
3. (DONE 2026-12-22) 관리 화면·미리보기·메뉴, 앱 셸 브라우저 탭 제목 (baseline-system, lang-ko)
4. (M8.1 뒤) 로고·배경 이미지 업로드

### A.8 인수 조건
- [x] 고객 A·B 주소에서 각자의 제목·강조색·배치·안내 문구가 보이고, A의 주소로 B의 브랜딩을 받을 수 없다
- [x] 로그인 화면에서 언어를 바꾸면 그 언어의 문구, 번역이 없으면 기본 언어 원문
- [x] 없는 테넌트·중지된 테넌트·브랜딩 없음·꺼짐의 응답이 같다. 환경 도메인이 없으면 기본값
- [x] 브랜딩 API 실패·지연 시에도 로그인할 수 있다
- [x] `<script>`·HTML·`javascript:`를 넣은 문구는 글자로만 보이고, 잘못된 색·대비 부족은 400
- [x] admin이 아닌 사용자는 Table API로 `sys_branding`을 읽거나 쓸 수 없다
- [x] 속도 제한 초과는 429
- [ ] 브랜딩과 번역을 Update Set으로 옮기면 대상 테넌트 로그인 화면에 같은 모양이 나온다 (API 응답은 1단계에서 확인)
- [x] 미리보기가 저장 전 값을 반영한다

### A.9 범위 밖
- 자유 HTML·CSS·스크립트, 외부 이미지·폰트·링크
- 로고·배경 이미지 (M8.1 뒤, A.7-4)
- 알림 메일 디자인, 비밀번호 재설정·SSO 버튼
- 다크 모드·글꼴 선택

### A.10 승인 때 정한 것 (2026-12-21)
| # | 질문 | 결정 |
|---|---|---|
| Q1 | 테넌트에 브랜딩 레코드를 여러 개 둘 수 있나 | 여러 건 저장, 활성은 하나 |
| Q2 | P-15 spec 범위 | §A 브랜딩만 승인·구현. 포털(§B)·요청 양식(§C)은 M9.2 지식관리 전에 작성 |
| Q3 | 로그인 후 앱 셸에도 강조색·제목을 쓰나 | 강조색과 상단 바 제목만 적용 |
| Q4 | 편집 권한 | `admin` |

### A.11 결정 로그
- 2026-12-21: §A 초안. ROADMAP M9 항목(로고·배경·강조색·제목·언어별 안내 문구·배치 선택, 자유 HTML·스크립트 없음, 로고 업로드는 M8.1 뒤)을 따름
- 2026-12-21: §A 승인 (사용자). Q1~Q4 제안대로. 활성 하나 규칙은 한 건을 켜면 나머지를 끄는 방식으로 정함
- 2026-12-22: 1단계 구현 (baseline-core 1.41.0 / baseline-security 1.26.0 / lang-ko 1.41.0, `V202701011000__branding.sql`, `BrandingWriteHook`·`PublicBrandingService`·`PublicRateLimit`, `BrandingTests`)
  - 저장 검사 오류는 별도 코드(`INVALID_BRANDING`) 대신 다른 테이블과 같은 `VALIDATION_FAILED`를 쓴다. 화면이 같은 방식으로 필드 오류를 표시한다
  - 공개 페이지와 함께 쓰는 속도 제한 키를 `public:{IP}`로 바꿨다 (`PublicRateLimit`)
  - 결과 캐시는 브랜딩·번역 테이블·언어·시스템 속성(기본 언어)이 바뀐 커밋 후 비운다. 활성이 아닌 언어나 형식이 틀린 `lang`은 기본 언어로 바꿔 캐시가 늘지 않게 한다
  - 강조색·배경색은 소문자로 저장한다. 문구의 HTML은 저장할 때 바꾸지 않고 화면에서 글자로만 그린다
- 2026-12-22: 2단계 구현 (`api/branding.ts`, `app/branding/useBranding.ts`, `LoginLayout`, `LoginPage`, `AppShell`·`TopBar`, `e2e/branding.spec.ts`). 사용자 결정으로 A.3의 앱 셸 적용을 2단계에 포함
  - 1초 제한은 요청을 중단하는 방식(`AbortController`)으로 하고, 실패와 같이 기본 모양을 쓴다. 브랜딩은 처음 한 번만 기다리고 언어를 바꿀 때는 이전 모양을 유지한 채 다시 받는다(입력값·포커스 유지)
  - 색은 화면에서도 `#rrggbb` 형식만 CSS 변수(`--color-accent`, `--brand-bg`)로 넣는다. 배경·배치는 CSS 클래스가 그 변수로 그린다
  - 앱 셸 강조색은 팝업에도 적용되도록 문서 루트(`<html>`)에 넣고, 약한 강조색은 `[data-branded]` 규칙이 `color-mix`로 만든다
  - 제목: 로그인 화면은 브랜딩 제목 → 고객 이름 → 기본 이름 순. 앱 셸 상단 바는 브랜딩 제목이 있을 때만 바꾼다(공개 API가 기본값과 "제목만 빈 활성 브랜딩"을 구분하지 않으므로)
  - 앱 셸 브라우저 탭 제목은 새 문구 키(`lang-ko` 버전 올림)가 필요해, 어차피 `lang-ko`를 올리는 3단계로 옮긴다
- 2026-12-22: 3단계 구현 (baseline-system 1.36.0 / lang-ko 1.42.0, `BrandingPanel`, `usePage` 탭 제목)
  - 메뉴는 "시스템 설정"이라는 애플리케이션이 없어 UI 페이지와 같은 System UI 아래 "Branding" 모듈로 둔다 (사용자 승인)
  - 미리보기는 폼 확장 패널이라 저장한 레코드에서만 보인다. 새 레코드는 한 번 저장한 뒤 미리보기한다 (사용자 승인, 범용 폼의 패널 규칙은 바꾸지 않음)
  - 미리보기 언어는 활성 언어에서 고르고 저장된 번역을 쓴다. 원문을 고친 항목은 그 원문의 번역이 아직 없으므로 고친 원문을 보인다
  - 대비 경고는 서버 저장 검사와 같은 식·같은 반올림(소수 첫째 자리 내림)으로 계산한다
  - 앱 셸 탭 제목: 브랜딩 제목이 있으면 `[{tenant}] {title} | {브랜딩 제목}`
- 2026-12-23: §B 포털·§C 요청 양식 초안. 위젯 디자이너 없이 고정 구성 + 바로가기, 제출은 제출자의 create ACL로 레코드 엔진을 거친다(권한 상승 없음)
- 2026-12-23: §B·§C 승인 (사용자). Q-B1~B4·Q-C1~C5 제안대로
- 2026-12-23: §B·§C 1단계 구현 (baseline-core 1.42.0 / baseline-security 1.27.0 / lang-ko 1.43.0, `V202701021000__portal.sql`, `platform/portal/`, `PortalTests`)
  - 제출 스크립트는 외부 호출을 막는다(데이터 가져오기 스크립트와 같음). 제출 요청 안에서 트랜잭션을 길게 잡지 않기 위해서다. 외부 연계는 after BR·워크플로우에서 한다
  - 스크립트가 끝난 뒤 요청자 필드를 다시 제출자로 넣는다. 내 요청을 요청자 필드로 찾으므로 스크립트가 바꿀 수 없게 했다
  - 선택지 label 번역은 §C.7의 `sys_translated` 키 대신, 레이아웃 JSON 안의 문구와 같이 영어 원문을 키로 하는 스코프 문구(`sys_ui_message`, P-19 §12.2)를 쓴다. JSON 안의 값이라 레코드 필드 번역 테이블에 넣을 자리가 없다
  - `state_field`의 기본값 `state`는 대상 테이블에 그 필드가 없어도 저장할 수 있다(상태 표시 없음). 다른 이름은 대상 테이블의 필드여야 한다. `closed_states` 값은 Encoded Query에 넣으므로 글자·숫자·공백·`_ - .`만 허용한다
  - 한 대상 테이블에 양식이 여럿이면 어느 양식으로 냈는지 알 수 없으므로 내 요청의 제목 열에 테이블 이름을 보인다. 양식이 하나면 양식 제목
  - 대상 테이블 설정이 저장 뒤 깨진 양식(테이블·필드 삭제)은 제출할 때 409 `FORM_UNAVAILABLE`로 알린다
  - 한 건 보기는 범용 폼 번들(`portal` 뷰 → `default`)에서 클라이언트 스크립트·UI Policy·관련 목록을 빼고 권한을 읽기 전용으로 바꿔 준다. `portal` 뷰 레코드(`sys_ui_view`)는 `default` 뷰가 있는 baseline-system에 넣어야 하므로 3단계에서 추가한다. 그 전에는 `default` 뷰로 보인다
  - 데이터 가져오기와 함께 쓰는 업무 테이블·편집 가능 필드 판정을 `dictionary/BusinessTables`로 옮겼다
- 2026-12-23: §B·§C 2단계 구현 (`client/src/platform/portal/`, `api/portal.ts`, 홈 페이지 규칙 `shared/url.ts`, `AppShell`·`TopBar`, lang-ko 1.44.0, `e2e/portal.spec.ts`)
  - 질문은 화면에서 만든 폼 번들로 바꿔 범용 폼 섹션(`FormSections`)·필드 컴포넌트·화면 검사(`validate`)를 그대로 쓴다. 도움말은 필드 아래 안내 문구, `label` 질문은 일반 텍스트 요소
  - 참조 질문의 자동완성에 대상 테이블의 표시 필드가 필요해 정의 API 질문에 `reference_display`를, 참조 기본값(예: 제출자)을 이름으로 보이도록 `default_display`(제출자 read ACL로 읽음)를 더했다
  - 참조 질문의 후보는 앱 셸과 같은 자동완성(Table API)으로 찾는다. 요청자가 대상 테이블을 읽을 수 없으면 후보가 나오지 않으므로, 앱은 필요하면 대상 테이블의 read ACL을 둔다
  - 포털에서는 참조 값을 앱 셸 폼으로 여는 링크를 보이지 않는다 (`ReferenceOpenLinks`)
  - Role이 없는 사용자를 포털로 보내는 것은 `/app/**`만이다. UI 페이지(`/p/{id}`)는 포털 바로가기로 연결되므로 그대로 연다
  - 홈 페이지·즐겨찾기·메뉴 URL의 내부 경로 규칙(`UserDataWriteHook.isAppPath`, `shared/url.ts`)에 `/portal`, `/portal/…`, `/portal?…`를 더했다
  - 한 건 보기는 진행 표시줄만 보인다(작업 버튼 없음, `WorkflowProgressOnly`). 앱 셸 사용자 메뉴에 [포털] 링크
- 2026-12-23: §B·§C 3단계 구현 (baseline-system 1.37.0 / lang-ko 1.45.0, `RequestFormPanel`, 미리보기 API)
  - System UI 메뉴에 구분선 "Portal" 아래 요청 양식·요청 분류·포털 바로가기 모듈. 네 테이블의 목록·폼 레이아웃(요청 양식 폼에 질문 관련 목록, 분류 폼에 요청 양식 관련 목록), `portal` 뷰 레코드
  - 미리보기는 admin 전용 API `GET /api/v1/portal/forms/preview/{sys_id}?lang=`로 받는다. 포털 정의 API는 사용자 언어·활성·보이는 양식만 주므로, 미리보기는 비활성·Role 조건과 상관없이 고른 언어로 준다. admin이 아니면 404
  - 질문은 관련 목록에서 따로 저장되므로 패널에 [새로 고침]을 둔다. 미리보기 입력 요소 id는 관리 폼 필드와 겹치지 않게 질문 이름 앞에 접두어를 붙인다
- 2026-12-24: §B·§C 4단계 구현 (x_vuln 1.6.0, A-01 결정 로그). 플랫폼 코드 변경 없이 메타데이터만으로 만들었다
  - 요청자가 자산 같은 참조 대상을 읽을 수 없으면 필수 참조 필드를 채울 수 없다. x_vuln은 asset 필수를 BR로 옮겨 포털 신고의 열린 건만 비워 두게 했다. 다른 앱도 요청자용 필수 필드를 같은 방식으로 정한다
  - 요청자 필드·상태 필드의 read 규칙에는 조건을 둘 수 없다. 내 요청 조회가 두 필드를 쿼리 조건에 쓰고, 쿼리 필드는 조건 없는 read 규칙이 있어야 하기 때문이다(그렇지 않으면 그 테이블을 건너뛴다). 행은 record read 규칙의 조건으로 거른다. 필드 규칙이 `T.*`보다 구체적이므로 Role 없이 두어 기존 Role 사용자의 읽기도 유지한다 (P-05 §3.1)

---

## §B 포털

> 상태: APPROVED (2026-12-23, §B.10·§C.10 제안대로)

### B.1 목적
- **Role이 없는 일반 사용자**(요청자)가 쓰는 단순한 화면이다. 앱 셸(목록·폼·메뉴)을 몰라도 요청을 내고, 낸 요청의 진행 상태를 본다.
- 이후 지식 문서 열람(A-07, M9.2), 서비스 요청 카탈로그(A-06, M15), 통합검색(P-21, M9.5)이 같은 포털에 붙는다. §B는 그 틀과 첫 두 기능(요청 양식·내 요청)만 만든다.
- **모양은 정해진 구성만 쓴다.** 위젯을 조립하는 화면 디자이너(서비스나우 Service Portal의 페이지·위젯)는 만들지 않는다. 자유 구성이 필요하면 UI 페이지(P-20)를 만들어 포털 바로가기로 연결한다.
- 포털도 단일 데이터 경로를 따른다: 화면은 §B.5의 포털 API로만 데이터를 받고, 그 API는 레코드 엔진(ACL 포함)을 거친다.

### B.2 URL과 화면
| 경로 | 화면 |
|---|---|
| `/portal` | 포털 홈: 배너(브랜딩 제목·안내 문구) → 바로가기 → 요청 양식 분류 → 내 요청(최근 5건) |
| `/portal/forms?category={id}` | 분류별 요청 양식 목록 |
| `/portal/forms/{form_id}` | 요청 양식 작성·제출 (§C) |
| `/portal/requests` | 내 요청 전체 (페이징, 진행 중/완료 필터) |
| `/portal/requests/{table}/{sys_id}` | 내 요청 한 건 읽기 전용 보기 (§B.4) |

- 포털은 앱 셸과 다른 **별도 레이아웃**이다: 상단 바(제목·언어·사용자 메뉴), 본문, 아래 한 줄(footer). 왼쪽 메뉴·탭·즐겨찾기 없음
- 로그인하지 않았으면 `/login?next=/portal…`로 보낸다. **공개(비로그인) 포털은 없다** (ADR-009: 로그인 전에는 쓰기 금지)
- 앱 셸로 가는 링크는 Role이 있는 사용자에게만 보인다(UX일 뿐이고 권한은 서버가 판단). 앱 셸 사용자 메뉴에는 [포털] 링크를 둔다
- 브라우저 탭 제목: `{화면 제목} | {브랜딩 제목 또는 고객 이름}`

### B.3 로그인 후 첫 화면
- 홈 페이지 결정(P-09 §2.4)에 Role 조건을 하나 더한다: **유효 Role이 하나도 없는 사용자**는 사용자 설정·시스템 속성과 상관없이 `/portal`로 간다 (Q-B1)
- Role이 없는 사용자가 `/app/**`를 열면 `/portal`로 보낸다. 서버 권한은 지금과 같아서 이것은 화면 이동일 뿐이다
- `next` 파라미터가 있으면 그대로 따른다(알림 메일 링크 등). 단, 위 규칙으로 `/app/**`는 `/portal`로 바뀐다
- 홈 페이지 설정에 `/portal`로 시작하는 경로도 허용한다 (Role이 있는 사용자가 포털을 홈으로 고를 수 있게)

### B.4 내 요청
- "내 요청"은 **요청 양식으로 만든 레코드 중 내가 요청자인 것**이다. 요청 양식(§C)의 `target_table`과 `requester_field`로 찾는다
  - 활성 요청 양식들의 (target_table, requester_field) 쌍마다 `requester_field=현재 사용자`로 레코드 엔진에서 조회해 합친다. ACL이 그대로 적용되어 읽을 수 없는 레코드는 나오지 않는다
  - 같은 쌍은 한 번만 조회한다. 최대 20개 테이블, 정렬은 `sys_created_on` 내림차순
  - 화면 열: 번호(테이블의 표시 필드), 요청 양식 제목, 상태, 만든 날, 마지막 변경일
- **상태 표시**: 요청 양식의 `state_field`(기본 `state`)를 표시 값으로 보여 준다. 진행 중/완료 구분은 `closed_states`(쉼표 구분 값)로 한다
- **한 건 보기**: 대상 테이블의 `portal` 뷰 폼(P-08 `sys_ui_form`, view=`portal`)을 읽기 전용으로 그린다. 없으면 `default` 뷰. field read ACL이 그대로 적용된다
  - 클라이언트 스크립트·UI Policy는 실행하지 않는다(읽기 전용이므로). 진행 표시줄(P-13)이 있으면 보여 준다
  - 댓글·작업노트(Journal)와 첨부는 P-11 §B·§C(M8.1, M14 뒤) 이후에 붙인다
  - 요청 취소·수정은 범위 밖(§B.9). 필요하면 앱이 Scripted REST·UI 페이지로 만든다

### B.5 API
| Method | Path | 설명 |
|---|---|---|
| GET | /api/v1/portal/home | 홈 구성: 바로가기, 분류(요청 양식 수 포함), 내 요청 최근 5건 |
| GET | /api/v1/portal/forms?category= | 볼 수 있는 요청 양식 목록 (§C.5) |
| GET | /api/v1/portal/forms/{id} | 요청 양식 정의(질문·선택지·기본값), 사용자 언어 |
| POST | /api/v1/portal/forms/{id}/submit | 제출 → 레코드 생성 (§C.6) |
| GET | /api/v1/portal/requests?state=open\|closed&offset=&limit= | 내 요청 |
| GET | /api/v1/portal/requests/{table}/{sys_id} | 한 건 보기용 폼 레이아웃 + 값. 내 요청이 아니면 404 |

- 모두 로그인 필요(테넌트 토큰). OAuth 연계 토큰의 허용 경로에 넣지 않는다(P-10 §5.4) — 연계는 Table API를 쓴다
- 문구는 사용자 언어로 바꿔서 준다 (P-19)
- 한 건 보기는 "내 요청인지"(요청자 필드 = 나)를 먼저 확인하고, 그다음 레코드 엔진의 read ACL을 적용한다. 둘 다 통과해야 한다. 다른 사람의 요청을 이 API로 볼 수 없게 하려는 것이고 권한을 넓히지는 않는다

### B.6 데이터 모델
#### sys_portal_link (메타데이터: update_synch=true, 스코프 보유) — 홈 바로가기
| 필드 | 타입 | 설명 |
|---|---|---|
| title | translated_field(80) | 표시 이름 |
| description | translated_field(200) | 한 줄 설명 |
| url | string(500) | `/portal/…`, `/p/{page_id}`(UI 페이지)만. 외부 주소·`javascript:` 저장 거부 |
| roles | string(1000) | 쉼표 구분 Role 이름. 비어 있으면 로그인한 모든 사용자. 표시 여부만 정한다(대상 화면의 권한은 그 화면이 따로 판단) |
| order | integer | 정렬 |
| active | boolean | |

- 포털 설정 레코드(서비스나우 `sp_portal` 같은)는 두지 않는다. 테넌트에 포털은 하나이고 모양은 브랜딩(§A)을 쓴다 (Q-B2)

### B.7 브랜딩 적용 (§A.3의 "포털" 행)
| 항목 | 포털 |
|---|---|
| 제목 | 상단 바·배너 제목·탭 제목 |
| 강조색 | 버튼·링크·강조선 (앱 셸과 같은 CSS 변수) |
| 배경 | 홈 배너 배경(`plain`/`color`/`gradient`) |
| 안내 문구 | 홈 배너 본문 |
| 배치(layout) | 쓰지 않는다 (로그인 화면 전용) |
| footer | 포털 아래 한 줄 |

- 로그인 후이므로 같은 공개 API(§A.4)를 사용자 언어로 호출한다. 실패하면 기본 모양

### B.8 권한
- 포털 API는 로그인한 사용자 누구나 부를 수 있다. 그 안에서 읽고 쓰는 것은 모두 레코드 엔진의 ACL을 따른다
- `sys_portal_link`·요청 양식 테이블(§C.2) 편집: `admin`. 읽기는 Table API로 열지 않고 포털 API가 필요한 필드만 전달한다 (UI 페이지·브랜딩과 같은 방식)
- 대상 테이블의 ACL(요청자가 자기 요청을 읽는 규칙 등)은 **앱이 정한다**. 예: `x_vuln_…` read, condition `opened_by=javascript:gs.getUserID()`, Role 없음

### B.9 범위 밖
- 위젯·페이지 디자이너, 포털 여러 개, 포털별 주소
- 비로그인 포털·익명 요청
- 요청 취소·수정·재요청, 댓글·작업노트·첨부 (M8.1 뒤)
- 포털 검색 (P-21, M9.5), 지식 문서 (A-07, M9.2에서 홈 구역 추가), 카탈로그 주문·장바구니 (A-06, M15)
- 결재함의 포털 화면 (결재는 지금 앱 셸의 결재함을 쓴다)

### B.10 승인 때 정한 것 (2026-12-23, 제안대로)
| # | 질문 | 제안 |
|---|---|---|
| Q-B1 | Role 없는 사용자를 항상 포털로 보낼까 | 예. 사용자 설정·시스템 속성보다 앞선다. Role이 생기면 지금처럼 홈 페이지 규칙 |
| Q-B2 | 포털 설정 레코드를 둘까 | 두지 않는다. 테넌트에 하나, 모양은 브랜딩, 홈 구성은 고정 순서 + 바로가기 레코드 |
| Q-B3 | 내 요청을 무엇으로 찾을까 | 요청 양식의 `target_table`·`requester_field`로 조회(별도 "제출 기록" 테이블 없음). §C.10 Q-C3과 함께 결정 |
| Q-B4 | 한 건 보기 폼 | `portal` 뷰가 있으면 그것, 없으면 `default` 뷰, 읽기 전용 |

---

## §C 요청 양식 (Record Producer)

> 상태: APPROVED (2026-12-23)

### C.1 목적
- 일반 사용자가 질문에 답하면 **앱 테이블에 레코드를 만드는** 양식이다. 예: "취약점 신고" 양식 → `x_vuln_vulnerability` 레코드, 이후 "장애 신고"(A-03) → incident.
- 양식은 메타데이터 레코드다: 질문, 질문 → 필드 연결, 제출 스크립트. 앱 패키지·Update Set으로 옮긴다.
- 카탈로그 주문(수량·가격·장바구니·요청 항목·이행)은 A-06(M15)이다. §C는 "레코드 하나 만들기"만 한다.

### C.2 데이터 모델
#### sys_request_category (메타데이터: update_synch=true, 스코프 보유)
| 필드 | 타입 | 설명 |
|---|---|---|
| title | translated_field(80) | |
| description | translated_field(200) | |
| icon | choice | 정해진 아이콘 이름 목록 중 하나 (자유 이미지 없음, 업로드는 M8.1 뒤) |
| order | integer | |
| active | boolean | |

#### sys_request_form (메타데이터: update_synch=true, 스코프 보유)
| 필드 | 타입 | 설명 |
|---|---|---|
| form_id | string(40) | 고유, `^[a-z][a-z0-9_]{0,39}$`. 주소에 쓴다 |
| title | translated_field(80) | |
| description | translated_text(2000) | 양식 위 설명. 일반 텍스트 |
| category | reference(sys_request_category) | 비어 있으면 "기타" |
| target_table | string(80) | 만들 레코드의 테이블. 앱 테이블만(코어 `sys_` 테이블 저장 거부) |
| requester_field | string(80) | 제출자 sys_id를 넣을 reference(sys_user) 필드. 필수 (§B.4) |
| state_field | string(80) | 내 요청 상태 표시 필드. 기본 `state` |
| closed_states | string(200) | 완료로 볼 상태 값(쉼표 구분) |
| roles | string(1000) | 쉼표 구분 Role. 비어 있으면 로그인한 모든 사용자가 본다 |
| script | script | 제출 스크립트(선택). §C.6 |
| success_message | translated_field(200) | 제출 후 문구. 비어 있으면 "요청이 접수되었습니다 ({번호})" |
| order | integer | |
| active | boolean | |

#### sys_request_question (메타데이터: update_synch=true, 스코프 보유)
| 필드 | 타입 | 설명 |
|---|---|---|
| form | reference(sys_request_form) | |
| name | string(40) | 양식 안에서 고유, `^[a-z][a-z0-9_]{0,39}$`. 스크립트에서 `answers.{name}` |
| label | translated_field(200) | |
| help | translated_field(500) | 질문 아래 도움말 |
| type | choice | `string`·`text`·`integer`·`boolean`·`choice`·`date`·`date_time`·`reference`·`email`·`label`(안내 문구, 값 없음) |
| mandatory | boolean | |
| default_value | string(1000) | `javascript:gs.getUserID()` 토큰만 동적 값으로 허용 |
| choices | json | `type=choice`: `[{value, label}]`, label은 번역 대상 (§C.7) |
| reference_table | string(80) | `type=reference`. 고르는 목록은 사용자의 read ACL을 따른다 |
| max_length | integer | `string`·`text` (기본 255·4000) |
| field | string(80) | 값을 넣을 대상 테이블 필드(선택). 비어 있으면 스크립트에서만 쓴다 |
| order | integer | |
| active | boolean | |

- 테이블·필드 이름은 문자열로 저장하고 저장 검사가 딕셔너리로 확인한다(딕셔너리에 테이블·필드 이름 타입이 없음)
- 저장 검사(`RequestFormWriteHook`): `target_table`·`requester_field`·`state_field`·`field`가 딕셔너리에 있는지, 질문 타입과 필드 타입이 맞는지(예: `reference` 질문 → 같은 테이블의 reference 필드), 같은 `field`에 질문 두 개 금지, 스크립트 구문 검사(P-06)
- 질문별 표시 조건(UI Policy 같은)은 범위 밖(§C.9)

### C.3 화면 — 작성
- `/portal/forms/{form_id}`: 제목·설명 → 질문을 `order`대로 → [제출]
- 질문 입력은 범용 폼의 필드 컴포넌트를 다시 쓴다(같은 타입 → 같은 입력). 필수·길이·형식 검사는 화면에서 먼저 하고 서버가 다시 한다
- 제출 성공: 성공 문구와 [요청 보기](§B.4 한 건 보기)·[홈으로]. 실패: 질문별 오류 표시(`errors[].field` = 질문 `name`)
- 작성 중 이탈 경고(저장 안 함). 임시 저장은 범위 밖

### C.4 화면 — 관리
- System UI > 포털 아래 모듈: 요청 양식, 요청 분류, 포털 바로가기 (baseline-system)
- 요청 양식 폼: 범용 폼 + 질문 관련 목록 + 확장 패널 **미리보기**(저장된 질문으로 포털 작성 화면을 입력 불가 상태로 렌더링, 언어 전환). 브랜딩 미리보기와 같이 저장한 레코드에서만 보인다

### C.5 보이는 양식
- `active=true`이고, `roles`가 비었거나 사용자가 그중 하나라도 가진 양식만 목록·정의·제출 API에 나온다. 아니면 404 (있는지 드러내지 않음)
- 이것은 **양식을 보여 줄지**만 정한다. 레코드를 만들 수 있는지는 §C.6의 대상 테이블 ACL이 정한다 (Q-C1)

### C.6 제출
`POST /api/v1/portal/forms/{id}/submit` 본문 `{ answers: { 이름: 값 } }`

1. 양식이 보이는지 확인 (§C.5)
2. 답 검사: 모르는 이름 거부, 필수·타입·길이·선택지 값·reference 대상(사용자가 읽을 수 있는 레코드인지) 확인. 실패는 400 `VALIDATION_FAILED` + `errors[].field`
3. 새 레코드 값 만들기: `field`가 있는 질문의 답을 그 필드에, `requester_field` = 제출자
4. 제출 스크립트 실행(있으면): 샌드박스, **실행 사용자 = 제출자**, 쓸 수 있는 것은 `current`(만들 레코드, 아직 저장 전)·`answers`(읽기 전용)·`form`(form_id·title). `current.setAbortAction(true)` + `gs.addErrorMessage`로 거부 가능 → before BR과 같은 409 `RECORD_ABORTED`(메시지 표시)
   - 스크립트 안에서 다른 테이블 조회·저장도 제출자의 ACL로 한다(P-06과 같음, 권한 상승 없음)
5. 레코드 엔진으로 insert: **제출자의 create ACL** → Business Rule(before) → 저장 → 감사 → BR(after)·워크플로우 트리거. 거부면 403(양식은 보였지만 만들 권한 없음)
6. 응답: `{ result: { table, sys_id, number, message } }`

- 3~5는 한 트랜잭션이다. 스크립트·BR·ACL 중 하나라도 실패하면 아무것도 저장하지 않는다
- 필드에 연결하지 않은 답은 따로 저장하지 않는다 (Q-C3). 남기려면 스크립트로 설명 필드 등에 넣는다
- 같은 요청이 두 번 가지 않게 화면은 제출 중 버튼을 막는다. 서버 중복 방지 키는 범위 밖
- 제출은 업무 데이터 생성이므로 Update Set에 캡처하지 않는다

### C.7 다국어
- 양식 제목·설명·질문 라벨·도움말·성공 문구·분류는 번역 필드(P-19). 선택지 label은 `sys_translated`에 `sys_request_question.choices.{value}` 키로 둔다
- 정의 API는 사용자 언어로 바꾼 값을 준다. 오류 문구는 문구 키(lang-ko)

### C.8 구현 순서 (§B와 함께)
1. (DONE 2026-12-23) 테이블·딕셔너리·저장 검사·ACL (Flyway + baseline-core/security, lang-ko), 포털 API 중 양식 목록·정의·제출, 내 요청 조회 (서버 테스트)
2. (DONE 2026-12-23) 포털 레이아웃·홈·양식 작성·내 요청·한 건 보기, 홈 페이지 규칙(§B.3), 브랜딩 적용 (RTL + MSW), E2E 1건(Role 없는 사용자: 로그인 → 포털 → 제출 → 내 요청에 보임)
3. (DONE 2026-12-23) 관리 화면: 메뉴·요청 양식 미리보기·바로가기 (baseline-system, lang-ko)
4. (DONE 2026-12-24) x_vuln 1.6.0: "취약점 신고" 요청 양식 + 요청자 create·read ACL + `portal` 뷰 (A-01 결정 로그)

### C.9 범위 밖
- 질문 표시 조건·클라이언트 스크립트, 질문 묶음(변수 세트), 여러 줄 표(multi-row)
- 첨부 질문 (M8.1 뒤), 임시 저장, 대리 요청(다른 사람 이름으로 요청)
- 수량·가격·장바구니·요청 항목·이행 워크플로우 (A-06, M15)
- 비로그인 제출

### C.10 승인 때 정한 것 (2026-12-23, 제안대로)
| # | 질문 | 제안 |
|---|---|---|
| Q-C1 | 제출 권한을 무엇으로 판단할까 | **대상 테이블의 create ACL(제출자 권한)**. 양식의 `roles`는 보이기만 정한다. 서비스나우는 양식이 레코드를 만들어 주지만, 여기서는 "권한 상승 API 금지"(security.md)와 단일 데이터 경로를 지키기 위해 앱이 요청자용 create ACL을 직접 둔다 |
| Q-C2 | 제출 스크립트에 무엇을 열까 | `current`·`answers`·`form`만. 실행 사용자는 제출자 |
| Q-C3 | 필드에 연결하지 않은 답을 저장할까 | 저장하지 않는다(서비스나우의 질문 답 테이블 없음). 필요하면 스크립트로 필드에 넣는다. 나중에 필요하면 답 테이블을 추가(expand) |
| Q-C4 | x_vuln 예시 양식을 이번 범위에 넣을까 | 넣는다(4단계). 실제 앱으로 ACL·뷰 설계를 확인하기 위해 |
| Q-C5 | 테이블 이름 | `sys_request_category`·`sys_request_form`·`sys_request_question`·`sys_portal_link`. 서비스나우 이름(`sc_cat_item_producer`·`item_option_new`·`sp_*`)과 겹치지 않는다 |
