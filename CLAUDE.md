# Plinth — 메타데이터 기반 SaaS 플랫폼 + 취약점 관리 앱

<!-- 매 세션 전체 로드. 200줄 이하 유지. 상세는 docs/ 로. HTML 주석은 컨텍스트에 들어가지 않음. -->

## 1. 프로젝트 개요
- ServiceNow와 같은 **메타데이터 기반 플랫폼**을 만들고, 그 위에 첫 번째 앱으로 **취약점 관리(A-01)**를 올린다.
- 플랫폼 계층: 테이블/딕셔너리, ACL, Role/Group, 스크립트 엔진, 폼/리스트/메뉴, Update Set, REST, 워크플로우, 포털
- 앱 계층: 테이블·폼·스크립트·ACL을 **메타데이터 레코드로 정의**하고 앱 패키지(JSON)로 배포한다. 앱 전용 Java 코드는 원칙적으로 만들지 않는다.
- 기본 서비스 앱은 **ITSM**(Service Request·Incident·Change·Problem)이고 **CMDB**가 기준 정보다 (M12~M15). 앱은 플러그인처럼 설치한다(M12).
- 제품명은 **Plinth**다. `vulnops`는 취약점 관리 앱의 이름이자 스코프(M12에서 `x_vuln` → `vulnops`)이고 코어·공통 부분에는 쓰지 않는다. 지금 코어에 남은 `vulnops`(Java 패키지·설정·환경 변수·이미지 등)는 M12에서 바꾼다(ADR-007 결정 6) — 그 전에는 지금 이름을 그대로 쓰고, 새로 만드는 설정 이름도 지금 규칙(`vulnops.*`)을 따른다. 고객 데이터에는 제품명을 넣지 않는다.
- **서비스나우를 벤치마킹하되 서비스나우 고유 명칭(Glide 계열, `gs`·`g_*`, `glide_*` 타입, 같은 테이블·컬럼 이름 등)은 쓰지 않는다.** 대체는 M12에서 일괄(ADR-007) — 그 전(M7~M9.5)에는 지금 규칙대로 이름을 짓는다.
- 로드맵과 개발 순서: `docs/ROADMAP.md` / 아키텍처 결정: `docs/adr/`

## 2. 기술 스택 (변경 시 반드시 사용자 확인)
| 영역 | 선택 |
|---|---|
| Backend | Java 21, Spring Boot 4.1.x, Spring Security, Spring JDBC(JdbcClient), Gradle(Kotlin DSL) |
| DB | PostgreSQL 16, Flyway(코어 sys_ 테이블만), 앱 테이블은 런타임 DDL |
| Script | 서버: GraalJS(Polyglot, 샌드박스) / 클라이언트: Web Worker 샌드박스 (ADR-003) |
| Frontend | React 19 + TypeScript + Vite, React Router, TanStack Query, Monaco Editor |
| Infra | Docker, Docker Compose(로컬), GitHub Actions, GHCR / 배포: AWS EC2 Rocky Linux + RDS + SSM (M10~) |
| Test | JUnit 5, Testcontainers / Vitest, RTL, MSW, Playwright(`npm run e2e`) |
<!-- JPA는 쓰지 않는다: 사용자 정의 테이블은 컴파일 시점에 Entity가 없음 (ADR-001) -->

## 3. 디렉터리 구조
```
/
├── server/                 # Spring Boot (규칙: server/CLAUDE.md)
│   └── src/main/resources/
│       ├── db/migration/   # Flyway: 코어 sys_ 물리 스키마
│       └── packages/       # 기본 레코드·앱 패키지(JSON) — Update Set과 같은 형식
├── apps/{scope}/           # 앱 패키지(JSON, A-XX) — 자동 설치 안 됨, Update Set Import로 설치
├── client/                 # Vite + React (규칙: client/CLAUDE.md)
├── docker/  compose.yaml(로컬)  .github/workflows/
└── docs/
    ├── ROADMAP.md  adr/  platform/  guides/   # guides는 사람용 — 요청 없으면 읽지 않음
    └── specs/platform/P-XX-*.md  specs/apps/A-XX-*.md
```

