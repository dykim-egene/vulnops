# P-11: 감사 이력, Journal, 첨부파일

> 상태: DONE §A (M3) · §B·§C TODO (M8) · 마일스톤: M3(감사), M8(Journal·첨부) · 참조: P-03 §5(쓰기 경로 5단계), P-04 §8(elevate·impersonate 감사), P-05(ACL), `docs/platform/core-schema.md`, `.claude/rules/security.md`

## 1. 목적
레코드 엔진(`RecordService`)을 지나는 모든 변경을 `sys_audit`에 **필드 단위**로 기록한다. 업무 데이터는 soft delete가 없으므로, 삭제된 레코드는 감사 레코드로만 남는다. M2의 `AuditWriter.NoOp`을 교체한다.

---
## §A 감사 (M3)

### A.1 스키마 (Flyway, 테넌트 스키마 — expand only)
- 새 테이블 `sys_audit` (표준 컬럼 + 아래)
  | 컬럼 | 타입 | 설명 |
  |---|---|---|
  | tablename | varchar(80) | 실제 저장 테이블 (상속 시 자식 테이블 이름) |
  | documentkey | uuid | 대상 레코드 sys_id |
  | fieldname | varchar(80) | 필드 이름. 삭제 스냅샷은 `DELETED`, 세션 이벤트는 A.6 |
  | oldvalue / newvalue | varchar(무제한) | 저장 형식 문자열 (reference=sys_id, 날짜=ISO-8601 UTC). 표시값은 조회 시 계산 |
  | "user" | varchar(100) | 변경 주체 `user_name` (system 컨텍스트는 `system`) |
  | reason | varchar(255) | impersonate 시 `impersonated by {원래 user_name}`, 그 외 null |
  | record_checkpoint | integer | 변경 후 대상 레코드의 `sys_mod_count` (insert=0, delete=삭제 전+1, 이벤트=0) |
  | operation | varchar(10) | `insert` / `update` / `delete` / `event` |
- 인덱스: `(tablename, documentkey, sys_created_on)`, `(sys_created_on)`
- `sys_db_object.no_audit boolean default false` 컬럼 추가 (+ `sys_dictionary` 레코드)
- baseline-core 1.4.0에 `sys_audit` 자기 기술 레코드(`sys_db_object` update_synch=false·no_audit=true, `sys_dictionary`) 추가, baseline-security 1.2.0에 read ACL 추가

### A.2 기록 규칙 (쓰기 경로 5단계, 같은 트랜잭션)
| 작업 | 기록 |
|---|---|
| insert | 값이 있는 필드마다 1행 (oldvalue=null) |
| update | 실제로 값이 바뀐 필드마다 1행. 바뀐 필드가 없으면 기록 없음 |
| delete | `fieldname=DELETED` 1행, oldvalue = 레코드 전체 JSON 스냅샷(저장 형식) |
- 표준 컬럼(`FieldMeta.SYSTEM_FIELDS`: `sys_id`, `sys_created_*`, `sys_updated_*`, `sys_mod_count`, `sys_class_name`, `sys_update_name`, `sys_policy`)은 기록하지 않는다 (삭제 스냅샷에는 포함)
- 비밀 타입(`password`, `password2`) 필드: 값 대신 `********` (변경 사실만 남김). 삭제 스냅샷에서는 제외
- 기록 제외 테이블: `no_audit=true`인 테이블. baseline에서 `sys_audit`, `sys_update_entry`, `sys_update_version`, `sys_user_session`, `sys_package_history`, `sys_number_counter`를 `no_audit=true`로 설정 (`sys_remote_update_set`·`sys_update_preview_problem`은 P-07에서 만들 때 설정)
- 제외 컨텍스트: `RecordContext.packageApply=true`(Package Loader 적용 — 패키지 이력이 대신함). 그 외 system 컨텍스트는 기록(`user=system`)
- ACL 거부·검증 실패로 롤백되면 감사도 남지 않는다 (같은 트랜잭션)
- 감사 쓰기는 `AuditWriter` 내부 JDBC 배치 insert (레코드 엔진 재귀 없음 — Update Set 캡처와 같은 예외 취급). 값은 항상 바인딩

### A.3 sys_audit 보호
- 레코드 엔진이 `sys_audit`에 대한 create/write/delete를 **system 컨텍스트 포함 항상 거부** (403 `ACCESS_DENIED`) — ACL과 무관한 엔진 규칙
- read: baseline-security에 `sys_audit` read 규칙 (Role `admin`) 추가. Table API 목록/단건 조회 가능

