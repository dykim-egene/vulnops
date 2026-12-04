# P-03: 레코드 엔진 + Encoded Query + Table API

> 상태: APPROVED · 마일스톤: M2 · 참조: ADR-001, ADR-006, P-02, P-04, P-07 §3, P-10 §2, `server/CLAUDE.md`(쓰기 경로), `.claude/rules/api-contract.md`

## 1. 목적
모든 테이블 데이터 읽기·쓰기가 지나는 **단일 경로**(`RecordService`)를 만들고, 이를 Table API로 노출한다. 이후 ACL·BR·감사(M3)는 이 경로의 단계로 끼워 넣는다.

## 2. 범위 (M2)
- `RecordService` (읽기·쓰기), 실행 컨텍스트, 쓰기 경로 단계 인터페이스
- 딕셔너리 검증 (타입·mandatory·read_only·max_length·choice·reference·unique)
- Encoded Query 파서 → SQL 빌더 (식별자 화이트리스트, 값 바인딩)
- Table API: CRUD + 목록 쿼리 (P-10 §2 중 아래 §7 범위)
- Update Set 캡처 단계 연결 (P-07 §3)
- 코어 `sys_` 쓰기(Package Loader 제외)를 RecordService로 전환

## 3. 실행 컨텍스트
- `RecordContext(tenantKey, userSysId, userName, roles, system)` — 요청 스코프. tenant는 JWT에서만 (P-04)
- `system=true`는 서버 내부 전용(로그인 처리, Package Loader, 기동 작업). 외부 입력·스크립트로 만들 수 없음. `sys_*_by` = `system`
- 모든 호출은 `TenantJdbc` 트랜잭션 안에서 실행 (role/search_path SET LOCAL, P-01)

## 4. RecordService API
```java
Optional<RecordData> get(String table, UUID sysId, ReadOptions opts);
QueryResult query(String table, EncodedQuery q, ReadOptions opts);   // rows + totalCount
long count(String table, EncodedQuery q);
RecordData insert(String table, RecordData values);
RecordData update(String table, UUID sysId, RecordData changes, Integer expectedModCount); // null = 검사 안 함
void delete(String table, UUID sysId, Integer expectedModCount);
```
- `ReadOptions`: fields, limit(기본 20, 최대 1000), offset, displayValue(false/true/all)
- `RecordData`: 딕셔너리 타입을 아는 값 컨테이너. 입력은 JSON 문자열/숫자/불리언 → 타입 변환, 실패 시 400 + 필드 오류

## 5. 쓰기 경로 (server/CLAUDE.md 순서, 변경 금지)
| 단계 | M2 구현 | 이후 |
|---|---|---|
| 1. ACL | `AccessEvaluator` 임시 구현: `system` 또는 `admin` Role만 허용, 그 외 403 (baseline `*.*` admin 규칙과 같음) | M3: P-05 엔진으로 교체 |
| 2. BR before | `BusinessRuleRunner` 인터페이스, no-op | M3: P-06 |
| 3. 딕셔너리 검증 | 구현 (아래) | M3: Data Policy |
| 4. 저장 | 구현. insert: sys_id(UUID v7)·표준 컬럼·자동번호·상속 계층 행. update: 변경 필드만, `sys_mod_count+1`, 변경 없으면 저장 생략 | |
| (4a) DDL | `sys_db_object`/`sys_dictionary`면 P-02 DDL 생성기 | |
| 5. 감사 | `AuditWriter` 인터페이스, no-op | M3: P-11 |
| 6. Update Set 캡처 | 구현 (§8) | |
| 7. BR after | no-op | M3 |
| 8. 커밋 후 | 딕셔너리 캐시 무효화 | M3: BR async |
- 검증 실패·ACL 거부 시 트랜잭션 롤백, 이후 단계 실행 안 함
- 낙관적 락: `UPDATE … WHERE sys_id=? AND sys_mod_count=?` 0건 → 409 `MOD_COUNT_CONFLICT`
- 표준 컬럼(sys_id, sys_created_*, sys_updated_*, sys_mod_count, sys_class_name, sys_update_name)은 입력 무시 (insert 시 sys_id만 지정 허용 — 패키지·이관용, 형식 검사)