## 4. 개발 환경과 자주 쓰는 명령
- 개발 PC: Windows + Docker Desktop + **WSL2 Ubuntu**. 모든 명령은 Ubuntu의 bash 기준으로 작성한다 (PowerShell 명령·Windows 경로 사용 금지).
- 저장소는 WSL 파일시스템(`~/projects/vulnops`)에 있다. 셸 스크립트·gradlew는 LF 유지.
```bash
docker compose up -d db                              # 하이브리드: DB만 컨테이너
docker compose --profile full up -d --build          # 전체 컨테이너 (db+server+client)
docker compose logs -f server
# server/
./gradlew bootRun --args='--spring.profiles.active=local'
./gradlew test --console=plain -q   # Testcontainers → Docker 필요, 실패만 출력
./gradlew spotlessApply
./gradlew packageExport -Pscope=x_vuln   # 앱 패키지 JSON 내보내기 (P-07 구현 후)
# client/
npm run dev | npm run test -- --run --reporter=dot | npm run lint && npm run typecheck
npm run e2e                              # Playwright (최초 1회 npx playwright install chromium)
```

## 5. 작업 방식 (반드시 지킬 것)
1. 기능 작업 전 해당 spec(`docs/specs/**`)과 관련 `docs/platform/*.md`를 먼저 읽는다. 없거나 모호하면 구현 전에 질문한다.
2. 3개 이상 파일 변경 작업은 계획(파일 목록+순서)을 먼저 제시하고 승인받는다.
3. **개발 순서는 `docs/ROADMAP.md`의 마일스톤 표 순서를 따른다 (번호 순서 아님 — M8.1은 M14 뒤, M10·M11 AWS 배포는 M15 뒤).** 앞 마일스톤이 끝나지 않았으면 뒤 기능에 손대지 않는다.
4. 완료 조건: 관련 테스트 + lint/typecheck 통과. 실패한 채로 완료 보고 금지.
5. spec과 다르게 해야 할 이유가 생기면 보고하고, 결정은 spec의 "결정 로그"에 남긴다. 구조적 결정은 ADR로.
6. 새 라이브러리는 사용자 승인 후에만 추가.

## 6. 플랫폼 핵심 원칙
- **모든 것은 레코드다.** 테이블 정의, 필드, 폼, ACL, 스크립트, 메뉴, REST API 정의 모두 `sys_` 메타데이터 테이블의 레코드다.
- **표준 컬럼**: 모든 테이블에 `sys_id`(UUID), `sys_created_on/by`, `sys_updated_on/by`, `sys_mod_count`. 메타데이터 테이블은 `sys_scope`, `sys_update_name` 추가. 상세: `docs/platform/core-schema.md`
- **멀티테넌시**: PostgreSQL schema-per-tenant (ADR-001). 테넌트 스키마는 요청의 JWT로 결정하고 커넥션마다 `search_path`를 설정한다. 컨트롤러·스크립트는 테넌트를 지정할 수 없다.
- **단일 데이터 경로**: 모든 읽기/쓰기는 레코드 엔진(`RecordService`)을 거친다. 이 경로에서 ACL → Business Rule(before) → 저장 → 감사 → Update Set 캡처 → Business Rule(after)가 실행된다. 레코드 엔진을 우회하는 SQL 금지.
- **REST 우선**: UI도 Table API/플랫폼 API로만 데이터에 접근한다. 그러면 모든 앱 데이터가 자동으로 REST CRUD를 지원한다 (P-10).
- **Update Set**: `update_synch=true`인 메타데이터 테이블의 변경은 자동으로 현재 Update Set에 캡처된다. 업무 데이터는 캡처하지 않는다 (P-07).
- **스크립트**: 서버·클라이언트 스크립트 모두 샌드박스에서만 실행. 공통 로직은 Script Include로 분리하고 개별 스크립트는 `include()`로 사용한다 (P-06).
- 감사: 레코드 변경은 `sys_audit`에 필드 단위로 기록. 업무 데이터는 soft delete 없이 삭제 시 감사 레코드로 보존.
- 시간은 UTC 저장, 화면에서만 사용자 TZ 변환.

