# 개발 로드맵

> 원칙: **DB 스키마와 기본 레코드부터.** 각 마일스톤은 이전 마일스톤 위에서만 동작한다.
> **진행 순서는 아래 표의 순서다.** 번호 순서가 아니다: M8.2 → M8.3 → M8.3a → M8.4 → M8.5 → M9 → M9.2 → M9.5 → M12 → M13 → M14 → M8.1 → M15 → M10 → M11 (2026-12-08 변경).
> 마일스톤 완료 조건: 해당 spec의 인수 조건 테스트 통과 + `docker compose up`으로 동작 확인.

| 마일스톤 | 범위 | spec | 완료 기준 |
|---|---|---|---|
| **M0 스캐폴딩 (로컬)** | 로컬 환경(`local-dev-setup.md`), Git 저장소·main 보호·PR 템플릿, server/client 골격, `docker/*.Dockerfile`, Testcontainers 샘플 테스트, `ci.yml`, `release.yml`(빌드→GHCR push, 태그 재태깅) | ADR-005 | 로컬에서 하이브리드·전체 컨테이너 방식 모두 health OK, PR CI 녹색, main 머지 시 GHCR에 `sha-…` 이미지 생성 |
| **M1 코어 스키마 + 기본 레코드** | Flyway로 `sys_` 물리 테이블 생성, 테넌트 스키마 프로비저닝, Package Loader, baseline 패키지(코어 테이블의 자기 기술 딕셔너리, 기본 Role, admin 사용자, 시스템 속성, 번호 규칙) | P-01 | 새 테넌트 생성 시 스키마+기본 레코드가 자동 구성되고, `sys_db_object`/`sys_dictionary`가 코어 테이블 자신을 설명함 |
| **M1.5 앱 셸(메인 화면)** | 상단 고정바(로고·즐겨찾기·히스토리·전역 검색·사용자 메뉴), 좌측 내비게이터(필터·고정/숨김 오버레이·전체/즐겨찾기/히스토리 탭), 메인 콘텐츠 영역(홈 페이지 설정에 따른 로딩), i18n `t()`. 메뉴 데이터는 M2 전까지 client fixture | P-09(§셸) | `npm run dev`로 셸 동작, 셸 테스트·lint·typecheck 통과. 메뉴 데이터 공급을 `api/navigation.ts`만 바꿔 Table API로 전환 가능한 구조 |
| **M2 데이터 경로** | 로그인(JWT), 레코드 엔진, Encoded Query, Table API, 딕셔너리 기반 런타임 DDL, 테이블 상속, **Update Set 캡처(쓰기 경로에 내장)** | P-02, P-03, P-04(인증), P-07(캡처) | Table API로 사용자 정의 테이블 생성 → 레코드 CRUD 가능, 메타데이터 변경이 Update Set에 쌓임 |
| **M3 보안·로직** | Role/Group, ACL 엔진, 스크립트 엔진(Business Rule, Script Include, System Property), 감사 | P-04, P-05, P-06, P-11(감사) | ACL·BR이 Table API 경로에서 동작, include() 사용 가능 |
| **M4 이관** | Update Set 완료/내보내기/가져오기/Preview/Commit/Back out, 앱 패키지 Export | P-07 | 로컬의 테넌트 A에서 만든 테이블·스크립트를 테넌트 B(또는 별도 로컬 인스턴스)로 이관 성공 |
| **M5 UI 엔진** | 범용 List/Form 렌더러, 메뉴/모듈 관리(셸을 Table API에 연결), 즐겨찾기·히스토리 저장, 폼 디자이너, UI Policy, Client Script, 관리 화면(딕셔너리·ACL·스크립트 편집) | P-08, P-09 | 코드 없이 메타데이터만으로 새 테이블의 리스트/폼 화면 동작 |
| **M6 취약점 앱 v1** | A-01을 `x_vuln` 패키지로 구현 (플랫폼 검증) | A-01 | 패키지 설치만으로 취약점 관리 동작, 부족한 플랫폼 기능 목록화 |
| **M7 연계** | Scripted REST, REST API Explorer(테스트 도구), 연계 사용자/OAuth, Outbound REST, OpenAPI 자동 생성 | P-10 | 외부 시스템이 OAuth로 취약점 CRUD, Explorer에서 테스트 케이스 저장·재실행 |
| **M7.5 다국어** | 기본 언어 영어(`en`) 전환, ServiceNow 방식 번역 테이블(sys_language·sys_ui_message·sys_documentation·sys_choice language·sys_translated·sys_translated_text), `gs.getMessage`·`getMessage`, 언어팩 `lang-ko`, 사용자 언어 선택(로그인·프로필, 즉시 적용), 날짜·시간 형식 기본 설정(모든 화면 공통 포맷터), 기존 한국어 문구·baseline·x_vuln 라벨을 en 원문 + ko 팩으로 이전 | P-19 | 새 테넌트는 영어 UI. 로그인·프로필에서 한국어 선택 시 즉시 한국어 UI·라벨·Choice, 날짜 형식 설정이 모든 화면에 반영 |
| **M7.6 고객 주소** | 환경 도메인 설정, 주소에서 고객 이름을 얻는 로그인 화면, 주소↔테넌트 검사(로그인·refresh·OAuth·API, Explorer 자기 호출 예외 처리), 새 테넌트 키 규칙·예약어. 환경 도메인이 없는 로컬은 지금처럼 테넌트 입력 | ADR-008, P-04 | 고객 주소에서 테넌트 입력 없이 로그인, 주소와 테넌트가 다른 요청은 거부, 데이터 테넌트는 계속 JWT로만 결정 |
| **M8 업무 자동화 (M8.2~M8.5)** | 이벤트·예약 작업·작업 큐, 알림 메일, 결재, 워크플로우(트리거·액션·흐름 설계·게시·시험), SLA. M8.1은 M14 뒤 | P-12, P-23, P-13, P-16, ADR-011 | 화면에서 설계·시험·게시한 워크플로우로 등록 → 접수 → 처리 → 종료 진행, 위험 수용 결재, 기한 초과 알림 |
| **M9 수집·셀프서비스** | Import Set/Transform(스캐너 Import), 포털·요청 카탈로그, 고객별 브랜딩(로그인 화면·포털), UI 페이지(자유 구성 페이지, 로그인 필요/공개 구분·ACL), 시스템 로그·진단 | P-14, P-15, P-17, P-20, ADR-009 | 스캐너 CSV/XML Import → 취약점 생성·중복 병합, 고객 주소마다 다른 로그인 화면, 권한을 설정한 페이지를 `/p/{ID}`로 열람 |
| **M9.2 지식관리** | 지식 문서 작성·검토·게시, 분류, 열람 권한, 포털에서 열람 (첨부는 M14 뒤) | A-07 | 검토·승인을 거쳐 게시한 문서를 권한 있는 사용자가 포털에서 열람 |
| **M9.5 통합검색·개인정보 암호화** | 상단 검색창 → 메인 화면에 테이블별 결과, 테이블별 색인 설정(기본 꺼짐), 개인정보 필드 암호화(화면은 평문, 전체 일치 검색), 감사 이력의 복사본 암호화, 기존 데이터 전환 (첨부 파일명·본문 검색은 M14 뒤) | ADR-010, P-21, P-22 | 색인을 켠 테이블의 레코드가 권한에 맞게 검색되고, DB를 직접 조회하면 개인정보 필드가 암호문으로만 보임 |
| **M12 명명 정리 + 앱 설치 관리** | 서비스나우 고유 명칭 대체(ADR-007 범위대로, expand/contract), 앱 카탈로그·설치·업그레이드·제거(플러그인 방식: 테넌트별 활성화, 의존 앱 자동 설치, 버전 이력), `type=application` 패키지 Import, `packageExport` | ADR-007, P-18 | 관리 화면에서 앱 목록 → 설치 클릭만으로 x_vuln 설치·업그레이드·제거, Import 화면에 JSON을 올리지 않음 |
| **M13 CMDB** | 구성 항목(CI) 클래스 계층·속성, CI 관계(유형·방향), 식별·조정 규칙(중복 CI 병합·출처 우선순위), CI 클래스 관리 화면, 관계 맵 화면, Import Set 연계 적재, 기준 정보 감사 | A-02 | Import로 서버·애플리케이션 CI와 관계가 중복 없이 적재되고, CI 상세에서 상·하위 관계와 영향 범위를 볼 수 있음 |
| **M14 ITSM 1: Incident·Problem** | 장애(Incident) 접수·분류·할당·해결·종료, 우선순위 = 영향도 × 긴급도, SLA, 주요 장애, 문제(Problem) 등록·근본 원인·알려진 오류, 장애↔문제 연결, CI 연결 | A-03, A-04 | 장애가 CI 기준으로 접수되어 SLA가 측정되고, 반복 장애를 문제로 묶어 알려진 오류로 종료 |
| **M8.1 Journal·첨부** | 작업노트·댓글, 첨부(본문 암호화), 앞 마일스톤에서 미룬 의존 기능(아래 진행 현황) | P-11, ADR-010 | Incident에 작업노트·첨부 등록, 첨부 본문 통합검색 |
| **M15 ITSM 2: Change·Service Request** | 변경(Change) 유형(표준·일반·긴급)·위험 평가·승인(CAB)·일정 충돌·CI 영향 분석, 서비스 요청(카탈로그·요청·요청 항목·작업, 이행 워크플로우) | A-05, A-06 | 포털에서 카탈로그 요청 → 승인 → 이행 작업 완료, 변경이 영향 CI·승인·일정 충돌 검사를 거쳐 구현됨 |
| **M10 AWS INT 환경** | (1) 코드 준비: 신뢰 프록시 처리(클라이언트 IP·프로토콜. 그 전에는 로그인·공개 페이지(P-20) 속도 제한을 프록시 뒤 방문자가 함께 쓴다), 같은 주소 Origin 검사, 고객 주소의 운영자 API 차단 (2) 내부 검증 환경 INT: 비운영 AWS 계정, VPC·보안 그룹, EC2 Rocky Linux(Docker, SSM Agent), RDS for PostgreSQL(생성 시 저장소·백업 암호화, TLS 연결 필수), KMS 마스터 키 관리, DB 계정 제한·접속 감사, IAM Role + GitHub OIDC, Secrets Manager, Route 53·ALB+ACM (3) 묶음 이름을 입력으로 받는 SSM 배포 job, 배포 가이드 8장 작성 | ADR-005, ADR-008 | 프록시 뒤에서 IP·Origin·Host 검사 테스트 통과, main 머지 시 INT에 `sha-…` 자동 배포, 헬스체크 실패 시 자동 롤백, 22번 포트 미개방 |
| **M11 고객 DEV·PROD 릴리스** | (1) 공용 운영 준비: 테넌트 업그레이드 실패 격리, 스크립트 메모리 대책(ADR-003 ISOLATED 재검토), `requiresPlatform` 검사, DB 연결 수 조정, 화면의 환경 표시 (2) DEV-1·PROD-1 묶음(INT와 동일 구성), 고객 배정 대장, 고객 개통 절차 (3) `vX.Y.Z` 태그 → 재태깅 → DEV → 관찰 기간 → 승인 → PROD, 배포 전 RDS 스냅샷·복원 연습, DEV→PROD Update Set 이관 (4) 부하 테스트 | ADR-005, ADR-008, P-07 | 시험 고객이 DEV에서 만든 테이블·스크립트를 PROD로 이관 성공, 태그로 PROD 배포·롤백 성공, 한 묶음에서 고객 20곳·사용자 10,000명(피크 초당 150건) 부하 테스트 통과(응답 시간 목표는 M11 전에 결정) |

