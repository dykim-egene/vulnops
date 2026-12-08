# P-06: 스크립트 엔진 — Business Rule, Script Include, System Property

> 상태: DONE · 마일스톤: M3 · 참조: ADR-003, `docs/platform/server-script-api.md`

## 1. 목적
테넌트가 서버 로직을 스크립트로 정의하고, 공통 로직은 Script Include 라이브러리로 만들어 여러 스크립트에서 재사용하게 한다.

## 2. 권한
| 역할 | 할 수 있는 것 |
|---|---|
| admin, script_admin | 스크립트 생성·수정·삭제, 백그라운드 스크립트 실행 |
| 그 외 | 실행 결과만 받음 (스크립트 조회 불가) |

## 3. 구성 요소
### Business Rule (`sys_script`)
- 시점: before / after / async / display(폼 로드 시 서버 계산값 전달) / query(조회 조건 추가) — M3 실행 범위는 결정 로그 참조
- 조건: `condition`(encoded query) 또는 스크립트 조건
- 순서: `order` 오름차순, 같은 값이면 이름순
- 재귀 방지: 같은 레코드에 대한 BR 중첩 깊이 최대 10
### Script Include (`sys_script_include`)
- `api_name = {scope}.{name}`, 마지막 표현식이 내보내는 값
- `client_callable`, `access(public/package_private)`
- 의존: `include()`로 다른 Include 사용 가능, 순환 감지
### System Property (`sys_properties`)
- `gs.getProperty()`로 조회, 변경 시 캐시 무효화. `private=true`는 클라이언트 노출 금지.
### Background Script (관리 도구)
- admin이 임시 스크립트 실행, 결과·로그 표시, 실행 내역은 `sys_audit`에 남김. 운영 환경에서는 `vulnops.script.background-enabled=false`(Spring 속성)로 차단 가능.

## 4. 비즈니스 규칙
- 스크립트 저장 시 구문 검사(컴파일) 실패면 저장 거부, 오류 위치 반환
- 런타임 오류: before BR 오류 → 트랜잭션 롤백 + 사용자에게 일반 메시지, 상세는 syslog
- 실행 제한: 동기 5초, async 60초 (속성으로 조정, 상한 있음)
- 스크립트 레코드 모두 `update_synch=true` (Update Set 캡처 대상)

## 5. API
| Method | Path | 설명 | 권한 |
|---|---|---|---|
| (Table API) | /api/v1/table/sys_script, sys_script_include | CRUD | script_admin |
| POST | /api/v1/script/validate | 구문 검사 `{script}` → 오류 목록 | script_admin |
| POST | /api/v1/script/background | 백그라운드 실행 | admin |
| POST | /api/v1/ajax/{apiName}/{method} | client_callable Include 호출 | ACL(execute) |

## 6. 화면
- 스크립트 편집기: Monaco, 서버 스크립트 API 자동완성(타입 정의 `.d.ts` 제공), 저장 전 검증
- Script Include 상세에 "이 Include를 사용하는 스크립트" 목록 (정적 분석: `include('…')` 검색)

## 7. 인수 조건
- [x] before BR에서 cvss_score로 severity 설정 → Table API로 insert한 레코드에 반영
- [x] BR이 `include('VulnUtils')` 사용 가능, 다른 스코프의 package_private Include는 거부
- [x] 순환 include 시 명확한 오류
- [x] 무한 루프 BR이 5초 내 중단되고 트랜잭션 롤백
- [x] 스크립트에서 `Java.type('java.lang.Runtime')` 등 호스트 접근 시 실패
- [x] 스크립트에서 ACL이 막은 레코드 조회 시 결과 없음
- [x] client_callable=false Include를 /ajax로 호출 시 403

## 8. 범위 밖
- Client Script(P-08), Scripted REST(P-10), Flow/Workflow(P-13)

