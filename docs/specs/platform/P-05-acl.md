# P-05: ACL — 테이블·필드·조건·스크립트

> 상태: DONE · 마일스톤: M3 · 참조: P-03 §5(쓰기 경로 1단계), P-04 §8(유효 Role), P-06(스크립트 ACL), `docs/platform/core-schema.md`, `.claude/rules/security.md`

## 1. 목적
레코드 엔진(`RecordService`)의 모든 읽기·쓰기에서 `sys_security_acl` 레코드로 접근을 판단한다. M2 임시 구현(`AdminOnlyAccessEvaluator`)을 교체한다. 권한 판단은 서버에서만 한다.

## 2. 범위
- type: `record`(테이블), `field`(필드), `script_include`(P-06 `/ajax` execute 검사에 사용). `rest_endpoint`는 P-10
- operation: `create` / `read` / `write` / `delete` / `execute`(script_include 전용)
- 조건: Role(`sys_security_acl_role`), condition(encoded query), script(P-06 완료 후 활성화)

## 3. 판정 규칙
### 3.1 규칙 매칭 (가장 구체적인 수준 하나만 사용)
- record ACL, 대상 테이블 T(상속 체인 T → 부모 … → 루트): `T` → `부모` → … → `*`
- field ACL, 필드 F: `T.F` → `T.*` → `부모.F` → `부모.*` → … → `*.F` → `*.*`
- 위 순서로 내려가며 **active=true이고 operation이 같은 규칙이 하나라도 있는 첫 수준**만 평가한다. 그 수준의 규칙 중 **하나라도 통과하면 허용**, 모두 실패하면 거부
- 어느 수준에도 규칙이 없으면 **거부** (baseline `*`, `*.*` = admin이 기본값)

### 3.2 규칙 하나의 통과 조건 (AND)
1. Role: 연결된 Role이 없으면 통과, 있으면 유효 Role(P-04 §8.1) 중 **하나라도** 보유
2. condition: 비어 있으면 통과, 아니면 대상 레코드가 조건을 만족
3. script: 비어 있으면 통과, 아니면 스크립트 결과가 truthy (P-06 전까지 script가 있는 규칙은 **실패** 처리 + 경고 로그)
- `admin_overrides=true`이고 사용자가 `admin`을 보유하면 1~3과 무관하게 통과
- system 컨텍스트(`RecordContext.system`)는 ACL을 평가하지 않는다 (Package Loader, 인증 내부 쓰기 등)

### 3.3 operation별 대상과 필드 ACL
| 작업 | record ACL 대상 | field ACL |
|---|---|---|
| create | 입력값(기본값 적용 후) | 입력에 포함된 필드마다 `create`, 규칙이 없는 수준이면 `write`로 대체 |
| read (단건/목록) | 저장된 레코드 | 응답의 각 필드 `read` |
| write | 변경 전 저장 레코드 | 변경 요청 필드마다 `write` |
| delete | 저장된 레코드 | 없음 |
- 레코드와 필드 ACL을 **둘 다** 통과해야 한다. 표준 컬럼(`sys_id`, `sys_created_*` 등)은 field ACL 대상이 아니다 (읽기 항상 허용, 쓰기는 P-03 규칙대로 무시)

### 3.4 거부 시 결과
| 상황 | 결과 |
|---|---|
| create·write·delete 레코드 거부 | 403 `ACCESS_DENIED`, 트랜잭션 롤백 |
| create·write에서 필드 하나라도 거부 | 403 `ACCESS_DENIED`, `errors[].field`에 필드 이름 (조용히 무시하지 않음) |
| 단건 read 거부 | 404 `RECORD_NOT_FOUND` (존재 여부 노출 금지) |
| 목록 read 거부 행 | 결과에서 제외 (3.5) |
| read 필드 거부 | 응답에서 해당 필드 키 제외. `sysparm_query`·정렬에 거부된 필드를 쓰면 400 `INVALID_QUERY`(값 추론 방지) |