### 딕셔너리 검증
- 알 수 없는 필드·비활성 필드 → 400 (무시하지 않음)
- mandatory 누락(insert) / null로 변경(update) → 400
- read_only 필드 변경 → 400 (`system` 컨텍스트 예외)
- string 계열 max_length 초과, 타입 변환 실패, choice·reference (P-02 §6·7), unique 위반(DB 제약 → 400 변환)
- 오류는 한 번에 모아 `errors: [{field, message}]`로 반환

## 6. Encoded Query
### 문법
- 조건 구분 `^`, OR `^OR`(바로 앞 조건과 OR), 새 쿼리 묶음 `^NQ`(전체 OR)
- 조건: `{field}{operator}{value}`, 정렬: `ORDERBY{field}` / `ORDERBYDESC{field}`
- 값 안의 `^`는 `^^`로 이스케이프
- 필드: 딕셔너리 element, reference dot-walk `assigned_to.name` (최대 3단계, LEFT JOIN)
### 허용 연산자 (화이트리스트, 그 외 400)
`=`, `!=`, `<`, `<=`, `>`, `>=`, `IN`, `NOT IN`, `STARTSWITH`, `ENDSWITH`, `LIKE`(포함), `NOT LIKE`, `ISEMPTY`, `ISNOTEMPTY`, `BETWEEN`(`a@b`), `SAMEAS`/`NSAMEAS`(필드 비교), `ANYTHING`
- 파서는 연산자를 긴 것부터 매칭 (`NOT IN` > `IN`, `<=` > `<`)
- 값은 필드 타입으로 변환해서 바인딩. LIKE 계열은 `%`/`_` 이스케이프
- 날짜 상대값(`javascript:` 등)은 M2 범위 밖 → 400. M6(2026-12-04)부터 Table API `query`는 `javascript:gs.getUserID()`·`javascript:gs.nowDateTime()` 토큰만 값으로 치환 (결정 로그)
- 파싱 결과는 AST(`EncodedQuery`) → 다시 문자열로 직렬화 가능 (리스트 필터 UI·저장용)
- 기본 정렬 없음 → `sys_id`로 안정 정렬 보조

## 7. Table API (M2 범위)
| Method | Path | 비고 |
|---|---|---|
| GET | /api/v1/table/{table} | `query`, `fields`, `limit`, `offset`, `display_value`, `exclude_reference_link` |
| GET | /api/v1/table/{table}/{sys_id} | |
| POST | /api/v1/table/{table} | 201 + Location |
| PATCH | /api/v1/table/{table}/{sys_id} | `If-Match: "{sys_mod_count}"` 선택 |
| PUT | /api/v1/table/{table}/{sys_id} | 누락 필드는 null(기본값 아님), mandatory 규칙 적용 |
| DELETE | /api/v1/table/{table}/{sys_id} | 204, `If-Match` 선택 |
- 응답 `{result}`, 목록 헤더 `X-Total-Count`, `Link`(next/prev), 단건 `ETag: "{sys_mod_count}"`
- 에러: RFC 9457 + `code` (api-contract.md). 없는 테이블 404 `TABLE_NOT_FOUND`, 없는 레코드 404
- 참조 필드 `display_value=all` → `{value, display_value, link}`
- 시간 ISO-8601 UTC
- M2 범위 밖: `/api/v1/stats`, `/api/v1/openapi`, `/api/v1/batch`, `view` 파라미터 → M5/M7

