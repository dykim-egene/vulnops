# P-02: 테이블/딕셔너리 관리 (상속·Choice·Reference·자동번호)

> 상태: APPROVED · 마일스톤: M2 · 참조: ADR-001, ADR-006(상속), P-01, P-03, `docs/platform/core-schema.md`, `.claude/rules/db-schema.md`

## 1. 목적
테이블과 필드를 `sys_db_object`/`sys_dictionary` **레코드로 정의하면** 물리 테이블·컬럼이 런타임 DDL로 생성되게 한다. 앱 테이블은 Flyway가 아니라 이 경로로만 만든다.

## 2. 범위 (M2)
1. 레코드 엔진(P-03) 쓰기 경로에서 `sys_db_object`/`sys_dictionary` 변경 → DDL 생성기 호출 (같은 트랜잭션, PostgreSQL 트랜잭션 DDL)
2. 테이블 상속: 테이블별 분리 + JOIN (ADR-006)
3. 필드 타입 → 물리 타입: `sys_glide_object.sql_type`
4. Choice 검증, Reference 검증·표시값, 자동번호
5. 딕셔너리 캐시 (테넌트별, 커밋 후 무효화)
6. Package Loader가 DDL이 필요한 엔트리를 적용하도록 연결 (P-01 결정 로그의 M2 이월분)

## 3. 테이블 생성
- 이름 규칙: `^[a-z][a-z0-9_]{1,79}$`, PostgreSQL 예약어·`sys_` 접두어 금지(코어 전용).
  - 앱 스코프 테이블은 `{scope}_` 접두어 필수 (예: `x_vuln_finding`). `global` 스코프 사용자 정의 테이블은 `c_` 접두어 (custom).
- `sys_db_object` insert 시 생성 DDL:
  - 표준 컬럼(sys_id, sys_created_on/by, sys_updated_on/by, sys_mod_count) — 상속 테이블은 sys_id만 (§4)
  - `is_extendable=true`인 루트 테이블: `sys_class_name` 추가
  - 메타데이터 테이블(`update_synch=true`): `sys_scope`, `sys_update_name`(생성 컬럼), `sys_policy` + protected 삭제 트리거(P-01 결정)
  - 표준 컬럼의 `sys_dictionary` 레코드를 자동 생성 (정합성 테스트 유지)
  - 테이블 레코드(element 빈 값)의 `sys_dictionary`도 자동 생성
- 소유자: 테넌트 롤 `t_{key}` (트랜잭션의 role 전환 상태에서 실행되므로 자동)
- `sys_db_object` 수정: label·number_prefix 등 메타 값만. `name`·`super_class` 변경 거부(400)
- `sys_db_object` 삭제: 행이 없고, 자식 테이블이 없고, baseline이 아닌 경우만 허용 → `DROP TABLE` + 딕셔너리 레코드 삭제. 그 외 409.

## 4. 상속 (ADR-006: 테이블별 분리 + JOIN)
- 루트 테이블: 표준 컬럼 + `sys_class_name` + 루트 필드
- 자식 테이블: `sys_id uuid PK` + 자기 필드만. 부모 행과 sys_id 공유 (물리 FK 없이 인덱스, P-01 규칙)
- `super_class`는 `is_extendable=true` 테이블만 지정 가능. 깊이 제한 5.
- 필드 이름은 상속 계층 전체(조상+자기)에서 유일. 자식에 조상과 같은 element 추가 거부. 형제 테이블 간에는 중복 허용.
- 레코드 엔진 동작(P-03):
  - 자식 테이블 insert → 루트부터 각 계층 테이블에 행 insert, `sys_class_name`=실제 테이블
  - 자식 테이블 조회 → 루트~자기 테이블 INNER JOIN
  - 부모 테이블 조회 → 부모 필드만 반환, `sys_class_name`으로 실제 클래스 확인 (하위 필드 포함 조회는 범위 밖)
  - 삭제 → 모든 계층 행 삭제
- 딕셔너리 조회 API(내부): `fieldsOf(table)` = 조상 필드 + 자기 필드, 각 필드의 소속 물리 테이블 포함