### 3.5 목록 조회 (페이징 정확성)
- 매칭 수준의 규칙 중 Role을 통과한 것만 남긴다
  - 남은 규칙 중 condition·script가 모두 없는 것이 있으면 → 전체 허용
  - 모두 condition만 있으면 → `(cond1) OR (cond2) …`를 encoded query로 SQL WHERE에 추가 (페이징·총건수 정확)
  - script 규칙이 섞이면 → condition 규칙은 SQL로, script 규칙은 조회 후 행 단위 평가로 제외. 이때 `X-Total-Count`가 실제보다 클 수 있다 (응답 헤더 `X-Rows-Removed-By-Security: n`)
- 남은 규칙이 없으면 빈 결과 (403 아님)

## 4. 조건 평가
- 쓰기·단건 대상은 메모리 평가기 `RecordMatcher`로 판단 (P-03 Encoded Query 연산자 집합 그대로, dot-walk는 참조 레코드를 조회해서 평가, 최대 3단계). BR condition(P-06)도 같은 평가기를 쓴다
- 목록은 3.5처럼 SQL로 변환 (P-03 파서·빌더 재사용)
- 동적 값: M3에서 `javascript:gs.getUserID()` 한 가지만 허용 (문자열 토큰으로 인식, 스크립트 실행 아님 → 현재 사용자 sys_id). 나머지 `javascript:`는 P-06 이후
- 조건 문자열은 ACL 저장 시 파싱 검사 → 실패면 400 (`errors[].field=condition`)

## 5. 캐시·성능
- 테넌트별 ACL 캐시: `sys_security_acl` + `sys_security_acl_role` 전체를 (type, operation, name) 인덱스로 메모리에 적재. 두 테이블이 RecordService로 바뀌면 커밋 후 해당 테넌트 캐시 무효화
- 한 요청 안에서 같은 (operation, 규칙, 레코드) 판정은 재사용

## 6. baseline 변경 (baseline-security 1.1.0)
- `sys_security_acl`, `sys_security_acl_role`의 create/write/delete: Role `admin` → `security_admin`(elevated), `admin_overrides=false`
- 위 두 테이블 read: `admin` 규칙 추가 (현재는 `*` 기본으로 admin 읽기)
- `sys_user_group`, `sys_user_grmember`, `sys_group_has_role`, `sys_user_has_role`, `sys_user`: 별도 규칙 없이 `*` 기본(admin)
- `sys_user` read: 로그인 사용자 누구나 자기 레코드 읽기 — 규칙 `sys_user` read, condition `sys_id=javascript:gs.getUserID()`, Role 없음 + admin 규칙 유지
- 패키지 버전·checksum 갱신, 기존 테넌트는 Package Loader 업그레이드로 반영

## 7. API
- 별도 API 없음. ACL 레코드 관리는 Table API(`/api/v1/table/sys_security_acl`)이며 Update Set 캡처 대상
- 내부 API: `AccessEvaluator`를 record/field 판단 + 목록 조건 생성으로 확장
  - `checkRecord(ctx, table, op, record)`, `checkFields(ctx, table, op, record, fields)` → 거부 필드 목록, `readFilter(ctx, table)` → `{ allowAll | sqlCondition | postFilterRules | none }`
- 디버그: `GET /api/v1/acl/debug?table=&operation=&sys_id=&field=` (admin) → 매칭 수준, 평가된 규칙별 결과(Role/condition/script). 운영 속성 `vulnops.security.acl.debug.enabled`(기본 false)로 차단 가능

## 8. 인수 조건
- [x] 규칙 없는 사용자 테이블: admin만 CRUD, itil 사용자 403
- [x] `x_t` read 규칙(Role itil) 추가 → itil 사용자 목록 조회 가능, `*` 규칙보다 구체 규칙이 우선
- [x] condition 규칙 `assigned_to=javascript:gs.getUserID()` → 목록에 본인 건만, 총건수·페이징 정확
- [x] 단건 read 거부 → 404, 쓰기 거부 → 403 + 롤백 (BR·감사·캡처 미실행)
- [x] field read 거부 필드가 응답에서 빠지고, 그 필드로 쿼리하면 400
- [x] field write 거부 필드를 PATCH에 포함 → 403, `errors[].field`
- [x] 상속: 부모 테이블 ACL이 자식 테이블에 적용, 자식 규칙이 있으면 자식 우선
- [x] admin_overrides=false 규칙은 admin도 조건을 만족해야 통과
- [x] security_admin 미활성 admin은 ACL 레코드 수정 403, elevate 후 성공
- [x] ACL 레코드 변경 후 다음 요청부터 반영(캐시 무효화), 테넌트 A 변경이 테넌트 B에 영향 없음
- [x] script 규칙은 P-06 전까지 실패로 처리 → P-06에서 실제 평가로 교체 (`AclEngineTests.scriptRulesAreEvaluatedPerRow`, 행 단위 후처리·`X-Rows-Removed-By-Security`, 2026-12-01)

