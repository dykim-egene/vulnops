# P-20: UI 페이지 (자유 구성 페이지)

> 상태: DONE (2026-12-17, 승인 2026-12-08) · 마일스톤: M9 · 참조: ADR-009(페이지 격리·비로그인 접근), ADR-002, ADR-003, ADR-008, P-04 §11(고객 주소), P-05(ACL), P-06(`/ajax`), P-07, P-08 §8, P-09, P-19
> 명칭: 테이블·API 이름은 현재 규칙대로 두고 서비스나우 고유 명칭 대체는 M12(ADR-007)에서 한다.

## 1. 목적
- 관리자가 HTML·CSS·스크립트로 페이지를 만들고, `/p/{페이지 ID}`로 연다. 페이지도 레코드라 테넌트마다 다르고 Update Set·앱 패키지로 옮긴다.
- 페이지마다 **로그인 필요**와 **공개(로그인 없이 열람)**를 구분하고, 로그인 필요 페이지는 ACL로 볼 수 있는 사람을 정한다.
- 서비스나우 UI Page에 해당한다. Jelly 같은 서버 템플릿은 쓰지 않는다(ADR-002). 화면은 브라우저의 격리된 프레임이 그리고, 데이터는 Script Include를 호출해 얻는다.

## 2. 데이터 모델
### sys_ui_page (메타데이터: update_synch=true, 스코프 보유)
| 컬럼 | 타입 | 설명 |
|---|---|---|
| page_id | string(80) | URL에 쓰는 ID. 필수, 테넌트 안에서 unique, 만든 뒤 변경 불가 |
| title | string(100) | 브라우저 제목. 필수, 번역 대상 |
| access | choice | `authenticated`(로그인 필요, 기본값) / `public`(공개) |
| show_shell | boolean | 상단바·내비게이터 안에 표시. 기본 true. 공개 페이지는 항상 셸 없이 표시 |
| html | script | 본문 HTML |
| css | script | 스타일 |
| script | script | 페이지 스크립트 (§5) |
| messages | string(4000) | `getMessage`로 쓸 문구 키, 한 줄에 하나 (P-19의 Client Script와 같음) |
| active | boolean | 기본 true. false면 없는 페이지로 처리 |
| description | string(1000) | |

- `page_id` 형식: `^[a-z][a-z0-9_-]{1,79}$`. 앱 스코프의 페이지는 `{스코프}_`로 시작해야 하고 global 페이지는 `x_`로 시작할 수 없다 (앱끼리 ID가 겹치지 않게)
- `html`·`css`·`script`는 각각 최대 256KB. `script`는 저장할 때 구문을 검사한다(422 + 줄/열)
- `html`은 딕셔너리 `html` 타입을 쓰지 않는다. 그 타입은 저장할 때 태그를 정리한다. 여기서는 정리 대신 격리(§5)로 막는다
- 딕셔너리 속성에 `language=html|css|javascript`를 추가해 편집기 언어를 고른다 (P-08 §4 허용 키 확장)

## 3. URL과 표시
- `/p/{page_id}?이름=값` 하나로 로그인 필요·공개 페이지를 모두 연다. 쿼리 값은 스크립트의 `page.params`로 전달한다
- 흐름
  1. 세션을 복구한다(refresh 쿠키)
  2. 세션이 있으면 §7의 로그인용 API, 없으면 공개용 API로 페이지를 받는다
  3. 세션이 없고 공개 페이지가 아니면 `/login?next=/p/{page_id}…`로 보낸다. 없는 페이지도 같게 처리해 ID가 있는지 드러나지 않게 한다
  4. 세션이 있는데 없는 페이지이거나 권한이 없으면 "페이지를 찾을 수 없음"
- 브라우저 제목은 `title`을 쓰고 히스토리·즐겨찾기에 기록한다 (P-09)
- 메뉴 모듈의 URL 링크, 즐겨찾기, 홈 페이지 설정(P-09 §2.4)에 `/app/`뿐 아니라 `/p/`로 시작하는 경로도 허용한다

