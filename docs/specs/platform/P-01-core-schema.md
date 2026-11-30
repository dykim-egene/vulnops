# P-01: 코어 스키마 + 기본 레코드 (Seed / Package Loader)

> 상태: DRAFT · 마일스톤: M1 · 참조: ADR-001, ADR-004, `docs/platform/core-schema.md`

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
- [ ] 빈 DB에서 `docker compose up` → platform 스키마 생성, 기본 테넌트 `demo` 자동 프로비저닝(local 프로필)
- [ ] 테넌트 생성 시 `t_{key}` 스키마에 코어 테이블과 baseline 레코드 존재
- [ ] `sys_dictionary`에서 `name='sys_user'` 조회 시 sys_user의 모든 물리 컬럼과 1:1 일치 (스키마-딕셔너리 정합성 테스트)
- [ ] 같은 패키지 2회 적용 시 레코드 변경 없음(sys_mod_count 동일)
- [ ] 테넌트 A 스키마에서 테넌트 B 스키마 테이블 조회 불가 (DB 사용자 권한 수준)
- [ ] baseline 레코드 삭제 시도 시 거부

## 7. 범위 밖
- 런타임 DDL 엔진의 일반 기능(P-02), 로그인(P-04), Update Set UI(P-07)

## 8. 결정 로그
- 2026-11-26: 초안. 기본 레코드는 패키지 JSON으로 관리하기로 함 (ADR-004)