## 9. 범위 밖
- `rest_endpoint` ACL(P-10), UI 전용 ACL(`ui_page`는 P-20 §4.1에서 추가), Data Policy, 쿼리 BR(P-06)
- ACL 관리 화면(M5 범용 폼)

## 10. 결정 로그
- 2026-12-01: 초안. 판정은 ServiceNow 방식(가장 구체적 수준만, 수준 내 OR, 규칙 내 AND, 미매칭 거부) — 사용자 승인. 단건 read 거부는 404, 필드 쓰기 거부는 403(무시하지 않음), 목록은 condition을 SQL로 내려 페이징 정확성 유지
- 2026-12-01: spec 승인 (사용자). 단건 read 거부 404, 필드 write 거부 403, ACL 테이블 쓰기는 security_admin(elevated) 필요
- 2026-12-01 (구현 전 결정, 사용자 승인):
  - Q1 `*.*` field read/write 기본값을 **Role 없음(로그인 사용자 누구나)**으로 바꾼다. 레코드 접근은 record ACL(`*`=admin)이 막고, 필드 ACL은 필요한 필드만 제한한다. 기존 admin `*.*` 규칙은 Package Loader가 DELETE를 지원하지 않아(P-07) `active=false`로 두고 새 규칙을 추가 — P-07 후 정리
  - Q2 테넌트 첫 admin에게 `security_admin`(elevated)도 부여 (`TenantAdminInitializer`). 이미 만들어진 테넌트의 admin은 수동 부여 필요
  - Q3 쿼리·정렬 필드 허용 기준: Role을 통과하고 condition·script가 없는 field read 규칙(또는 admin override)이 있어야 한다. dot-walk는 단계마다 검사. reference display value에는 ACL을 적용하지 않는다
  - Q4 script 규칙은 M3에서 항상 실패하므로 목록에서는 SQL로 내리기 전에 제외(경고 로그). 행 단위 후처리와 `X-Rows-Removed-By-Security`는 P-06에서
- 2026-12-01 (구현): `AdminOnlyAccessEvaluator` → `security/acl/AclEngine`. 쓰기 응답(insert/update 결과)도 field read ACL로 필드를 뺀다. ACL condition에 `gs.getUserID()` 외 `javascript:`가 있으면 저장 시 400 (P-06에서 완화). 사용자가 없는 컨텍스트의 `gs.getUserID()`는 nil UUID로 치환(빈 값 = ISEMPTY 의미가 되는 것 방지). 캐시는 `sys_user_role` 변경에도 무효화하고, 트랜잭션 안에서 적재 후 롤백되면 버린다
- 2026-12-01 (구현): 목록 거부(규칙 없음)가 403 → 빈 결과로 바뀌어 기존 테스트 2건(TableApiTests, RoleGroupImpersonationTests)의 기대값을 수정
- 2026-12-01 (P-06): script 규칙을 스크립트 엔진으로 평가(실행 사용자, 오류면 거부). 목록에 script 규칙이 섞이면 SQL ACL 필터 없이 조회 후 행 단위 판정(`ReadFilter.ROW_CHECK`), 뺀 수는 `X-Rows-Removed-By-Security`. condition의 `gs.getUserID()` 외 `javascript:` 값은 실행 시 평가(저장 시 문법·표현식 구문만 검사, 구문 오류 422). `script_include` execute ACL은 apiName → `*` 수준
- 2026-12-16 (P-20): type `ui_page` 추가. operation은 read만, 이름은 `{page_id}` → `*`, condition은 쓸 수 없다(저장 시 400). `AclEngine.checkPage`