## 7. 보안
- 상세: `.claude/rules/security.md` (항상 로드). 비밀값 하드코딩 금지, `.env`는 커밋 금지.

## 8. Git / 버전 / 배포
- `main`(보호) ← `feat/P-XX-설명`, `fix/...` / Conventional Commits (`feat(updateset): preview 충돌 감지`)
- 이미지: GHCR `ghcr.io/{owner}/vulnops-{server|client}`. main 머지 → `sha-xxxxxxx` push / `vX.Y.Z` 태그 → 재태깅. 배포 job은 M10(INT)·M11(고객 DEV·PROD)에 SSM 방식으로 추가 — 그 전에 배포 스크립트를 만들지 않는다.
- 배포에 `latest`·`main` 태그 사용 금지. 이미지 태그·Git 태그를 수동으로 만들거나 push하지 않는다 (사용자가 요청할 때만).
- Flyway는 expand/contract (한 릴리스에서 컬럼 삭제·이름 변경 금지). 상세: ADR-005, `.claude/rules/docker-ci.md`

## 9. 명세 인덱스
### 플랫폼 (P) — 번호 = 대략적 의존 순서, 실제 순서는 ROADMAP
| ID | 기능 | 파일 | 상태 |
|---|---|---|---|
| P-01 | 코어 스키마 + 기본 레코드(Seed/Package Loader) | `docs/specs/platform/P-01-core-schema.md` | DONE |
| P-02 | 테이블/딕셔너리 관리 (상속·Choice·Reference·자동번호) | `docs/specs/platform/P-02-dictionary.md` | APPROVED |
| P-03 | 레코드 엔진 + Encoded Query + Table API | `docs/specs/platform/P-03-record-engine.md` | APPROVED |
| P-04 | 인증·사용자·Role·작업그룹 (Impersonate 포함) | `docs/specs/platform/P-04-user-role-group.md` | APPROVED · M7.6 고객 주소 DONE |
| P-05 | ACL (테이블/필드/조건/스크립트) | `docs/specs/platform/P-05-acl.md` | DONE |
| P-06 | 스크립트 엔진: Business Rule, Script Include, System Property | `docs/specs/platform/P-06-script-engine.md` | DONE |
| P-07 | Update Set + 앱 패키지 + 환경 간 이관 | `docs/specs/platform/P-07-update-set.md` | DONE (원격 가져오기 M7.3 DONE) |
| P-08 | 폼/뷰/UI Policy/Client Script + 폼 디자이너 | `docs/specs/platform/P-08-form.md` | M5.1·M5.2·M5.3 DONE · M7.1a 리치 텍스트 DONE |
| P-09 | 리스트 레이아웃, 메뉴/모듈, 내비게이션(앱 셸) | `docs/specs/platform/P-09-list-menu.md` | M1.5 셸·M5.1 DONE |
| P-10 | Scripted REST, REST API Explorer, Outbound REST, 연계 인증 | `docs/specs/platform/P-10-rest.md` | APPROVED · M7.1 Scripted REST DONE · M7.2 OAuth DONE · M7.3 Outbound·자격증명·원격 Update Set DONE · M7.4 Explorer·OpenAPI·ws_access DONE |
| P-11 | 감사 이력, Journal(작업노트/댓글), 첨부파일 | `docs/specs/platform/P-11-audit-journal-attachment.md` | §A 감사 DONE · §B Journal·§C 첨부 DRAFT (M8.1, M14 뒤) |
| P-12 | 이벤트, 알림(Email), 예약 작업(Scheduled Job) | `docs/specs/platform/P-12-event-notification-job.md` | §A 작업 큐·async BR·예약 작업·이벤트 DONE (M8.2) · §B 알림 메일 DONE (M8.3) |
| P-13 | 워크플로우 (트리거·단계·액션·흐름 설계·게시·시험) | `docs/specs/platform/P-13-workflow.md` | APPROVED (M8.4) · M8.4a 엔진 · M8.4b 설계 화면·모의 실행 DONE · M8.4c 작업·결재 연결·담당자 지정·진행 표시줄·내 작업 DONE · M8.4d-1 기본 액션·오류 처리 DONE · M8.4d-2a switch·반복·wait DONE · M8.4d-2b parallel·subflow DONE · M8.4d-3a 예약·이벤트 트리거 DONE · M8.4d-3b 작업 기한·하위 작업 DONE · M8.4d-4 사용자 정의 액션 DONE (M8.4d DONE) · M8.4e-1 실행 관리 DONE · M8.4e-2a 저장한 시험 DONE · M8.4e-2b 실제 실행 시험 DONE (M8.4e DONE) · M8.4f 위험 수용 결재 DONE |
| P-14 | Import Set / Transform Map (스캐너 결과 Import 기반) | `docs/specs/platform/P-14-import-set.md` | APPROVED (M9) · 1단계 테이블·해석기·업로드 DONE · 2단계 변환·실행·미리 실행 DONE · 3단계 화면 DONE · 4단계 x_vuln 1.5.0 DONE |
| P-15 | 포털 + 요청 카탈로그(Record Producer) + 고객별 브랜딩(로그인 화면·포털) | `docs/specs/platform/P-15-portal.md` | §A 브랜딩 1~3단계 DONE (로고 업로드는 M8.1 뒤) · §B 포털·§C 요청 양식 APPROVED · 1단계 서버·2단계 포털 화면·3단계 관리 화면·4단계 x_vuln 1.6.0 DONE |
| P-16 | SLA 정의·측정, 업무 시간표, 휴일 달력 | `docs/specs/platform/P-16-sla.md` | APPROVED (M8.5) · M8.5a 시간표·휴일 달력·측정 엔진 DONE · M8.5b-1 폼·목록 표시, 관리 화면 DONE · M8.5b-2 휴일 달력 관리 DONE · M8.5c-1 기준점 알림·워크플로우 SLA 트리거 DONE · M8.5c-2 결재·작업·대기 기한에 업무 시간표 DONE (M8.5 DONE) |
| P-17 | 시스템 로그, 시스템 진단 | `docs/specs/platform/P-17-log-diagnostics.md` | APPROVED (M9) · 1단계 로그 서버 DONE |
| P-18 | 앱 설치 관리(플러그인 방식: 카탈로그·설치·업그레이드·제거) + 명명 정리(ADR-007) | `docs/specs/platform/P-18-app-install.md` | TODO (M12) |
| P-19 | 다국어(i18n)·언어팩 (기본 en, ServiceNow 방식) | `docs/specs/platform/P-19-i18n.md` | DONE (M7.5, 숫자 표시 형식은 미결) |
| P-20 | UI 페이지(자유 구성 HTML·CSS·스크립트, `/p/{ID}`, 로그인 필요/공개·ACL) | `docs/specs/platform/P-20-ui-page.md` | DONE (M9) |
| P-21 | 통합검색 (테이블별 색인 설정, 레코드·첨부 파일명·본문) | `docs/specs/platform/P-21-global-search.md` | DRAFT (M9.5, 첨부 검색은 M14 뒤) |
| P-22 | 개인정보 필드 암호화 (화면 평문, 전체 일치 검색, ADR-010) | `docs/specs/platform/P-22-field-encryption.md` | TODO (M9.5) |
| P-23 | 결재 (결재선·결재함, 워크플로우와 연결) | `docs/specs/platform/P-23-approval.md` | DONE (M8.3a 1~3단계: 엔진·API, 결재함·알림·기한, 결재선 편집·위임·전결·합의·일괄 승인) |
### 앱 (A)
| A-01 | 취약점 관리 (`x_vuln` 스코프 패키지) | `docs/specs/apps/A-01-vulnerability.md` | v1 DONE (M6) · 1.1.0 전이 REST (M7.1) · 1.2.0 다국어 (M7.5) · 1.3.0 위험 수용 결재 (M8.4f) · 1.4.0 기한 초과 알림 (M8.5d) · 1.5.0 스캔 결과 가져오기 (M9) · 1.6.0 포털 취약점 신고 (M9) |
| A-02 | CMDB (구성 항목·관계·식별/조정) — ITSM 기준 정보 | `docs/specs/apps/A-02-cmdb.md` | TODO (M13) |
| A-03 | 장애 관리 (Incident) | `docs/specs/apps/A-03-incident.md` | TODO (M14) |
| A-04 | 문제 관리 (Problem) | `docs/specs/apps/A-04-problem.md` | TODO (M14) |
| A-05 | 변경 관리 (Change) | `docs/specs/apps/A-05-change.md` | TODO (M15) |
| A-06 | 서비스 요청 (Service Request, 카탈로그 이행) | `docs/specs/apps/A-06-service-request.md` | TODO (M15) |
| A-07 | 지식관리 (Knowledge) | `docs/specs/apps/A-07-knowledge.md` | TODO (M9.2) |
<!-- 새 spec은 docs/specs/_TEMPLATE.md 복사 -->