## 5. 필드 (sys_dictionary)
- element 규칙: `^[a-z][a-z0-9_]{0,79}$`, `sys_` 접두어 금지, 예약어는 인용으로 허용
- insert → `ALTER TABLE ADD COLUMN` (nullable). `default_value`가 있으면 기존 행 채운 뒤 `SET DEFAULT`. `mandatory`는 DB NOT NULL이 아니라 레코드 엔진 검증
- `internal_type` → `sys_glide_object.sql_type` (+ `max_length`는 string 계열만 `varchar(n)`)
- `reference` 타입: `uuid` + 인덱스, `reference` 값은 존재하는 테이블이어야 함
- `unique=true`: 유니크 인덱스 (생성 시 중복 데이터가 있으면 거부)
- 수정 허용: column_label, mandatory, read_only, default_value, display, active, `max_length` **증가만**, choice 목록
- 수정 거부: element, name(table), internal_type(타입 축소 금지. 확대 매핑 표는 M2 범위 밖 → 거부), reference 대상
- 삭제 = `active=false` 처리 (물리 컬럼 유지, 조회·쓰기에서 제외). 물리 삭제는 범위 밖 (expand/contract)
- 표준 컬럼·코어 테이블(baseline) 필드는 삭제·타입 변경 불가

## 6. Choice
- `internal_type=choice` 필드의 값은 해당 (table, element)의 `sys_choice` 중 `inactive=false`인 value만 허용 (400). 언어별 행 중 하나라도 `inactive`면 허용하지 않는다 (P-19)
- 상속 테이블은 자기 테이블 choice가 없으면 조상 테이블의 choice 사용
- language: M2는 `en`/`ko` 저장만, 표시값은 사용자 language → 없으면 `en`

## 7. Reference
- 쓰기 시 대상 레코드 존재 검사 (없으면 400). 삭제 시 참조 무결성 검사는 범위 밖 (M3 이후 cascade 규칙)
- 표시값: 대상 테이블의 `display=true` 필드 → 없으면 `number` → `name` → `sys_id`
- 테이블당 `display=true` 필드는 1개 (두 번째 지정 시 기존 것을 false로)

## 8. 자동번호
- `sys_number`(category=table, prefix, maximum_digits)가 있으면 insert 시 `number` 필드가 비어 있을 때 `{prefix}{0-padded}` 부여 (`sys_number_counter` 원자적 증가)
- 자식 테이블에 sys_number가 없으면 가장 가까운 조상의 규칙·카운터 사용
- `sys_db_object.number_prefix`가 있는 테이블 생성 시 `sys_number`/`sys_number_counter` 레코드와 `number` 필드(string 40, 상속받지 않은 경우만) 자동 생성

## 9. 딕셔너리 캐시
- 테넌트별 `DictionaryCache` (테이블 → 필드 목록·타입·상속 체인). 메타데이터 쓰기 트랜잭션 **커밋 후** 해당 테넌트 캐시 무효화
- 단일 서버 기준. 다중 인스턴스 무효화는 범위 밖 (M10)

## 9-1. 구현 계획 (2026-12-01 승인, M2 3단계)
1. TableMeta 상속 체인(`hierarchy`) + 조상 필드 병합, choice는 가까운 테이블 우선
2. `platform/dictionary/ddl/`: IdentifierRules, DdlGenerator(SQL 생성만), DictionaryWriteHandler(레코드 엔진 4a 단계)
3. RecordService·QuerySqlTranslator·RecordNumbering·RecordValidator 상속 지원, DDL 테이블 쓰기 차단 해제
4. 테스트: IdentifierRulesTest, DdlGeneratorTest, RuntimeDictionaryTests, 정합성 테스트 확장
- 이월: Package Loader의 DDL 엔트리(5단계), 자동 생성 딕셔너리의 캡처(4단계)