## 8. Update Set 캡처 (P-07 §3 구현)
- 대상: 쓰기 대상 테이블(상속 시 실제 클래스)의 `sys_db_object.update_synch=true`
- 같은 트랜잭션 안에서 `sys_update_entry` upsert(키: update_set + `sys_update_name`, `sequence` 증가) + `sys_update_version` insert
- payload: 변경 후 레코드 전체(표준 컬럼 포함, 딕셔너리 값 형식). DELETE는 삭제 직전 payload
- 현재 세트: `sys_user_preference(user, name='sys_update_set')` → 없으면 레코드 스코프의 `Default` 세트(없으면 생성)
- 레코드 `sys_scope` ≠ 세트 `application` → 400 `UPDATE_SET_SCOPE_MISMATCH`. 세트 state가 in_progress가 아니면 400 `UPDATE_SET_NOT_IN_PROGRESS`
- 캡처 제외: `system` 컨텍스트 중 Package Loader 적용(`captureMode=NONE`), `sys_update_set`/`sys_update_entry`/`sys_update_version` 자체
- 캡처 레코드는 Update Set 엔진 내부 쓰기로 기록(재귀 캡처 없음, 감사 테이블 예외와 같은 취급)
- API: `GET/PUT /api/v1/updateset/current` `{sysId}` (P-07 §6 중 M2분)

## 9. 기존 코드 전환
- Package Loader: `BootstrapRecordWriter` → RecordService(`system`, `captureMode=NONE`, ACL·BR 생략, 검증·DDL 수행). baseline protected·멱등 규칙(P-01)은 유지. 첫 마이그레이션 직후 코어 테이블 부트스트랩 단계만 기존 경로 유지
- `TenantAdminInitializer`: 초기 admin 생성을 RecordService(`system`)로
- P-04 인증의 임시 직접 SQL: `AuthUserRepository`(로그인 기록), `UserSessionRepository` → RecordService(`system`). 로그인 기록이 sys_mod_count를 올릴지 이때 결정

## 9-1. 구현 계획 (2026-12-01 승인)
M2 5단계 중 2단계(코어 테이블 대상). 1단계 P-04 인증 완료, 3단계 P-02 DDL·상속, 4단계 Update Set 캡처, 5단계 Package Loader·로그인 기록 전환.
1. `common/ApiException`에 `errors[{field,message}]`
2. `platform/dictionary/`: DictionaryService(테넌트별 캐시, 커밋 후 무효화), TableMeta, FieldMeta, FieldType
3. `platform/record/`: RecordContext, RecordData, ValueConverter, RecordService(쓰기 경로 8단계), AccessEvaluator(admin/system), BusinessRuleRunner·AuditWriter·UpdateSetCapture(no-op), RecordValidator, RecordNumbering, DisplayValueResolver, SqlBuilder
4. `platform/record/query/`: EncodedQueryParser → EncodedQuery(AST, 직렬화 가능), Operator, QuerySqlTranslator(dot-walk 3단계 LEFT JOIN)
5. `platform/rest/`: TableApiController, RecordJsonMapper
6. 테스트: EncodedQueryParserTest, QuerySqlTranslatorTest, RecordServiceTests, TableApiTests
- 이 단계 제한: `sys_db_object`/`sys_dictionary` 쓰기는 3단계 전까지 400 `DDL_NOT_SUPPORTED_YET`

## 10. 인수 조건
- [x] Table API로 사용자 정의 테이블 생성(P-02) → 같은 테이블에 레코드 CRUD 가능 (ROADMAP M2 완료 기준)
- [x] 메타데이터(`sys_dictionary`) 변경 → 현재 Update Set에 엔트리 1건, 3번 수정해도 1건(최종 payload) + 버전 3건
- [x] 업무 테이블 레코드 변경 → 엔트리 없음
- [x] complete 세트·스코프 불일치 → 400, 레코드 저장도 롤백
- [x] If-Match 불일치 → 409
- [x] admin이 아닌 사용자 → 403 (M2 임시 ACL)
- [x] Encoded Query: 연산자별 단위 테스트, `^OR`/`^NQ`/정렬/dot-walk, 허용 외 연산자·없는 필드·`sys_id;drop` → 400
- [x] SQL 인젝션 시도(테이블명·필드명·정렬·값) 차단 테스트
- [x] 테넌트 A 토큰으로 테넌트 B 데이터 접근 불가 (Table API 수준)
- [x] 상속 테이블 CRUD (P-02 인수 조건과 공유)
- [x] Package Loader 전환 후 P-01 인수 조건 테스트 전부 통과