## 4. 접근 권한
### 4.1 로그인 필요 페이지
- ACL 종류 `ui_page`, operation `read`를 추가한다. 이름은 `{page_id}` → `*` 순으로 찾고 판정은 P-05 §3과 같다. Role과 script를 쓸 수 있고 condition은 쓰지 않는다(저장 시 400)
- **기본은 거부다.** baseline에 `ui_page` `*` read = `admin`을 둔다
- **페이지를 만들면 그 페이지의 ACL을 자동으로 만든다**: 이름 `{page_id}`, read, Role `admin`
  - 같은 트랜잭션에서 만들고 같은 Update Set에 캡처한다
  - `*` 기본값과 같은 권한이라 권한이 넓어지지 않는다. 그래서 만든 사람이 `security_admin`을 활성화하지 않아도 된다
  - 같은 이름의 ACL이 이미 있거나 패키지·Update Set으로 설치하는 중이면 만들지 않는다. 패키지에 ACL이 없으면 `*`(admin)가 적용된다
  - 페이지를 지우면 그 이름의 `ui_page` ACL도 함께 지운다. 같은 ID로 다시 만들었을 때 이전 권한이 살아나지 않게 한다
- 권한 변경은 ACL 레코드에서 한다 (`security_admin` 활성화 필요, P-05와 같음)

  | 원하는 범위 | ACL 설정 |
  |---|---|
  | admin만 | 자동 생성된 그대로 |
  | 특정 Role·그룹 | Role 추가 (그룹은 그룹에 준 Role로) |
  | 로그인한 모든 사용자 | Role을 모두 제거 |
  | 그 밖의 조건 | script |
- 거부 응답은 404다 (P-05의 단건 read와 같음)

### 4.2 공개 페이지
- `access=public`이면 ACL을 보지 않고 누구나 볼 수 있다. 로그인한 사용자가 열어도 같다
- `access` 필드는 `security_admin`을 활성화해야 바꿀 수 있다(field ACL). 일반 admin은 로그인 필요 페이지만 만들 수 있다
- 공개로 바꿔도 ACL은 남는다. 다시 로그인 필요로 바꾸면 그대로 적용된다
- Update Set Preview는 새로 공개되는 페이지를 경고로 표시한다
- 고객 주소(P-04 §11)로만 열 수 있다. 로그인 전에는 주소 말고 테넌트를 알 방법이 없다. 로컬에서는 `VULNOPS_BASE_DOMAIN=localhost`로 시험한다

### 4.3 편집 권한
- `sys_ui_page` 읽기·쓰기: `admin`, `script_admin`. 페이지를 보는 사람에게 이 테이블의 ACL을 열지 않는다(§7 API가 내용을 전달)
- 변경은 `sys_audit`에 남는다

## 5. 실행과 격리 (ADR-009)
- 페이지는 **권한 없는 프레임**(`<iframe sandbox="allow-scripts">`, `allow-same-origin` 없음)에서 실행한다. 프레임은 출처가 달라 토큰·쿠키·부모 화면·다른 페이지에 접근할 수 없다
- 프레임에는 고정 파일(`pageFrame.html`)을 열고, 부모 화면이 API로 받은 내용을 전용 `MessagePort`로 넘긴다. 프레임은 토큰을 받지 않는다
- 프레임 응답의 CSP: `sandbox allow-scripts; default-src 'none'; script-src 'sha256-(시작 스크립트)' 'unsafe-eval'; style-src 'unsafe-inline'; img-src data:; font-src data:; connect-src 'none'; form-action 'none'; base-uri 'none'; frame-ancestors 'self'`
  - `pageFrame.html` 안의 시작 스크립트만 해시로 허용하고, 페이지 스크립트는 그 스크립트가 전역 범위에서 eval로 실행한다. `'unsafe-inline'`은 쓰지 않는다: 중첩 `srcdoc` 프레임이 CSP를 물려받아 지운 WebRTC를 되살린다(1단계 PoC)
  - 그래서 `html`에 넣은 `<script>`, `onclick` 같은 이벤트 속성, `javascript:` 링크는 실행되지 않는다. 동작은 `script`에서 `addEventListener`로 붙인다
  - 남는 위험: `<link rel="preconnect">`·`dns-prefetch`의 DNS 조회는 막을 수 없다(ADR-009 결과)
  - 이 파일만 `X-Frame-Options: DENY`에서 제외한다. 플랫폼 화면의 CSP는 바꾸지 않는다(`script-src 'self'` 유지)
  - 부모의 `frame-src 'self'`로 프레임이 외부 주소로 이동하며 데이터를 내보내는 것을 막는다
- 스크립트에서 쓰는 것: 프레임 안의 DOM 전체와 아래 `page` API. 외부 스크립트·CDN·이미지 주소는 쓸 수 없다(이미지는 `data:`, 첨부파일 연결은 §11)