## 10. 인수 조건
- [x] Table API로 `sys_db_object` insert → 물리 테이블 생성 + 표준 컬럼 딕셔너리 자동 생성, 정합성 테스트 통과
- [x] `sys_dictionary` insert → 컬럼 추가, 기본값이 기존 행에 채워짐
- [x] `task`를 상속한 `c_incident` 생성 → insert 시 task·c_incident 양쪽에 행, `sys_class_name='c_incident'`, task 조회에 포함
- [x] 자식 테이블에 조상과 같은 element 추가 → 400
- [x] choice 필드에 목록 외 값 → 400 / reference 필드에 없는 sys_id → 400
- [x] `c_incident` insert 시 task 번호 규칙(TSK…) 자동 부여
- [x] 필드 삭제 → active=false, 물리 컬럼 유지, Table API 응답에서 제외
- [x] 잘못된 식별자(`a;drop`, 예약어 테이블명, `sys_x`) → 400
- [x] DDL 도중 오류 → 레코드·DDL 모두 롤백
- [ ] Package Loader로 새 테이블+필드 정의 패키지 적용 → 물리 테이블 생성 (M2 5단계)

## 11. 범위 밖
- 타입 확대 변경, 물리 컬럼 삭제, 부모 조회 시 하위 필드 포함, 테이블 이름 변경, 다중 인스턴스 캐시, 딕셔너리 관리 화면(M5)

## 12. 결정 로그
- 2026-12-01: 초안. 상속은 테이블별 분리 + JOIN으로 결정 (사용자 승인, ADR-006)
- 2026-12-01: spec 승인. global 사용자 정의 테이블 접두어는 `u_` 대신 `c_`로 한다 (사용자 결정)
- 2026-12-01: M2 3단계 구현 시 결정
  - 식별자 최대 63자 (PostgreSQL 식별자 한도, §3·§5의 80자에서 변경). 인덱스·트리거 이름이 63자를 넘으면 앞부분 + 해시 8자
  - baseline(protected) 테이블에 추가하는 필드는 스코프 접두어(`c_` / `{scope}_`) 필수 — 이후 코어 마이그레이션과 이름 충돌 방지
  - 생성 후 변경 불가: sys_db_object의 name·super_class·is_extendable·update_synch·number_prefix(번호 규칙은 `sys_number`를 직접 수정), sys_dictionary의 name·element·internal_type·reference
  - 상속 테이블의 update_synch는 루트와 같아야 한다
  - 기본값: 필드 추가 시 기존 행을 바인딩한 UPDATE로 채우고, DB DEFAULT는 두지 않는다 (insert 시 레코드 엔진이 딕셔너리 기본값 적용)
  - mandatory는 물리 NOT NULL로 만들지 않는다. 정합성 테스트의 mandatory=NOT NULL 비교는 baseline 테이블과 `sys_` 표준 컬럼에만 적용
  - 딕셔너리 기본값이 빈 문자열인 mandatory 필드(`sys_dictionary.element`)는 빈 값을 허용
  - 자동 생성 레코드(표준 컬럼 딕셔너리, number 필드, sys_number)는 레코드 엔진을 system 컨텍스트로 호출해 만든다 (`sys_created_by=system`). 캡처 여부는 4단계에서 결정
  - 테이블 삭제 시 그 테이블의 sys_dictionary·sys_choice·sys_number·카운터는 직접 SQL로 정리 → 2026-12-01 변경(아래)
  - 부모 테이블 경로로 삭제해도 `sys_class_name`의 실제 클래스 계층 전체를 지운다
  - 물리 테이블·컬럼이 이미 있으면 system 컨텍스트는 DDL을 건너뛴다 (코어 자기 기술 패키지 — 5단계 Package Loader 전환 대비), 사용자 요청은 400
- 2026-12-01: 테이블 삭제 시 부속 메타데이터(sys_dictionary·sys_choice·sys_number)는 레코드 엔진(system 컨텍스트)으로 삭제한다. 직접 SQL로 지우면 Update Set에 INSERT_OR_UPDATE 엔트리가 남아 이관 시 고아 딕셔너리가 생기고 감사도 누락된다 (M2 스모크 테스트에서 발견). 테이블 레코드가 이미 없는 sys_dictionary 삭제는 비활성 처리 대신 실제 삭제. 운영 데이터인 sys_number_counter만 직접 SQL
- 2026-12-02: M5.1에서 `sys_dictionary.attributes`(string 1000, 허용 키 `dependent`/`widget`/`script_api`, 그 외 400) 추가. 상세는 P-08 §4.