### A.4 이력 API
- `GET /api/v1/audit/{table}/{sys_id}?limit=&offset=` (Table API와 같은 이름·상한, 그룹 단위 페이징)
  - 대상 레코드 read ACL을 통과해야 함. 실패 → 404. 삭제된 레코드는 `sys_audit` read ACL(admin)로 판단
  - field read ACL에서 거부된 필드의 행은 제외
  - 부모 테이블 이름으로 조회해도 하위 테이블(실제 클래스)로 남은 감사를 포함
  - 응답: 최신순 그룹 `[{checkpoint, operation, user, reason, sys_created_on, changes:[{field, label, old, new, old_display, new_display}]}]`
  - display value: reference·choice는 현재 시점 기준으로 계산(참조가 삭제됐으면 sys_id 그대로)
- 히스토리 UI는 M5 범용 폼에서 (이 spec 범위 밖)

### A.5 성능
- 한 저장의 행들은 단일 배치 insert. 대량 쓰기(Import Set 등) 최적화는 P-14에서 재검토
- 보존 기간·정리 작업은 P-12(Scheduled Job)

### A.6 세션 이벤트 (P-04 §8 연결)
- elevate 활성화·해제, impersonate 시작·종료를 `sys_audit`에 기록 (`operation=event`, `tablename=sys_user_session`, `documentkey`=세션 sys_id)
  - elevate: `fieldname=elevated_roles`, old/new = 쉼표 구분 Role 이름
  - impersonate: `fieldname=impersonating`, old/new = 대상 `user_name`, `user` = 원래 사용자
- 기존 INFO 로그는 유지 (tenant·user_name만)

### A.7 인수 조건
- [x] 레코드 insert → 값 있는 필드마다 감사 행, 표준 컬럼 제외, record_checkpoint=0 (insert 시 sys_mod_count=0)
- [x] update에서 바뀐 필드만 기록, 같은 값 PATCH는 기록 없음
- [x] delete → `DELETED` 스냅샷 1행, 스냅샷으로 원래 값 확인 가능
- [x] password 필드 변경 → `********`
- [x] no_audit 테이블·Package Loader 적용은 기록 없음
- [x] ACL 거부(403)·검증 실패 → 감사 없음
- [x] impersonate 중 변경 → `user`=대상 사용자, `reason=impersonated by {admin}`
- [x] Table API로 sys_audit 쓰기 → 403 (admin·elevated 포함), admin read 가능, 일반 사용자 read 불가
- [x] 이력 API: 대상 read 거부 → 404, 거부 필드 행 제외, 체크포인트별 그룹
- [x] elevate/impersonate 시작·종료가 sys_audit에 남음 (P-04 §8 미완 체크 해소)
- [x] 테넌트 A 감사가 테넌트 B에서 보이지 않음

---
## §B Journal (M8) — TODO
작업노트/댓글(`sys_journal_field`), journal 필드 타입. M8 착수 시 작성.

## §C 첨부파일 (M8) — TODO
`sys_attachment`, 저장소, 업로드 제한(확장자+MIME+크기). M8 착수 시 작성.

## 9. 범위 밖 (M3)
- 히스토리 UI(M5), 감사 보존·정리(P-12), 삭제 레코드 복원 UI(M8 이후), 조회(read) 감사

## 10. 결정 로그
- 2026-12-01: §A 초안. 필드 단위 기록, delete는 JSON 스냅샷 1행, Package Loader 적용은 제외, sys_audit은 엔진 규칙으로 쓰기 불가
- 2026-12-01: §A spec 승인 (사용자). delete는 JSON 스냅샷 1행, Package Loader 적용은 감사 제외, sys_audit 쓰기는 엔진 규칙으로 항상 거부(system 포함)
- 2026-12-01 (구현):
  - oldvalue/newvalue는 `text` 대신 길이 제한 없는 `varchar` — 딕셔너리 `string`(max_length=null)과 맞추려고 (glide 타입에 일반 text가 없음)
  - 감사·캡처 모두 실제 클래스 기준으로 `RecordService.afterWrite`에서 한 번 계산. 비밀 필드는 조회 결과에 없으므로 바뀐 비밀 필드 이름을 `AuditWriter.record(..., secretFields)`로 따로 넘긴다
  - 이력 API는 sys_audit을 고정 SQL(바인딩)로 직접 읽는다 — sys_audit read ACL이 admin 전용이라 레코드 엔진 목록으로는 일반 사용자 이력을 줄 수 없음. 권한은 대상 레코드 read/field ACL로 판단
  - 삭제된 레코드의 이력은 sys_audit read ACL 통과 시 전체 필드 노출
  - 이벤트(§A.6) record_checkpoint는 0
- 2026-12-01 (구현 완료): §A 인수 조건 전부 `AuditTests`로 검증. baseline-core 1.4.0, baseline-security 1.2.0
