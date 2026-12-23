# Frontend (client/) 규칙
<!-- client/ 하위 파일을 읽을 때만 로드. -->

## 디렉터리 구조
```
src/
├── app/            # 라우터, Provider, 셸(상단바: 스코프·Update Set 선택기, 메뉴)
├── api/            # axios 인스턴스, Table API 클라이언트, 플랫폼 API 타입
├── platform/
│   ├── list/       # 범용 리스트 렌더러 (sys_ui_list + Encoded Query 필터 빌더)
│   ├── form/       # 범용 폼 렌더러 (form JSON + UI Policy + Client Script)
│   ├── script/     # Client Script Worker 샌드박스, form API 브리지
│   ├── designer/   # 폼 디자이너
│   ├── workflow/   # 워크플로우 목록·설계 화면·모의 실행 (P-13)
│   ├── sla/        # 업무 폼의 SLA 영역, 목록의 SLA 표시, 업무 시간 입력, 기한 미리 보기, 휴일 달력 관리 (P-16)
│   ├── page/       # UI 페이지(`/p/{page_id}`) 화면, 격리 프레임 생성과 메시지 검사 (P-20)
│   ├── portal/     # 포털(`/portal/**`, 앱 셸 밖 레이아웃): 홈·요청 양식 작성·내 요청·한 건 보기, 질문 → 폼 번들 변환 (P-15 §B·§C)
│   ├── importset/  # 데이터 가져오기(`/app/data-import`), 가져오기 이력 결과 패널, 매핑 편집 패널 (P-14)
│   ├── fields/     # 딕셔너리 타입별 필드 컴포넌트 (string, reference, choice, journal, script ...)
│   └── admin/      # 딕셔너리, ACL, 스크립트, Update Set, REST Explorer 관리 화면
└── shared/         # 공통 UI, hooks, utils
```
- 앱(`x_*`) 전용 화면 컴포넌트를 만들지 않는다. 모든 업무 화면은 `/app/{table}/list?query=&view=`, `/app/{table}/{sysId}`, `/app/{table}/new` 같은 범용 라우트로 렌더링한다 (규칙: P-09 §2.3). 특수 위젯이 필요하면 플랫폼 필드/컴포넌트로 추가한다.
- 화면 URL에 ServiceNow 고유 이름(`/now/`, `.do`, `_list`, `sysparm_*`)을 쓰지 않는다.

## 코딩 규칙
- TypeScript strict, `any` 금지.
- 서버 상태는 TanStack Query. 쿼리 키: `['table', table, query, fields]`, `['record', table, sysId]`.
- 필드 렌더링은 딕셔너리 타입 → 컴포넌트 레지스트리로 결정. 테이블명으로 분기하는 코드 금지.
- Client Script는 반드시 `platform/script`의 Worker에서만 실행. 메인 스레드에서 `eval`/`new Function` 금지. UI 페이지(P-20) 스크립트만 격리 프레임에서 실행한다 (ADR-009).
- Access Token은 메모리에만 저장. localStorage/sessionStorage 금지.
- html 필드·사용자 입력 렌더링은 DOMPurify로 sanitize. `dangerouslySetInnerHTML`은 sanitize 유틸 내부에서만.
- 문구는 i18n 키. 영어 원문은 `shared/i18n/en.ts`, 한국어는 서버 패키지 `lang-ko`에 함께 추가한다 (누락은 `langKo.test.ts`가 검사). `t()`는 렌더링·이벤트 시점에 부르고 모듈 상수로 두지 않는다. 개발자용 콘솔 문구는 영어.
- 날짜·시간은 `shared/format/datetime.ts`로만 표시·해석하고 설정은 `useDateSettings()`로 받는다 (P-19 §4.1, lint로 검사).

## 테스트
- 렌더러는 딕셔너리/폼 JSON 픽스처로 테스트 (특정 앱 테이블에 의존하지 않게).
- API 모킹은 MSW.