## 11. 범위 밖
- ACL·BR·감사 실제 구현(M3), 집계·OpenAPI·batch API, 상대 날짜 쿼리, 부모 조회 시 하위 필드

## 12. 결정 로그
- 2026-12-01: 초안. M2 ACL은 admin/system만 허용하는 임시 구현, 쓰기 경로의 BR·감사는 no-op 인터페이스로 자리만 둔다. Table API의 stats/openapi/batch는 M2 범위에서 뺀다 (P-10 결정 로그에도 기록)
- 2026-12-01: spec 승인 (사용자)
- 2026-12-01: 5단계(Package Loader·로그인 기록 전환) 구현 시 결정 (사용자 승인: 권장안)
  - `baseline-core`는 항상 부트스트랩 경로(`BootstrapRecordWriter`). 딕셔너리 자신을 정의하므로 업그레이드 때도 Flyway 스키마 설명 방식 유지. 적용 후 딕셔너리 캐시를 커밋 후 비운다
  - 나머지 패키지는 `RecordPackageWriter` → RecordService(`RecordContext.packageLoader`: system, 작성자 `system:package`, `captureMode=NONE`). 검증·런타임 DDL 수행, 멱등(UNCHANGED = sys_mod_count 그대로)·tenant-modified skip 규칙 유지
  - `sys_policy` 입력은 packageLoader 컨텍스트만 허용 (`packageApply` 플래그)
  - 레코드 엔진 경로의 적용 순서: 기존 순서에 참조 순서를 더함(패키지 안에서 참조되는 테이블 먼저, 순환 시 기존 순서). 예: `sys_security_acl_role`은 `sys_user_role` 뒤
  - `sys_package_history` 기록은 패키지 엔진 자체 로그라 직접 SQL 유지. 적용 순서 판단은 `sequence`(DB 시퀀스) — 시계 역행 시 `applied_on` 순서가 뒤집혀 테스트가 간헐 실패하던 문제 수정
  - 로그인 기록(실패 횟수·잠금·마지막 로그인)·세션 insert/회전/폐기는 RecordService(system, 작성자 `system:auth`). 로그인 기록도 sys_mod_count를 올린다 (관리자 편집 중 로그인 시 409 가능 — 수용)
  - 인증 읽기(비밀번호 해시, refresh 해시 FOR UPDATE)는 인증 내부 예외로 직접 SQL 유지: 레코드 엔진은 비밀 필드를 읽지 않고 행 잠금을 제공하지 않음
  - `TenantAdminInitializer`: RecordService(system, `system:provisioner`), 비밀번호 해시는 엔진(password 타입)이 생성
  - 남은 과제(M4/M6): 앱 패키지가 새 테이블과 표준 필드 딕셔너리를 함께 담으면, 테이블 생성 시 자동 생성된 표준 필드(임의 sys_id)와 겹친다. 상속 테이블의 부모 선적용 순서도 M6에서 확인. 패키지 적용 시 BR 생략 플래그는 M3