| page API | 설명 |
|---|---|
| `page.params` | URL 쿼리 값 (이름 → 문자열) |
| `page.getUser()` | `{ sys_id, user_name, name }`. 공개 페이지는 항상 null |
| `page.hasRole(role)` | 화면 표시용. 권한 판단은 서버 |
| `page.getMessage(key, [args])` | 사용자 언어 문구 |
| `page.callInclude(apiName, method, [params])` | `Promise`. P-06 `/ajax`를 사용자 권한으로 호출. 동시 4건·분당 60건. 공개 페이지에서는 쓸 수 없다 |
| `page.navigate(path)` | `/app/`, `/p/`로 시작하는 내부 경로로 이동 |

- 부모는 프레임의 메시지를 허용 목록·타입·길이로 검사하고 나머지는 버린다 (P-08 §8.2와 같음)
- 링크: 내부 경로는 `navigate`로 처리하고, `http(s)` 링크는 부모가 주소를 보여 주고 확인받은 뒤 새 탭으로 연다
- 높이는 내용에 맞춰 부모가 조절한다. 플랫폼의 색은 CSS 변수로 전달한다
- 스크립트 오류는 콘솔에 남기고 admin·script_admin에게만 화면 경고를 보인다

## 6. 서비스나우 UI Page와 다른 점
| 서비스나우 | 여기 |
|---|---|
| Jelly XML을 서버에서 해석 | HTML 그대로, 서버 템플릿 없음 |
| 페이지 안에서 서버 값을 바로 출력 | `callInclude`로 Script Include를 호출해 그림 |
| Processing script (폼 제출 처리) | `callInclude`로 처리 |
| `{이름}.do` | `/p/{page_id}` |

## 7. API
| Method | Path | 인증 | 설명 |
|---|---|---|---|
| GET | /api/v1/ui/page/{page_id} | 세션 | 로그인 필요 페이지(ACL 통과)와 공개 페이지. 없음·비활성·거부는 404 `PAGE_NOT_FOUND` |
| GET | /api/v1/public/page/{page_id} | 없음 | 공개 페이지만. 그 밖은 모두 같은 404 |

- 응답: `{ result: { page_id, title, access, show_shell, html, css, script, messages } }`. `messages`는 사용자 언어로 바꾼 문구이고, 공개용은 테넌트 기본 언어를 쓴다
- 공개용 API
  - 테넌트는 고객 주소로 정한다. **데이터 테넌트를 JWT로만 정하는 규칙의 예외**이며 범위는 ADR-009가 정한다. 환경 도메인이 없으면 항상 404
  - `active`·`public`인 페이지 한 건과 그 문구만 읽는다. 쓰기와 스크립트 실행은 없다
  - 없는 테넌트, 중지된 테넌트, 없는 페이지, 로그인 필요 페이지의 응답은 같다
  - IP별 분당 120회 제한(429). 페이지는 테넌트별로 캐시하고 바뀌면 커밋 후 비운다. 응답은 `Cache-Control: no-store`
- OAuth 연계 토큰은 두 API를 쓸 수 없다 (허용 경로 목록에 넣지 않음, P-10 §5.4)
- 편집은 Table API로 한다

## 8. 관리 화면
- 시스템 UI > UI 페이지: 범용 리스트·폼. `html`·`css`·`script`는 Monaco, `page` API 자동완성 정의(`page.d.ts`) 추가
- 폼 확장 패널(`UiPagePanel`, 저장한 레코드에만): 이 페이지의 ACL과 Role, 페이지 주소 복사, [열기], [미리보기](저장하지 않은 수정까지 같은 격리 프레임에서 실행). 미리보기는 눌렀을 때만 실행한다. 멈추는 스크립트를 저장했어도 편집 화면은 열려야 한다

## 9. 구현 순서
1. (DONE 2026-12-16) 격리 PoC: 프레임·CSP와 ADR-009 확인 항목 (Playwright). 실패하면 여기서 멈추고 방식을 다시 정한다
2. (DONE 2026-12-16) 테이블, 저장 검사, `ui_page` ACL과 자동 생성, 로그인용 API
3. (DONE 2026-12-17) `/p/{page_id}` 화면과 `page` API, 관리 화면
4. (DONE 2026-12-17) 공개 페이지: 공개용 API, 비로그인 흐름, Preview 경고

