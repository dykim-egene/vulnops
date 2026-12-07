# P-01: 코어 스키마 + 기본 레코드 (Seed / Package Loader)

> 상태: APPROVED (구현 완료) · 마일스톤: M1 · 참조: ADR-001, ADR-004, `docs/platform/core-schema.md`

## 1. 목적
플랫폼이 동작하는 데 필요한 `sys_` 물리 테이블을 만들고, 새 테넌트에 기본 레코드를 채운다. 이후 모든 기능은 이 테이블 위의 레코드로 정의된다.

## 2. 범위
1. Flyway 마이그레이션 (테넌트 스키마용): `core-schema.md`의 M1 표시 테이블 + `sys_update_set`/`sys_update_entry` + `task`
2. `platform` 스키마 마이그레이션: `platform_tenant`(tenant_key, name, status, schema_name, created_on), `platform_operator`
3. **테넌트 프로비저너**: 테넌트 생성 → 스키마 생성 → 테넌트 마이그레이션 실행 → baseline 패키지 적용 → 초기 admin 생성
4. **Package Loader**: `classpath:packages/*.json`을 의존 순서대로 적용, 적용 이력은 `sys_package_history`(package, version, checksum, applied_on)에 기록
5. baseline 패키지 내용
   - `global` 스코프 레코드
   - 코어 테이블 전부의 `sys_db_object` + `sys_dictionary` (자기 기술)
   - `sys_glide_object` 필드 타입
   - Role: `admin`, `security_admin`(elevated), `itil`(업무 사용자), `rest_api_explorer`, `import_admin`, `script_admin`
   - System Property 기본값 (`glide.ui.session_timeout`, `glide.sys.date_format` 등 이름은 플랫폼 고유로)
   - `sys_number`: task=TSK
   - 기본 ACL: `*.*` 는 admin만, 코어 메타데이터 테이블 쓰기는 admin만

## 3. 규칙
- Flyway 파일명: `server/src/main/resources/db/migration/tenant/V{yyyyMMddHHmm}__{설명}.sql`, `…/platform/V…`
- 머지된 마이그레이션은 수정 금지. Flyway에는 **코어 sys_ 테이블 DDL만** 넣는다. 앱 테이블 DDL 금지.
- 기본 레코드를 SQL INSERT로 넣지 않는다. 반드시 패키지 JSON으로 (ADR-004).
- baseline 레코드의 `sys_id`는 고정값(패키지 안에 명시)이어야 한다. 환경 간 동일성 보장.
- baseline 레코드는 `sys_policy=protected`: 테넌트가 수정 가능하되 삭제 불가, 업그레이드 시 테넌트 수정분은 건너뛰고 경고(skipped) 기록.
- 패키지 재적용은 멱등: 같은 checksum이면 건너뜀.

## 4. 패키지 JSON 형식 (Update Set과 공용)
```json
{
  "manifest": {
    "name": "baseline-core", "scope": "global", "version": "1.0.0",
    "type": "baseline", "dependsOn": [], "createdOn": "2026-11-26T00:00:00Z",
    "checksum": "sha256:…"
  },
  "entries": [
    { "table": "sys_db_object", "sysId": "0193…", "action": "INSERT_OR_UPDATE",
      "baseModCount": null,
      "payload": { "name": "task", "label": "Task", "is_extendable": true, "number_prefix": "TSK", "update_synch": true } },
    { "table": "sys_dictionary", "sysId": "0193…", "action": "INSERT_OR_UPDATE",
      "payload": { "name": "task", "element": "short_description", "internal_type": "string", "max_length": 160, "mandatory": true } }
  ]
}
```
- 적용 순서: `sys_scope` → `sys_glide_object` → `sys_db_object` → `sys_dictionary`(DDL 발생) → `sys_choice` → 그 외 (엔진이 정렬, 파일 순서에 의존하지 않음)

## 5. API (운영자 전용, platform 스키마)
| Method | Path | 설명 |
|---|---|---|
| POST | /api/platform/tenants | 테넌트 생성(프로비저닝) |
| GET | /api/platform/tenants/{key} | 상태 조회 |
| POST | /api/platform/tenants/{key}/packages/apply | 패키지 재적용 |

## 6. 인수 조건
- [x] 빈 DB에서 `docker compose up` → platform 스키마 생성, 기본 테넌트 `demo` 자동 프로비저닝(local 프로필) — 수동 확인 + `TenantProvisioningTests`
- [x] 테넌트 생성 시 `t_{key}` 스키마에 코어 테이블과 baseline 레코드 존재 — `TenantProvisioningTests`
- [x] `sys_dictionary`에서 `name='sys_user'` 조회 시 sys_user의 모든 물리 컬럼과 1:1 일치 — `SchemaDictionaryConsistencyTests` (코어 테이블 전부·타입·길이·mandatory까지 검사)
- [x] 같은 패키지 2회 적용 시 레코드 변경 없음(sys_mod_count 동일) — `PackageLoaderTests`
- [x] 테넌트 A 스키마에서 테넌트 B 스키마 테이블 조회 불가 (DB 사용자 권한 수준) — `TenantIsolationTests`
- [x] baseline 레코드 삭제 시도 시 거부 — `PackageLoaderTests` (DB 트리거)