- 2026-12-01: 4단계(Update Set 캡처) 구현 시 결정
  - 코어 테이블 추가: `sys_user_preference`(user+name unique), `sys_update_version`(name, table_name, target_sys_id, action, payload, `source`=Update Set 참조). baseline-core 1.2.0
  - `sys_update_entry`는 (update_set, name) unique로 upsert. `sequence`는 테넌트별 DB 시퀀스 `sys_update_entry_sequence_seq`(테넌트 안 전체 순서). upsert 시 `base_mod_count`는 처음 값 유지(이 세트에서 처음 바꾸기 직전 sys_mod_count, insert는 null) — M4 충돌 감지 기준
  - 스코프별 `Default` 세트는 부분 unique index로 1개. 캡처 시 없으면 자동 생성, `GET current`는 만들지 않음(없으면 `sysId: null`)
  - `sys_scope` 컬럼이 없는 update_synch 테이블은 global 스코프로 본다. 세트 `application`이 null이면 global
  - 버전은 insert 포함 변경마다 1건 (insert 후 3번 수정 → 버전 4건)
  - payload에서 비밀 타입(password 등) 필드 제외
  - 부모 테이블로 수정해도 실제 클래스로 다시 읽어 payload 생성
  - 사용자 작업에 딸린 내부 쓰기(테이블 생성 시 표준 필드 딕셔너리, display 해제)는 `RecordContext.elevated()`(system 권한 + 사용자·captureMode 유지)로 실행해 같은 세트에 사용자 이름으로 기록. 자동 생성 딕셔너리의 `sys_scope`는 테이블 스코프를 따른다
  - `RecordContext.captureMode`(CURRENT/NONE) 추가. NONE은 5단계 Package Loader 전환에서 사용
  - `PUT /api/v1/updateset/current`: in_progress 세트만(아니면 400 `UPDATE_SET_NOT_IN_PROGRESS`, 없으면 404 `UPDATE_SET_NOT_FOUND`). 기본설정은 system 권한으로 저장(M2 임시 ACL이 admin만 허용하므로)
  - OpenAPI 어노테이션: springdoc 의존성이 아직 없어 M7(P-10 OpenAPI)로 미룸
- 2026-12-01: 2단계(코어 테이블 대상) 구현 시 결정
  - `RecordService` 메서드는 `RecordContext`를 첫 인자로 받고, 입력은 JSON 값 Map → `RecordValidator.convertInput`이 딕셔너리 타입으로 변환
  - choice 검증·표시값 대상 = internal_type `choice` 또는 활성 `sys_choice`가 있는 필드(예: integer `task.priority`). 목록이 정의되지 않은 choice 필드는 값을 제한하지 않음. `sys_choice` 변경도 딕셔너리 캐시 무효화 대상
  - `password` 타입: 읽기 응답·쿼리·`fields`에서 제외, 쓰기는 Argon2id 해시로 저장. `password2`(암호화)는 M7 전까지 쓰기 400
  - `json` 타입: 쿼리는 ISEMPTY/ISNOTEMPTY/ANYTHING만, 정렬 불가
  - read_only는 insert·update 모두 적용 (system 컨텍스트 제외)
  - 서버 관리 테이블(`sys_user_session`, `sys_package_history`, `sys_number_counter`)은 system 컨텍스트만 쓰기 → 403 `SYSTEM_MANAGED`. baseline protected 삭제 → 403 `PROTECTED_RECORD`
  - 쿼리 의미: LIKE 계열은 대소문자 무시(ILIKE), `!=`는 null 포함(`IS DISTINCT FROM`), `field=`(빈 값)은 ISEMPTY. string 필드의 ISEMPTY는 null과 `''` 모두
  - 쿼리 한도: 8000자, 조건 100개, IN 1000개. `limit` 1000 초과는 1000으로 맞춤
  - Table API 값은 타입 그대로의 JSON (숫자·불리언), 시간은 ISO-8601 UTC(`Z`)
  - choice 표시값 언어: 시스템 속성 `vulnops.sys.default_language` → `en` → 값 (사용자별 언어는 P-17)
  - 경로에 `;` 등이 들어간 요청은 Spring Security HttpFirewall이 400으로 먼저 거부
- 2026-12-04 (M6, A-01): Table API 목록 `query`의 동적 값. 메뉴 필터(내 할당·기한 초과)에 필요해 추가한다. 사용자가 보낸 쿼리를 스크립트로 평가하면 인증 사용자 누구나 서버 스크립트를 실행할 수 있게 되므로(스크립트 실행은 admin·script_admin 한정) **허용 토큰 치환**만 한다: `javascript:gs.getUserID()` → 실행 사용자 sys_id(없으면 nil UUID), `javascript:gs.nowDateTime()` → 현재 UTC(초 단위 ISO-8601). 그 밖의 `javascript:` → 400 `INVALID_QUERY`. 구현 `record/query/QueryDynamicValues` (TableApiController 목록). ACL·BR condition은 기존대로 스크립트 평가(P-06)