## 10. 인수 조건
권한
- [x] 페이지를 만들면 `ui_page` ACL(read, admin)이 함께 생기고 같은 Update Set에 캡처된다
- [x] 기본 상태에서 admin은 보고 일반 사용자는 404. Role을 추가하면 그 Role 사용자만, Role을 모두 빼면 로그인한 모든 사용자가 본다
- [x] 페이지 삭제 후 같은 ID로 다시 만들면 admin만 볼 수 있다
- [x] 페이지를 볼 수 있는 일반 사용자도 Table API로 `sys_ui_page`를 읽지 못한다
- [x] `security_admin`을 활성화하지 않은 admin은 `access`를 바꾸거나 공개 페이지를 만들 수 없다(403)

로그인 구분
- [x] 공개 페이지는 세션 없이 열린다. 로그인 필요 페이지는 로그인 화면으로 가고, 로그인하면 원래 페이지(쿼리 포함)로 돌아온다
- [x] 세션 없이 요청했을 때 없는 페이지·비활성 페이지·로그인 필요 페이지·없는 테넌트의 응답이 같다
- [x] 고객 A의 주소로 고객 B의 공개 페이지를 볼 수 없다. 환경 도메인이 없으면 공개용 API는 404
- [x] 공개용 API 속도 제한 초과는 429

격리 (Playwright)
- [x] 페이지 스크립트가 토큰, 쿠키, `localStorage`, 부모 DOM에 접근할 수 없다
- [x] `fetch`, XHR, WebSocket, WebRTC, 외부 이미지·스크립트, 폼 제출, 프레임 이동으로 외부에 데이터를 보낼 수 없다 (예외: DNS 조회, ADR-009)
- [x] 허용 목록 밖 메시지와 잘못된 경로의 `navigate`는 무시된다
- [x] 공개 페이지의 `callInclude`는 실패하고, 로그인 필요 페이지의 호출은 사용자 권한과 execute ACL을 따른다
- [x] 플랫폼 화면의 CSP가 바뀌지 않았고 `pageFrame.html`을 직접 열어도 격리된다

이관
- [x] 페이지와 ACL을 Update Set·앱 패키지로 옮기면 대상 테넌트에서 같은 권한으로 열린다. 새로 공개되는 페이지는 Preview에서 경고한다

## 11. 범위 밖
- 로그인 화면을 이 페이지로 바꾸기. 로그인 화면의 고객별 구성은 브랜딩(M9, P-15)에서 정해진 항목만 바꾼다. 비밀번호를 입력하는 화면에 고객 스크립트를 넣지 않는다
- 공개 페이지의 서버 호출과 데이터 제출 (§12 Q1)
- 첨부파일 이미지, 외부 도메인 리소스 허용 목록, 페이지끼리 조각 공유, 화면 배치 편집기(드래그)
- 서버 템플릿(Jelly, Thymeleaf 등)

## 12. 승인 때 정한 것 (2026-12-08)
| # | 질문 | 결정 |
|---|---|---|
| Q1 | 공개 페이지에서 서버 호출(문의 접수, 상태 조회 등)이 필요한가 | 1차에서는 제외. 로그인하지 않은 사람이 서버 스크립트를 실행하므로 전용 사용자·남용 방지 설계가 따로 필요하다 |
| Q2 | 새 페이지의 기본 열람 범위 | admin만. 만든 뒤 ACL로 연다 |
| Q3 | 공개 전환 권한 | `security_admin` 활성화 필요 |
| Q4 | 주소 | `/p/{page_id}` |