## 7. 범위 밖
- 런타임 DDL 엔진의 일반 기능(P-02), 로그인(P-04), Update Set UI(P-07)

## 8. 결정 로그
- 2026-11-26: 초안. 기본 레코드는 패키지 JSON으로 관리하기로 함 (ADR-004)
- 2026-11-30: 구현 시 결정 (사용자 승인)
  - **테넌트 격리**: 테넌트마다 NOLOGIN 롤 `t_{key}`가 같은 이름의 스키마와 객체를 소유. 앱 DB 사용자는 `SET` 권한만(INHERIT FALSE). 테넌트 작업은 트랜잭션 안에서 `set_config('role'/'search_path', …, true)`(= SET LOCAL)로 전환 → 커밋·롤백 시 자동 원복. 테넌트 Flyway도 테넌트 롤로 실행(전용 비풀 커넥션).
    - 한계: PostgreSQL의 `SET ROLE` 권한은 세션 사용자 기준이라, 테넌트 트랜잭션 안에서 임의 SQL이 실행되면 다른 테넌트 롤로 바꿀 수 있다. DB 롤 격리는 잘못 만든 SQL의 교차 스키마 참조를 막는 장치이고, 임의 SQL 차단은 레코드 엔진(식별자 화이트리스트)·스크립트 샌드박스의 책임이다.
  - **비밀번호 해시**: Argon2id (`Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8`), `org.bouncycastle:bcprov-jdk18on` 추가.
  - **번호 카운터 분리**: `sys_number`(category, prefix, maximum_digits: 메타데이터) + `sys_number_counter`(category, number: 운영 데이터, 캡처 안 함). 카운터 증가가 Update Set에 쌓이거나 패키지 재적용으로 되돌아가는 문제 방지.
  - **운영자 API**: M1에 구현, `/api/platform/**`는 `ROLE_PLATFORM_OPERATOR`만. 실제 운영자 로그인은 P-04에서 연결.
  - **Package Loader 쓰기 경로**: M1에는 RecordService가 없으므로 부트스트랩 예외(server/CLAUDE.md)로 직접 SQL. 식별자는 테넌트 스키마의 information_schema로 화이트리스트, 값은 모두 바인딩. DDL이 필요한 `sys_db_object`/`sys_dictionary` 엔트리(물리 테이블·컬럼 없음)는 거부 → P-02에서 지원. DELETE 엔트리는 P-07에서 지원.
  - 2026-12-01 (M2, P-03 §9): 위 직접 SQL 경로는 `baseline-core`에만 남기고 나머지 패키지는 RecordService(검증·런타임 DDL, Update Set 캡처 없음)로 쓴다. 상세는 P-03 결정 로그
  - **멱등성**: 같은 checksum이면 패키지 전체 건너뜀. checksum이 달라도 값이 같은 레코드는 갱신하지 않음(`ROW(...) IS DISTINCT FROM ROW(...)` 조건부 UPDATE) → sys_mod_count 유지.
  - **테넌트 수정 감지**: protected 레코드의 `sys_updated_by`가 `system:package`가 아니면 테넌트 수정분으로 보고 skip, `sys_package_history.entries_skipped`(jsonb)에 기록, 경고 로그. 번역 테이블은 같은 언어·키의 레코드를 테넌트가 먼저 만든 경우에도 skip (P-19 §5).
  - **baseline 삭제 거부**: 메타데이터 테이블에 `BEFORE DELETE` 트리거(`sys_prevent_protected_delete`, SQLSTATE 23001). P-02가 런타임으로 만드는 메타데이터 테이블에도 같은 트리거를 붙여야 한다.
  - **체크섬**: `manifest.checksum`을 뺀 문서를 키 정렬·공백 없는 JSON으로 직렬화한 SHA-256. 앱 JsonMapper 설정과 무관한 전용 mapper 사용. `./gradlew packageChecksum`이 entries 정렬 + checksum 재계산.
  - **sys_update_name**: `'{table}_' || sys_id` 생성 컬럼(STORED)으로 구현해 불일치 불가.
  - **참조 컬럼**: 물리 FK 없이 인덱스만 (런타임 테이블과 같은 규칙, 무결성은 레코드 엔진에서).
  - **baseline 패키지 3개**: `baseline-core`(스코프·필드 타입·테이블·딕셔너리·choice), `baseline-security`(Role·ACL, core 의존), `baseline-system`(시스템 속성·번호, core 의존). 시스템 속성 이름은 `vulnops.*`.
  - **기본 테넌트**: local 프로필에서 `demo`, 초기 admin 비밀번호는 `VULNOPS_BOOTSTRAP_ADMIN_PASSWORD`(.env). 기동 시 active 테넌트 전부 업그레이드(코어 마이그레이션 + 변경된 패키지).