## 9. 결정 로그
- 2026-11-26: 초안
- 2026-12-01 (승인·구현, 사용자 결정 4건):
  - Q1 엔진: GraalJS Community 25.0.5 + `SandboxPolicy.CONSTRAINED` (ADR-003 PoC 결과 ACCEPTED). 시간 제한은 감시 스케줄러의 `close(true)`, 보조로 문장 수 제한. 메모리 상한 없음(ADR-003 한계)
  - Q2 BR 시점: before·after·query 실행, display는 엔진 훅(`BusinessRuleRunner.display`)까지만 (폼 전달 P-08), async는 저장만 하고 실행은 P-12(작업 큐) 이후 → M8.2에서 실행 (2026-12-08, P-12 §A.4)
  - Q3 syslog: 최소 `syslog` 테이블을 지금 만든다 (level, source, source_table, source_sys_id, message). SyslogWriter가 별도 트랜잭션(REQUIRES_NEW)으로 쓰므로 스크립트 오류로 롤백돼도 남는다. P-17에서 확장
  - Q4 after BR 오류도 롤백 (before와 같음)
- 2026-12-01 (구현 세부 — 기본값으로 정함):
  - 실행 모델: 스레드의 최상위 스크립트 호출이 Context 하나를 열고, 레코드 엔진을 거쳐 중첩 실행되는 BR·include·ACL script는 같은 Context·5초 제한·로그 버퍼를 공유한다. 재귀 방지는 "같은 레코드" 대신 BR 프레임 중첩 깊이 10 (더 엄격), 전체 프레임 50
  - BR 스크립트 = 함수 본문(`current, previous, action, g_scratchpad`), Include = 블록 문장의 완료 값, ACL = `answer` 또는 return 값. 감싸는 앞부분은 1행에만 붙여 오류 줄 번호를 보존
  - BR condition은 encoded query만 (스크립트 조건은 스크립트 안 `if`). 부모 테이블 BR도 실행, 순서는 계층 전체 order → name
  - query BR: when=query 또는 before+action_query. system 컨텍스트 조회(로그인·캐시 적재)에는 적용하지 않음. 단건 조회에도 같은 조건 적용
  - Package Loader 적용 중에는 스크립트 BR 미실행 (내장 규칙 api_name 계산은 실행)
  - `sys_script_include.api_name`은 before 단계 내장 규칙이 `{scope}.{name}`으로 설정. include('이름')은 호출 스코프 → global 순. `sys_scope`는 read_only라 앱 스코프 지정은 P-07(현재 앱 선택)에서
  - 오류 응답: BR abort 409 `RECORD_ABORTED`(api-contract), 스크립트 오류 500 `SCRIPT_ERROR`/`SCRIPT_TIMEOUT`(일반 메시지), 저장 시 구문 오류 422 `SCRIPT_SYNTAX_ERROR`
  - 운영 설정은 Spring 속성 `vulnops.script.*`(sync-timeout 5s/상한 30s, async-timeout 60s/상한 5m, statement-limit, max-depth ≤ 10, background-enabled) — 테넌트가 바꿀 수 없게 sys_properties가 아닌 운영자 설정으로 둔다
  - `/ajax`: execute ACL은 apiName → `*`. baseline `*` execute = admin만 → 앱이 Include별 execute ACL을 추가해야 일반 사용자가 호출 가능. ajax는 access(package_private)를 보지 않는다 (client_callable + ACL이 기준)
  - 백그라운드 스크립트는 하나의 트랜잭션으로 묶지 않는다 (RecordService 호출마다 커밋)
  - 스크립트 API 범위: gs.eventQueue(P-12), gs.getMessage(P-17), RestMessage(P-10)는 이후. Monaco 자동완성용 `.d.ts`와 편집기·"이 Include를 사용하는 스크립트" 화면은 M5(관리 화면)에서
  - 스크립트 엔진 OpenAPI 어노테이션: 프로젝트에 OpenAPI 라이브러리가 아직 없어 생략 (라이브러리 도입 시 함께)