## 10. 컨텍스트·토큰 효율 (반드시 지킬 것)
<!-- 사람용 운영 습관(/clear, /compact, 모델 선택 등)은 docs/guides/claude-code-token-guide.md -->
- 위치는 Grep/Glob으로 먼저 찾고, 필요한 파일의 필요한 범위만 Read. 디렉터리 단위로 훑어 읽지 않는다.
- docs는 **작업 대상 spec과 그 spec이 참조하는 문서만** 읽는다. ROADMAP·ADR·guides를 습관적으로 읽지 않는다.
- 여러 디렉터리를 넓게 조사해야 하면 Explore 서브에이전트, 테스트·빌드·lint 실행은 `test-runner` 서브에이전트에 맡기고 요약만 받는다.
- 명령 출력은 줄여서 실행한다 (4절 명령의 `-q`, `--reporter=dot`, 로그는 `tail`/`grep`). 전체 로그를 출력하지 않는다.
- 파일 수정은 Edit로 부분 수정. 이미 읽은 파일을 다시 통째로 읽거나 전체를 다시 쓰지 않는다.
- 응답에 방금 작성한 코드 전문을 다시 붙이지 않는다. 변경 파일 경로와 요약만.
- 작업 단위가 끝나면 spec의 체크박스·결정 로그에 진행 상태를 기록하고, 다음 작업이 다른 spec이면 사용자에게 `/clear`를 권한다.
- 빌드 산출물·lock 파일·`.env`는 읽지 않는다 (`.claude/settings.json`에서 차단).

## Compact instructions
compact 시 유지: 현재 spec ID·마일스톤, 변경한 파일 목록, 실패 중인 테스트와 원인, 사용자에게 받은 결정, 미결 질문.
버릴 것: 탐색 과정, 통과한 테스트 로그, 이미 반영된 코드 내용.

## 11. 플랫폼 레퍼런스 (필요할 때만 읽기)
- 코어 테이블 목록·컬럼: `docs/platform/core-schema.md`
- 서버 스크립트 API(Record, gs, include): `docs/platform/server-script-api.md`
- 폼 정의 JSON / 클라이언트 스크립트 API: `docs/platform/form-schema.md`, `docs/platform/client-script-api.md`