## 13. 결정 로그
- 2026-12-08: 초안. 사용자 요구: 자유 구성 페이지, ID로 여는 주소, 기본 ACL, 로그인 필요/공개 구분, 접근 권한 설정
- 2026-12-08: spec 승인 (사용자). §12 네 항목을 초안대로 확정: 공개 페이지의 서버 호출 제외, 새 페이지는 admin만, 공개 전환은 `security_admin`, 주소 `/p/{page_id}`
- 2026-12-16: 1단계 격리 PoC 완료 (`client/e2e/pageFrameSandbox.spec.ts`). 처음 정한 CSP(`script-src 'self' 'unsafe-inline'`)는 중첩 `srcdoc`·`javascript:` 프레임의 WebRTC로 외부 연결이 되어, 시작 스크립트 해시 + `'unsafe-eval'`로 바꿨다 (사용자 승인). `html` 안의 인라인 스크립트와 이벤트 속성은 쓸 수 없게 된다
- 2026-12-16: `preconnect`·`dns-prefetch`의 DNS 조회는 CSP로 막을 수 없어 남는 위험으로 받아들인다 (사용자 승인, ADR-009)
- 2026-12-16: 2단계 구현 (baseline-core 1.37.0 / baseline-security 1.24.0 / lang-ko 1.35.0, `V202612291000__ui_page.sql`, `UiPageWriteHook`·`UiPageService`)
  - `html`·`css`는 `script` 타입이지만 `language` 속성으로 구문 검사에서 뺀다 (저장, Update Set Preview 모두)
  - "설치하는 중"은 Update Set 캡처를 끈 쓰기(`CaptureMode.NONE`)로 구분한다. 이때는 ACL을 자동으로 만들지 않는다
  - 페이지 삭제는 설치 중에도 같은 이름의 `ui_page` ACL과 Role 연결을 지운다. 대상 환경에서 따로 만든 ACL도 지우며, 삭제를 Back out하면 Update Set에 든 ACL만 돌아온다
  - `ui_page` ACL은 operation이 read가 아니어도 400이다
  - 공개 페이지의 API 응답은 저장값과 관계없이 `show_shell=false`다
  - 이관의 나머지 조건(새로 공개되는 페이지의 Preview 경고)은 4단계
- 2026-12-17: 3단계 구현 (baseline-core 1.38.0 / baseline-system 1.32.0 / lang-ko 1.36.0, 마이그레이션 없음, `client/src/platform/page`, `client/e2e/uiPage.spec.ts`)
  - ACL은 관련 목록이 아니라 확장 패널에 표시한다. 관련 목록은 참조 필드가 필요한데 ACL은 페이지를 이름으로만 가리킨다
  - 상단바·내비게이터는 페이지 내용을 받은 뒤 정하고 그동안 이전 상태를 유지한다. 셸 상태(즐겨찾기·히스토리)는 숨겨도 유지된다
  - 페이지는 열 때마다 새로 읽는다. 열려 있는 동안에는 다시 읽지 않는다
  - 프레임이 다른 문서로 바뀌면(두 번째 load) 프레임을 닫고 안내한다
  - `callInclude` 제한은 Client Script와 같은 코드(`script/includeCalls.ts`)를 쓰고, 탭 전체에서 하나로 센다. 페이지가 자신을 다시 열어 초기화할 수 없다
  - 높이는 최대 20,000px. 부모가 높이를 바꾼 직후 또 커지는 것은 `vh` 단위 때문이므로 무시한다
  - 프레임에 `allow-forms`가 없어 `<form>`의 submit 이벤트가 일어나지 않는다. 버튼의 click을 쓴다 (`page.d.ts`에 안내)
  - 미리보기에서 `navigate`는 이동하지 않고 경로만 보여 준다. 문구는 저장된 페이지의 것을 쓴다
  - 기존 결함 수정: Monaco에 스크립트 API 정의가 적용되지 않아 모든 스크립트 편집기의 자동완성이 본문 단어만 제안했다. TypeScript 모듈이 직접 내보내는 설정을 쓰도록 바꿨다
- 2026-12-17: 4단계 구현 (lang-ko 1.37.0, 마이그레이션 없음, `PublicPageController`·`PublicPageService`·`PublicPageCache`, `PublicPageView.tsx`)
  - 속도 제한의 IP는 `remoteAddr`다. 프록시(nginx) 뒤에서는 모든 방문자가 120회를 함께 쓴다. 신뢰 프록시 처리는 로그인 제한과 함께 M10에서 한다 (사용자 승인)
  - 캐시에는 페이지 원본만 두고 문구는 요청마다 번역 서비스(자체 캐시)에서 얻는다. 읽는 동안 커밋이 있었으면 캐시에 두지 않아 비공개로 바꾼 페이지가 남지 않는다. 테넌트마다 50건까지
  - 비로그인 화면은 공개용 API가 404일 때만 로그인으로 보낸다. 429와 서버 오류는 안내와 [다시 시도]를 보인다
  - Preview 경고 `PAGE_BECOMES_PUBLIC`(accept·skip): 대상에서 공개·활성이 아니던 페이지가 공개·활성이 될 때. 이미 공개인 페이지의 내용 변경은 알리지 않는다
  - 전체 컨테이너(`VULNOPS_BASE_DOMAIN=localhost`)에서 만들기·미리보기·로그인 복귀·`callInclude`·공개 전환·비로그인 열람·429를 확인했다