## 진행 현황
### M0 스캐폴딩
- [x] server 골격 (Spring Boot 4.1.3, Gradle 9.9.2 wrapper, spotless, SecurityConfig: health/info만 공개·CORS 목록)
- [x] Testcontainers 샘플 테스트 (PG16 연결, health/info, 401, CORS)
- [x] client 골격 (Vite 8 + React 19 + TS strict, TanStack Query, React Router, ESLint, Vitest+RTL)
- [x] `docker/server.Dockerfile`, `docker/client.Dockerfile`, `docker/nginx/`, `.dockerignore`
- [x] 로컬 하이브리드·전체 컨테이너 health OK
- [x] PR 템플릿, Trivy 0.76.2로 갱신
- [x] PR CI 녹색
- [x] main 보호 규칙 적용 (PR 필수·승인 0, CI 4개 필수, strict, 관리자 포함, linear history, force push·삭제 금지, squash 머지만)
- [x] main 머지 후 GHCR `sha-…` 이미지 생성 확인
- 결정: 의존성은 공개 2주 이상 지난 버전으로 고정 (TypeScript는 typescript-eslint 지원 범위인 6.0.x). client 런타임 이미지는 OS 패치를 위해 `apk upgrade` 수행.
- 결정(2026-11-30): 무료 플랜에서 브랜치 보호를 쓰기 위해 저장소를 Public으로 전환. 커밋 작성자 이메일 노출을 막으려고 이력을 noreply 주소로 재작성하고 저장소·GHCR 패키지를 재생성함 (기존 PR·Actions 기록 없음).

### M1 코어 스키마 + 기본 레코드 (P-01)
- [x] platform/tenant Flyway, 테넌트 DB 롤 격리, 프로비저너, Package Loader, baseline 패키지 3개
- [x] P-01 인수 조건 테스트 통과, 빈 DB에서 `docker compose up` → demo 자동 프로비저닝 확인
- [x] PR 머지 후 `v0.1.0` 태그 (사용자 요청 시)

### M1.5 앱 셸 (P-09 §셸)
- [x] P-09 셸 spec 승인 (화면 URL `/app/…`, navigator API는 api-contract 규칙)
- [x] 상단바·내비게이터·메인 영역 구현, 테스트·lint·typecheck·build 통과
- [x] `npm run dev`로 화면 확인 (2026-12-01)
- [x] PR 머지 (#16)

### M2 데이터 경로 (P-02, P-03, P-04 인증, P-07 캡처)
- [x] spec 승인: P-02·P-03·P-04, ADR-006(상속: 테이블별 분리+JOIN) (2026-12-01)
- [x] P-04 인증 (JWT·refresh·로그인 화면) (2026-12-01)
- [x] P-02 딕셔너리·런타임 DDL·상속 (2026-12-01, Package Loader DDL은 5단계)
- [x] P-03 레코드 엔진·Encoded Query·Table API + Update Set 캡처 (2026-12-01, 캡처: `sys_update_version`·`sys_user_preference` 추가, baseline-core 1.2.0)
- [x] Package Loader의 RecordService 전환, 인수 조건 테스트 통과 (2026-12-01, baseline-core만 부트스트랩 경로, 로그인 기록·세션도 RecordService)
- [x] PR 머지 (#17)
- [x] 후속 수정: 테이블 삭제 시 부속 메타데이터 DELETE 캡처 (M2 스모크 테스트에서 발견, `fix/p02-drop-table-capture`)

### M3 보안·로직 (P-04 §8, P-05, P-06, P-11 감사)
- [x] spec 승인: P-04 §8, P-05 (2026-12-01)
- [x] P-04 §8 유효 Role(그룹·상속·포함)·elevate·impersonate, 클라이언트 가장 메뉴·배너 (2026-12-01, 감사 연결은 P-11)
- [x] P-05 ACL 엔진 (record/field/condition, baseline-security 1.1.0) (2026-12-01, script 규칙 평가·목록 후처리는 P-06)
- [x] P-11 §A 감사 (sys_audit 필드 단위·삭제 스냅샷·이력 API·세션 이벤트, baseline-core 1.4.0 / baseline-security 1.2.0) (2026-12-01)
- [x] ADR-003 GraalJS PoC → P-06 승인·구현 (GraalJS Community 25.0.5, BR before/after/query·include·ACL script·/ajax·백그라운드·syslog, baseline-core 1.5.0 / baseline-security 1.3.0) (2026-12-01, async BR은 P-12, 편집기 화면은 M5)
- [X] PR 머지

### M4 이관 (P-07)
- [x] spec 승인: P-07 (2026-12-02, 원격 가져오기는 M7, 상세·Remote 화면은 M5, `packageExport` gradle 태스크는 M6)
- [x] Update Set 완료·Export(배치 포함)·Import·Preview·Commit·Back out, 버전 이력·diff·복원, 앱 패키지 Export (baseline-core 1.6.0, `V202612021000__update_set_transfer.sql`) (2026-12-02)
- [x] 표준 필드 딕셔너리·번호 규칙 sys_id 결정적 생성 (이관 시 같은 레코드로 맞춤)
- [x] 상단바 현재 Update Set 선택기 (2026-12-02)
- [x] 인수 조건 테스트: 테넌트 demo → us_tgt 이관 (2026-12-02)
- [x] `docker compose up`으로 로컬 테넌트 A→B 이관 확인 (2026-12-02, demo → us_local_b: 테이블·필드·BR 엔트리 10건 Import·Preview(문제 0)·Commit, B에서 Table API CRUD·BR 동작. 테넌트 생성용 local 운영자 부트스트랩 추가 — P-04 결정 로그)
- [X] PR 머지

### M5 UI 엔진 (P-08, P-09) — 3단계, 단계마다 PR
- [x] spec 승인: P-08, P-09 §7 (2026-12-02, Q1~Q5 제안대로: Playwright 도입·UI Action 제외·onSubmit 오류 시 저장 차단·`sys_dictionary.attributes` 추가·UI 메타데이터 편집은 admin). 라이브러리 monaco-editor·dompurify·@dnd-kit/core·@playwright/test 승인
- [x] M5.1 범용 렌더러: 폼·리스트 번들 API, Table API `view`(+`fields` dot-walk), 범용 폼/리스트·필터 빌더·필드 위젯, 감사 히스토리 탭, 메뉴·즐겨찾기·히스토리·홈 설정 서버 연결, `sys_dictionary.attributes` (baseline-core 1.7.0 / baseline-security 1.4.0 / baseline-system 1.1.0, `V202612031000__ui_metadata.sql`, dompurify 3.4.18) (2026-12-02)
- [x] M5.2 동적 폼: UI Policy, Client Script Worker 샌드박스(ADR-003 클라이언트 PoC), 전역 UI Script, Monaco 스크립트·JSON 필드 (baseline-core 1.8.0, `V202612041000__ui_policy_client_script.sql`, monaco-editor 0.57.0·@playwright/test 1.65.1, CI e2e job) (2026-12-02)
- [x] M5.3 디자이너·관리: 폼 디자이너, 관리 메뉴·기본 폼 레코드, Update Set 상세·원격·가져오기, 백그라운드 스크립트, 버전 diff·복원, Include 사용처 (baseline-system 1.2.0, @dnd-kit/core 6.3.1·sortable 10.0.0) (2026-12-03)
- [x] 인수 조건: UI만으로 테이블→필드→폼→메뉴 생성 후 Update Set으로 다른 테넌트에 이관해 같은 화면 동작 (2026-12-03 브라우저 시연 확인)
- [x] PR 머지 (#25, #26, #27 — 2026-12-03)

### M6 취약점 앱 v1 (A-01)
- [x] spec 승인: A-01 (2026-12-04, 설치=Update Set Import, 상태=task.state 정수+전용 choice, Dedupe는 중복 차단만, Scripted REST 전이는 M7, application 패키지 Import·`packageExport`는 보류)
- [x] `x_vuln` 1.0.0 패키지(`apps/x_vuln/x_vuln-1.0.0.json`): 테이블 3·Role 3·ACL·Script Include 2·BR 4·폼 2뷰·리스트·UI Policy 2·메뉴 6, 플랫폼 추가: Table API 쿼리 동적 값(`gs.getUserID()`·`gs.nowDateTime()`) (2026-12-04)
- [x] 인수 조건: 새 테넌트에 패키지 Import → Commit만으로 메뉴·리스트·폼·REST·업무 규칙 동작 (`XVulnPackageTests`)
- [x] 부족한 플랫폼 기능 목록화: A-01 §11
- [x] PR 머지 (#28, 2026-12-04)

### M7 연계 (P-10) — 4단계, 단계마다 PR
- [x] spec 승인: P-10 (2026-12-04, OAuth 테넌트=client_id 접두어, 자격증명 AES-GCM+`VULNOPS_MASTER_KEY`, API Key 미지원, stats·batch 이월)
- [x] M7.1 Scripted REST: `sys_ws_definition`·`sys_ws_operation`, 디스패처·rest_endpoint ACL, 관리 화면, x_vuln 1.1.0 전이 API (baseline-core 1.9.0 / baseline-security 1.5.0 / baseline-system 1.3.0, `V202612051000__scripted_rest.sql`) (2026-12-04)
- [x] M7.1a html 리치 텍스트 편집기(Tiptap 3) + 저장 시 서버 sanitize(jsoup) — P-08 §6.5·§6.6 (2026-12-04)
- [x] spec 승인: M7.2 상세 P-10 §5 (2026-12-04, scopes 미도입, 로그=OAuth 요청·토큰 발급만, sys_oauth_client 캡처 안 함, 로그 보존 삭제는 P-12)
- [x] M7.2 OAuth Client Credentials, 호출 로그(`sys_api_log`), Rate limit (baseline-core 1.10.0 / baseline-security 1.6.0 / baseline-system 1.4.0, `V202612061000__oauth_api_log.sql`) (2026-12-04)
- [x] spec 승인: M7.3 상세 P-10 §6 (2026-12-04, 원본 Export API 연계 개방+`update_set_source`, Apache HttpClient 5, credential alias, 빈 allowlist=모두 차단)
- [x] M7.3 Outbound REST, `sys_credential` 암호화(password2), SSRF 차단, 원격 Update Set 가져오기(P-07) (baseline-core 1.11.0 / baseline-security 1.7.0 / baseline-system 1.5.0, `V202612071000__outbound_credential.sql`) (2026-12-04)
- [x] spec 승인: M7.4 상세 P-10 §4 (2026-12-04, 서버 실행기, ws_access는 테이블 플래그만, OpenAPI 자체 생성, 테스트 케이스는 메타데이터·이관)
- [x] M7.4 REST API Explorer·테스트 케이스, OpenAPI 자동 생성, `ws_access`
- [x] 인수 조건: 외부 시스템이 OAuth로 취약점 CRUD(M7.2 OAuthTests), Explorer에서 테스트 케이스 저장·재실행(M7.4 RestExplorerTests)


### M7.5 다국어 (P-19) — 4단계, 단계마다 PR
- [x] spec 승인: P-19 (2026-12-07, 로그인 언어는 화면 내장, 기존 테넌트도 기본 언어 en으로 전환)
- [x] 1 서버 기반: 번역 테이블, 언어 결정, 라벨·Choice·메뉴·폼 문구 번역, 메시지 API, `gs.getMessage`, 사용자 언어 저장 API (2026-12-07)
- [x] 2 화면: `en.ts` 원문 전환, 로그인·프로필 언어 선택(가장 중 포함), Client Script `getMessage`, `lang-ko`(화면 문구), 기본 언어 en (2026-12-07)
- [x] 3-1 서버 문구: 서버 오류 문구 키 전환, `lang-ko` 1.1.0(서버 문구), 키·번역 누락 검사 (2026-12-08)
- [x] 3-2 패키지 번역: baseline·x_vuln 영어 원문, `lang-ko` 1.2.0(라벨·Choice·메뉴), x_vuln 1.2.0, 누락 검사 (2026-12-08)
- [x] 4-1 날짜·시간 형식: 테넌트 형식 설정 화면, 서버·화면 공통 포맷터, 날짜 선택기 (2026-12-08)
- [x] 4-2 번역 관리: 시스템 다국어 메뉴, 번역 팝업 (2026-12-08)
- [x] 인수 조건: P-19 §8 (2026-12-08)

### M7.6 고객 주소 (ADR-008)
- [x] ADR-008 승인 (2026-12-07)
- [x] P-04에 상세(설정, 검사 위치, 오류 응답) 추가·승인 (§11, 2026-12-08)
- [x] 서버: 환경 도메인 설정, 주소↔테넌트 검사, 테넌트 키 규칙·예약어 (2026-12-08)
- [x] 클라이언트: 주소에서 고객 이름을 얻는 로그인 화면 (`lang-ko` 1.5.0) (2026-12-08)

### M8 업무 자동화 — 단계마다 spec 승인 → 구현 → PR
- [x] spec·ADR 승인: P-13 워크플로우, ADR-011 (2026-12-08)
- [x] spec 승인: P-12 §A (2026-12-08)
- [x] M8.2 1단계: 작업 큐, async BR (baseline-core 1.16.0 / baseline-security 1.11.0 / lang-ko 1.6.0, `V202612111000__job_queue.sql`) (2026-12-08)
- [x] M8.2 2단계: 예약 작업, 보존 기간 정리 (baseline-core 1.17.0 / baseline-security 1.12.0 / baseline-system 1.12.0 / lang-ko 1.7.0, `V202612121000__scheduled_job.sql`) (2026-12-08)
- [x] M8.2 3단계: 이벤트, 스크립트 액션, 관리 화면 (baseline-core 1.18.0 / baseline-security 1.13.0 / baseline-system 1.13.0 / lang-ko 1.8.0, `V202612131000__event.sql`) (2026-12-09)
- [x] spec 승인: P-12 §B (2026-12-09)
- [x] M8.3 1단계: 메일 설정, 발송, 발송 로그, 시험 메일 (baseline-core 1.19.0 / baseline-security 1.14.0 / baseline-system 1.14.0 / lang-ko 1.9.0, `V202612141000__email.sql`) (2026-12-09)
- [x] M8.3 2단계: 알림·템플릿·레이아웃, 발송 조건, 수신자, 변수, 이벤트 연결, called 호출 (baseline-core 1.20.0 / baseline-security 1.15.0 / baseline-system 1.15.0 / lang-ko 1.10.0, `V202612151000__notification.sql`) (2026-12-09)
- [x] M8.3 3단계: 변수 선택기, 미리보기, 내 알림 설정 (baseline-core 1.21.0 / baseline-security 1.16.0 / baseline-system 1.16.0 / lang-ko 1.11.0, `V202612161000__notification_preference.sql`) (2026-12-09)
- [x] M8.3a 결재 (P-23)
  - [x] 1단계: 결재 엔진(결재선 진행·규칙·반려·회수·동시 결정·필드 잠금), API, 결과 인터페이스 (baseline-core 1.22.0 / baseline-security 1.17.0 / baseline-system 1.17.0 / lang-ko 1.12.0, `V202612171000__approval.sql`) (2026-12-09)
  - [x] 2단계: 결재함·결재 문서 화면, 업무 폼의 결재 요청 버튼·결재 탭, 기본 알림, 기한 (baseline-core 1.23.0 / baseline-system 1.18.0 / lang-ko 1.14.0, `V202612181000__approval_due.sql`) (2026-12-09)
  - [x] 3단계: 결재선 편집 패널, 위임·대결, 전결, 합의, 일괄 승인 (baseline-core 1.24.0 / baseline-security 1.18.0 / baseline-system 1.19.0 / lang-ko 1.15.0, `V202612191000__approval_delegate.sql`) (2026-12-10)
- [x] M8.4a 워크플로우 엔진: 정의·버전·게시, 레코드·수동·API·스크립트 트리거, 레코드 액션, if, 실행 기록 (baseline-core 1.25.0 / baseline-security 1.19.0 / baseline-system 1.20.0 / lang-ko 1.16.0, `V202612201000__workflow.sql`) (2026-12-10)
- [x] M8.4b 설계 화면, 검사, 게시, 모의 실행 (baseline-system 1.21.0 / lang-ko 1.17.0) (2026-12-10)
- [x] M8.4c 단계, 작업, 결재 연결, 담당자 지정, 진행 표시줄
  - [x] M8.4c-1 엔진 대기·재개, 단계 값·되돌아가기·보호 필드, 작업·결재 스텝, 담당자 지정·할당 규칙, 작업 API, 설계 화면 (baseline-core 1.26.0 / baseline-security 1.20.0 / baseline-system 1.22.0 / lang-ko 1.18.0, `V202612211000__workflow_task.sql`) (2026-12-10)
  - [x] M8.4c-2 업무 폼 진행 표시줄·작업 버튼, 진행 기록 탭, 내 작업 화면, 목록의 현재 단계 컬럼 (baseline-system 1.23.0 / lang-ko 1.19.0) (2026-12-14)
- [x] M8.4d 스크립트·REST·알림·사용자 정의 액션, 나머지 흐름 제어와 트리거, 오류 처리
  - [x] M8.4d-1 기본 액션(스크립트·REST·알림·이벤트·변수·로그·담당자 지정), 오류 처리(재시도·계속·try), 오류 알림 (baseline-core 1.27.0 / baseline-system 1.24.0 / lang-ko 1.20.0) (2026-12-14)
  - [x] M8.4d-2 흐름 제어
    - [x] M8.4d-2a switch·for_each·until·wait (lang-ko 1.21.0) (2026-12-14)
    - [x] M8.4d-2b parallel·하위 워크플로우(subflow) (lang-ko 1.22.0) (2026-12-14)
  - [x] M8.4d-3 예약·이벤트 트리거, 작업 기한, 하위 작업
    - [x] M8.4d-3a 예약·이벤트 트리거 (lang-ko 1.23.0) (2026-12-14)
    - [x] M8.4d-3b 작업 기한, 하위 작업 (baseline-core 1.28.0 / lang-ko 1.24.0) (2026-12-14)
  - [x] M8.4d-4 사용자 정의 액션
    - [x] M8.4d-4a 사용자 정의 액션 서버: 저장·게시·버전 고정·실행·시험·API (baseline-core 1.29.0 / baseline-security 1.21.0 / lang-ko 1.25.0) (2026-12-14)
    - [x] M8.4d-4b 액션 목록·편집 화면, 설계 화면의 액션 스텝 (baseline-system 1.25.0 / lang-ko 1.26.0) (2026-12-14)
- [x] M8.4e 저장한 시험, 실제 실행 시험, 실행 관리
  - [x] M8.4e-1 실행 관리: 실행 목록·상세, 재시도·건너뛰기·취소, 보존 기간 (baseline-system 1.26.0 / lang-ko 1.27.0) (2026-12-15)
  - [x] M8.4e-2 저장한 시험, 실제 실행 시험
    - [x] M8.4e-2a 저장한 시험: 저장·실행·게시 전 실행 (baseline-core 1.30.0 / baseline-security 1.22.0 / lang-ko 1.28.0, `V202612241000__workflow_test.sql`) (2026-12-15)
    - [x] M8.4e-2b 실제 실행 시험: 초안 실제 실행, 메일은 시험하는 사람에게만 (baseline-core 1.31.0 / baseline-system 1.27.0 / lang-ko 1.29.0, `V202612251000__workflow_live_test.sql`) (2026-12-15)
- [x] M8.4f x_vuln 1.3.0 위험 수용 결재 (baseline-core 1.32.0) (2026-12-15)
- [x] M8.5 SLA (P-16), 기한 초과 알림, 워크플로우 SLA 트리거
  - [x] M8.5a 업무 시간표·휴일 달력 테이블과 계산, SLA 정의, 측정 엔진, API (baseline-core 1.33.0 / baseline-security 1.23.0 / lang-ko 1.30.0, `V202612261000__sla.sql`) (2026-12-16)
  - [x] M8.5b-1 업무 폼 표시, 목록 컬럼, SLA 정의·업무 시간표 화면 (baseline-core 1.34.0 / baseline-system 1.28.0 / lang-ko 1.31.0) (2026-12-16)
  - [x] M8.5b-2 휴일 달력 관리 화면, CSV·iCalendar 가져오기, 전년도 복사, 일괄 다시 계산 (baseline-system 1.29.0 / lang-ko 1.32.0) (2026-12-16)
  - [x] M8.5c-1 기준점 알림, 워크플로우 SLA 트리거 (baseline-core 1.35.0 / baseline-system 1.30.0 / lang-ko 1.33.0, `V202612271000__sla_notify.sql`) (2026-12-16)
  - [x] M8.5c-2 결재·작업·대기에 업무 시간표 (baseline-core 1.36.0 / baseline-system 1.31.0 / lang-ko 1.34.0, `V202612281000__approval_calendar.sql`) (2026-12-16)
  - [x] M8.5d x_vuln 1.4.0 기한 초과 알림 (A-01 §4.1) (2026-12-16)

### M8.1 Journal·첨부 — M14 뒤에 진행
- [ ] ADR-010 승인 (데이터 암호화와 검색) — 개인정보 필드 암호화가 먼저 쓰므로 늦어도 M9.5 전
- [ ] Journal·첨부 (P-11 §B·§C): spec 승인 → Journal → 첨부(본문 암호화)
- [ ] 앞에서 미룬 의존 기능: 워크플로우의 작업노트 액션(M8.4), 브랜딩 로고 업로드(M9), 지식 문서 첨부(M9.2), 첨부 파일명·본문 검색과 색인 PoC(M9.5), Incident·Problem의 작업노트·첨부(M14)

### M9 수집·셀프서비스 — 먼저 정한 항목
- [x] spec·ADR 승인: P-20 UI 페이지, ADR-009 (2026-12-08, 공개 페이지의 서버 호출 제외, 새 페이지는 admin만, 공개 전환은 security_admin)
- [x] UI 페이지 (P-20): 격리 PoC → 테이블·ACL → `/p/{ID}` 화면·관리 화면 → 공개 페이지
  - [x] 1단계 격리 PoC: 프레임 파일·CSP, E2E (2026-12-16)
  - [x] 2단계 테이블·저장 검사·`ui_page` ACL·로그인용 API (baseline-core 1.37.0 / baseline-security 1.24.0 / lang-ko 1.35.0, `V202612291000__ui_page.sql`) (2026-12-16)
  - [x] 3단계 `/p/{page_id}` 화면, `page` API, 관리 화면(주소·미리보기·ACL), `/p/` 메뉴·즐겨찾기·홈 (baseline-core 1.38.0 / baseline-system 1.32.0 / lang-ko 1.36.0) (2026-12-17)
  - [x] 4단계 공개 페이지: 공개용 API, 비로그인 흐름, Preview 경고 (lang-ko 1.37.0) (2026-12-17)
- [x] spec 승인: P-14 데이터 가져오기 (2026-12-17)
- [x] 데이터 가져오기 (P-14): 테이블·해석기·업로드 → 변환 엔진·실행 → 화면 → x_vuln 1.5.0
  - [x] 1단계 테이블·해석기(CSV·XML·JSON)·업로드 API·임시 행, 묶음 크기 50행으로 결정 (baseline-core 1.39.0 / baseline-security 1.25.0 / baseline-system 1.33.0 / lang-ko 1.38.0, `V202612301000__import_set.sql`) (2026-12-17)
  - [x] 2단계 변환 엔진·실행·취소·실패한 행 다시 실행·미리 실행·완료 이벤트·레코드 알림 억제·보존 정리 (baseline-core 1.40.0 / baseline-system 1.34.0 / lang-ko 1.39.0, `V202612311000__import_set_state_length.sql`) (2026-12-17)
  - [x] 3단계 화면: 데이터 가져오기, 가져오기 이력 결과 패널, 매핑 편집 (baseline-system 1.35.0 / lang-ko 1.40.0) (2026-12-17)
  - [x] 4단계 x_vuln 1.5.0: Nessus XML·공통 CSV 정의와 변환 맵, `scanner_ref`·`last_seen`, 스캔 결과 가져오기 메뉴. 합성 예시 파일로 확인 (2026-12-21)
- [x] 고객별 브랜딩 spec (P-15 §A 승인 2026-12-21, 포털·요청 양식은 M9.2 전에 작성): 로고·배경·강조색·제목·언어별 안내 문구·배치 선택. 정해진 항목만 바꾸고 자유 HTML·스크립트는 넣지 않는다
- [x] 고객별 브랜딩 구현 (P-15 §A):
  - [x] 1단계 테이블·저장 검사·ACL·공개 API (baseline-core 1.41.0 / baseline-security 1.26.0 / lang-ko 1.41.0, `V202701011000__branding.sql`) (2026-12-22)
  - [x] 2단계 로그인 화면·앱 셸 적용 (2026-12-22)
  - [x] 3단계 관리 화면·미리보기 (baseline-system 1.36.0 / lang-ko 1.42.0) (2026-12-22)
  - 내용: 로그인 전 공개 API(ADR-009), 로그인 화면·포털 적용, 관리 화면과 미리보기. 로고 업로드는 첨부파일(P-11, M8.1)이 필요해 M14 뒤
- [x] spec 승인: P-15 §B 포털·§C 요청 양식 (2026-12-23)
- [x] 포털·요청 양식 구현 (P-15 §B·§C)
  - [x] 1단계 테이블·저장 검사·ACL, 포털 API(양식·제출·내 요청·한 건 보기·홈) (baseline-core 1.42.0 / baseline-security 1.27.0 / lang-ko 1.43.0, `V202701021000__portal.sql`) (2026-12-23)
  - [x] 2단계 포털 화면·홈 페이지 규칙·브랜딩 적용, E2E (lang-ko 1.44.0, `e2e/portal.spec.ts`) (2026-12-23)
  - [x] 3단계 관리 화면·미리보기·`portal` 뷰 (baseline-system 1.37.0 / lang-ko 1.45.0) (2026-12-23)
  - [x] 4단계 x_vuln 1.6.0 "취약점 신고" 양식: 요청자 create·read ACL, `portal` 뷰, asset 필수를 BR로 (2026-12-24)
- [x] spec 작성·승인: P-17 시스템 로그·진단 (2026-12-24)
- [ ] 시스템 로그·진단 구현 (P-17)
  - [x] 1단계 로그 서버: 요청 ID, 서버 오류·작업 실패 기록, 로그인 기록, 보존 정리 (baseline-core 1.43.0 / baseline-security 1.28.0 / baseline-system 1.38.0 / lang-ko 1.46.0, `V202701031000__system_log.sql`) (2026-12-24)
  - [ ] 2단계 로그 화면: 메뉴, 목록·폼, 같은 요청의 기록, 오류 안내의 요청 번호
  - [ ] 3단계 진단: 현황, 점검 항목·작업, 화면

### M9.2 지식관리 (A-07)
- [ ] spec 승인: A-07
- [ ] 앱 패키지 구현

### M9.5 통합검색·개인정보 암호화
- [ ] spec 승인: P-21 통합검색, P-22 개인정보 필드 암호화 (`sys_user` 이메일 등 기존 필드의 전환 대상 포함)
- [ ] 통합검색 구현
- [ ] 개인정보 필드 암호화 구현, 기존 데이터 전환

## 버전 태그
- 마일스톤 하나를 끝낼 때마다 MINOR 태그: M1 완료 → `v0.1.0`, M2 → `v0.2.0` … (M10부터 main 머지를 INT에 배포, M11부터 태그를 고객 DEV·PROD에 배포. 그 전 태그는 GHCR 이미지 재태깅까지만)
- 절차: `docs/guides/docker-release-guide.md`

## 일정상 주의
- 결정(2026-12-01): AWS DEV/PROD 배포를 M1.5·M4에서 맨 끝(M10·M11)으로 옮긴다. 세부 기능을 로컬에서 모두 완료한 뒤 배포한다. M10 전까지는 로컬(하이브리드·전체 컨테이너)에서만 검증하고, CI의 GHCR push는 유지한다.
- 결정(2026-12-01): 빈 M1.5 자리에 앱 셸(메인 화면)을 둔다. 이후 모든 화면이 셸 안에서 동작하므로 레이아웃을 먼저 고정한다. 데이터 연결(메뉴 관리·즐겨찾기·히스토리 저장)은 Table API가 생긴 뒤 M5에서 한다.
- Update Set 캡처를 M2에 넣은 이유: 메타데이터 쓰기 경로를 나중에 바꾸면 캡처 누락이 생긴다. UI·이관은 M4에서.
- M6를 일찍 두는 이유: 플랫폼이 실제 앱을 만들 수 있는지 빨리 검증하기 위해서.
- 결정(2026-12-04): 이 시스템의 **기본 서비스 앱은 ITSM**이다 — 서비스 요청(Service Request), 장애(Incident), 변경(Change), 문제(Problem). **CMDB는 모든 ITSM 앱이 기대는 기준 정보**이므로 ITSM보다 먼저(M13) 만들고, 별도 앱 spec(A-02)으로 깊게 설계한다. 취약점 앱(x_vuln)의 자산(`x_vuln_asset`)은 CMDB가 생기면 CI 참조로 전환한다
- 결정(2026-12-04): 앱은 JSON을 Import하는 방식에서 **서비스나우 플러그인처럼 설치하는 방식**으로 바꾼다(M12). 서버 이미지에 포함된 앱 카탈로그에서 테넌트별로 설치·업그레이드·제거하고, 의존 앱을 함께 설치한다. 설치 엔진은 지금의 패키지 Commit(ADR-004)을 그대로 쓴다. A-01 §11의 부족 기능(`type=application` Import, `packageExport`)을 여기서 해결한다
- 결정(2026-12-04): 모든 기능은 **서비스나우를 벤치마킹**하되, 서비스나우 고유 명칭(GlideRecord·GlideSystem 같은 Glide 계열, `gs`·`g_*` 전역, `glide_*` 필드 타입, 서비스나우와 같은 테이블·컬럼 이름 등)은 **플랫폼 고유 명칭으로 대체**한다. 적용 시점은 **M12 일괄 대체**: M12 전(M7~M9.5)은 지금 규칙대로 진행하고(새 이름 포함), M12 전에 ADR-007에서 이름 규칙·대체 범위·이관 방법을 정해 기존 명칭과 함께 한 번에 바꾼다(머지된 Flyway 수정 금지 → expand/contract, 기존 테넌트·앱 패키지 이관 포함)
- 결정(2026-12-08): AWS 배포(M10·M11)를 M15 뒤, 맨 끝으로 옮긴다. 2026-12-04의 "M7~M11 먼저, M12~M15는 그 뒤" 순서를 대체한다. 다른 문서와 코드가 M10·M11을 번호로 가리키므로 번호는 바꾸지 않는다
- 결정(2026-12-07): 고객마다 DEV·PROD 인스턴스를 하나씩 제공한다. 여러 고객이 EC2+RDS 한 벌(묶음)을 함께 쓰고, 고객이 늘면 묶음을 추가한다(ADR-008). 검증 전 코드가 고객 DEV에 나가지 않도록 내부 검증 환경 INT를 두며, M10은 INT, M11은 고객 DEV·PROD를 만든다(ADR-005 개정)
- 결정(2026-12-07): 주소↔테넌트 연결은 M10에서 분리해 M7.6으로 앞당긴다. M8 알림 메일의 링크와 M9 포털 주소가 이 방식을 쓴다
- 결정(2026-12-08): 고객별 브랜딩과 UI 페이지(P-20)를 M9에 추가한다. 브랜딩은 포털과 함께 쓰며 로고 업로드는 첨부파일(M8.1)이 생긴 뒤 추가한다. 비밀번호를 입력하는 로그인 화면은 정해진 항목만 바꾸고, 자유 구성은 UI 페이지에서만 허용한다
- 결정(2026-12-04): 다국어를 M9(P-17)에서 분리해 M7.5(P-19)로 앞당긴다. 기본 언어는 영어, 다른 언어는 언어팩으로 설치하며 ServiceNow 방식을 따른다. M8 알림·M9 포털이 수신자 언어를 써야 하고, 한국어 하드코딩 문구가 더 쌓이기 전에 전환한다.
- 결정(2026-12-08): M8.1 Journal·첨부는 M14 뒤(M15 앞)로 옮기고 이 기능에 의존하는 부분만 함께 미룬다. 함께 옮겼던 M8.2 이벤트·예약 작업과 M8.3 알림은 워크플로우에 필요해 M8.4 앞으로 되돌린다
- 결정(2026-12-08): 워크플로우(P-13)를 서비스나우 수준으로 넓힌다. 승인·반려는 독립된 결재 기능(P-23, M8.3a)으로 만들어 연결한다
- 결정(2026-12-08): 통합검색과 개인정보 필드 암호화를 M9.5에 추가한다. 첨부 검색은 M8.1 뒤에 추가한다. 기존 데이터의 색인·전환은 작업 큐(M8.2)로 실행한다. 고객 데이터가 들어오기 전(M11)에 끝내야 한다. 색인은 테이블별로 켜며 ITSM 앱과 지식관리만 기본으로 켠다
- 결정(2026-12-08): 지식관리 앱(A-07)을 M9.2에 둔다. 포털(M9)과 결재·워크플로우(M8.3a·M8.4)를 쓰고, 통합검색(M9.5)의 첫 기본 색인 대상이 된다. 앱 설치 관리(M12) 전이므로 x_vuln처럼 Update Set Import로 설치하고, M12에서 명명 정리와 설치 방식 전환을 함께 적용한다
- 결정(2026-12-10): 명명 정리 규칙을 ADR-007로 확정한다. 일반 명사 하나로 된 이름(`sys_user`·`task` 등)과 `sys_` 접두는 유지하고, 표준 컬럼(`sys_id` → `id` 등)은 바꾼다. Encoded Query 문법은 유지(이름은 Filter, `javascript:` → `expr:`)하고, `gs`는 `log`·`user`·`i18n`·`time`·`settings`·`events`로 나눈다. Glide 계층의 대체어는 `core`(설정 접두 `vulnops.*` → `core.*`), 제품명은 Plinth로 하고 `vulnops`는 취약점 관리 앱에서만 쓴다(앱 스코프 `x_vuln` → `vulnops`)(코어의 Java 패키지·설정·환경 변수·이미지 이름 등을 바꿈, 고객 데이터에는 제품명을 넣지 않음). 대체 표와 이관 방법은 ADR-007
