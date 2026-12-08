# P-11: 감사 이력, Journal, 첨부파일

> 상태: DONE §A (M3) · §B·§C DRAFT (M8.1, M14 뒤 진행, 승인 대기) · 마일스톤: M3(감사), M8(Journal·첨부) · 참조: P-03 §5(쓰기 경로 5단계), P-04 §8(elevate·impersonate 감사), P-05(ACL), `docs/platform/core-schema.md`, `.claude/rules/security.md`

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
## §B Journal (M8.1) — DRAFT

### B.1 스키마
- `sys_journal_field`(표준 컬럼 + `name` 실제 저장 테이블, `element_id` 대상 sys_id, `element` 필드 이름, `value` 본문). 인덱스 `(element_id, sys_created_on)`. `update_synch=false`, `no_audit=true`
- `task`에 `journal` 타입 필드 두 개를 추가한다: `work_notes`(작업노트, 내부용), `comments`(댓글, 요청자에게 공개할 용도). 물리 컬럼은 없고 하위 테이블에 상속된다. 다른 테이블도 딕셔너리에서 `journal` 필드를 추가할 수 있다

### B.2 쓰기
- 레코드 저장 요청에 필드 값으로 넣는다 (`PATCH /api/v1/table/{table}/{sys_id}` `{"work_notes": "…"}`, insert도 같음). 값이 있으면 항목 1건을 추가하고, 빈 값은 무시한다
- 일반 텍스트만, 최대 10,000자. 화면에서 HTML로 해석하지 않는다
- 권한은 대상 레코드 write + 해당 필드 write ACL. 작성자와 시각은 서버가 정한다
- journal만 저장해도 레코드 변경으로 본다: BR 실행, `sys_updated_*`·`sys_mod_count` 갱신. BR에서 `current.getValue('work_notes')`는 이번에 입력한 값, `changes('work_notes')`는 입력 여부다
- 항목 추가는 대상 레코드와 같은 트랜잭션이다. BR abort면 항목도 남지 않는다
- 본문은 `sys_audit`에 복사하지 않는다 (삭제한 본문이 감사에 남지 않도록). 추가 기록은 `sys_journal_field` 자체가 대신한다

### B.3 조회
- `GET /api/v1/journal/{table}/{sys_id}?element=&limit=&offset=` 최신순 `[{sys_id, element, label, value, created_by, created_by_display, sys_created_on}]`
- 대상 레코드 read 실패 → 404. read ACL이 거부한 필드의 항목은 목록과 건수에서 뺀다
- Table API로 `sys_journal_field`를 직접 읽는 것은 admin만. 레코드 조회 응답에는 journal 값을 넣지 않고, 쿼리 조건·정렬로 쓸 수 없다

### B.4 수정·삭제
- 수정은 아무도 할 수 없다 (엔진 규칙, system 포함)
- 삭제는 admin만: `DELETE /api/v1/journal/{entry_sys_id}`. 대상 레코드의 `sys_audit`에 삭제 사실(필드, 항목 sys_id, 원래 작성자, 삭제한 사람)만 남기고 본문은 남기지 않는다. Table API 쓰기는 거부한다
- 대상 레코드를 삭제해도 항목은 남고 admin만 볼 수 있다

### B.5 화면
- 폼 아래 활동 영역: 쓸 수 있는 journal 필드의 입력창(작업노트와 댓글을 색과 이름표로 구분)과 항목 목록. 읽을 수 있는 journal 필드가 있으면 폼 레이아웃에 없어도 표시한다
- "등록"은 journal 값만 PATCH하며 `If-Match`를 보내지 않는다 (동시에 다른 사람이 저장해도 충돌하지 않음). 저장하지 않은 폼 변경은 유지하고, 등록 후 폼의 `sys_mod_count`를 갱신한다. 단, 그 사이 다른 사람이 레코드를 바꿨으면 갱신하지 않아 폼 저장 때 충돌을 알린다
- 새 레코드 폼은 저장할 때 함께 보낸다. admin에게만 삭제 버튼(확인 창)을 보인다
- P-08의 `JournalPlaceholder`를 없앤다

### B.6 인수 조건
- [ ] work_notes PATCH → 항목 1건, 작성자·시각 기록, `sys_mod_count` 증가, BR에서 값 확인
- [ ] BR abort·ACL 거부 → 항목 없음
- [ ] 필드 read ACL이 없는 사용자에게 작업노트가 보이지 않음 (건수 포함)
- [ ] 항목 수정은 누구도 불가, 삭제는 admin만, 삭제 후 본문이 `sys_audit`에 없음
- [ ] 같은 레코드에 두 사람이 동시에 등록 → 두 항목 모두 저장
- [ ] `<script>`가 든 본문이 글자 그대로 표시
- [ ] `x_vuln_finding` 폼에서 패키지 변경 없이 작업노트·댓글 사용
- [ ] 다른 테넌트의 항목이 보이지 않음

## §C 첨부파일 (M8.1) — DRAFT

### C.1 스키마
- `sys_attachment`(표준 컬럼 + `table_name` 실제 저장 테이블, `table_sys_id`, `file_name`, `content_type`, `size_bytes`, `chunk_count`, `file_key` password2). `update_synch=false`. 원문 해시는 저장하지 않는다 (알려진 파일인지 DB에서 대조할 수 있으므로. 변조 검사는 GCM이 한다)
- `sys_attachment_doc`(표준 컬럼 + `attachment`, `position`, `data` bytea). unique `(attachment, position)`. `update_synch=false`, `no_audit=true`
- 딕셔너리 타입 `binary`(bytea)를 추가한다. 레코드 엔진의 조회·쿼리·쓰기에서 제외하며 사용자 정의 테이블에는 쓸 수 없다

### C.2 암호화 저장 (ADR-010)
- 파일마다 무작위 AES-256 키를 만들고 `file_key`(`password2`)에 저장한다. 마스터 키 교체는 기존 rekey API가 그대로 처리하고 본문은 다시 쓰지 않는다
- 본문은 1MiB 조각마다 AES-256-GCM으로 암호화한다. AAD는 테넌트, 첨부 sys_id, 조각 순서, 마지막 조각 여부다. 조각을 바꾸거나 빼거나 다른 첨부로 옮기면 복호화에 실패한다
- 저장소는 `AttachmentStore` 인터페이스로 분리하고 구현은 PostgreSQL 하나만 둔다
- 조각은 `AttachmentStore`가 고정 SQL로 읽고 쓴다 (감사 쓰기와 같은 엔진 예외). `sys_attachment` 레코드는 레코드 엔진을 거친다
- 업로드를 받는 동안 DB 연결을 잡지 않는다. 암호화한 조각을 임시 파일에 모은 뒤 한 트랜잭션으로 저장한다. 평문은 디스크에 쓰지 않는다

### C.3 API
| 메서드 | 경로 | 권한 |
|---|---|---|
| POST | `/api/v1/attachment?table=&sys_id=&file_name=` (요청 본문 = 파일) | 대상 레코드 write |
| GET | `/api/v1/attachment?table=&sys_id=` (목록) | 대상 레코드 read |
| GET | `/api/v1/attachment/{sys_id}/file` | 대상 레코드 read |
| DELETE | `/api/v1/attachment/{sys_id}` | 대상 레코드 write |
- 대상 레코드를 읽을 수 없으면 404. 연계 토큰은 대상 테이블의 `ws_access`도 따른다
- multipart는 쓰지 않는다 (서버가 평문 임시 파일을 만들지 않도록). nginx도 이 경로는 요청 버퍼링을 끄고 크기 상한을 맞춘다
- Table API로 `sys_attachment`·`sys_attachment_doc`에 쓰는 것은 거부한다. 목록을 직접 읽는 것은 `sys_attachment`만 admin에게 허용한다
- 첨부 추가·삭제는 대상 레코드의 `sys_mod_count`를 바꾸지 않고 대상 레코드의 BR을 실행하지 않는다. `sys_attachment`의 감사로 누가 언제 추가·삭제했는지 남긴다
- 대상 레코드를 삭제하면 첨부도 같은 트랜잭션에서 삭제하고 본문은 복원할 수 없다(`delete_with_record=true`, 기본). `false`면 첨부를 남기고 admin만 목록·내려받기·삭제할 수 있다

### C.4 업로드 제한과 내려받기
- 기본값은 시스템 속성(`sys_properties`)으로 두어 테넌트별로 바꾼다. 변경은 다음 요청부터 적용하고 이미 저장한 첨부에는 영향이 없다
  | 속성 | 기본값 | 허용 값 |
  |---|---|---|
  | `vulnops.attachment.max_size_mb` | 25 | 1~100 (상한 100은 서버 설정, nginx와 같은 값) |
  | `vulnops.attachment.extensions` | pdf, docx, xlsx, pptx, hwp, hwpx, txt, csv, log, json, xml, png, jpg, jpeg, gif, webp, zip | 이 목록 안에서 줄이기만 가능 |
  | `vulnops.attachment.delete_with_record` | true | true / false |
- 목록에 없는 확장자는 형식을 확인할 수 없으므로 속성에 넣어도 받지 않는다. 새 형식은 플랫폼에 식별 규칙과 함께 추가한다
- 잘못된 속성 값은 저장할 때 400으로 거부한다
- 받는 중에 크기를 넘으면 바로 중단하고 413
- 형식 확인: 파일 앞부분의 식별 값이 확장자와 맞아야 한다. 텍스트 형식은 NUL 바이트가 있으면 거부한다. `content_type`은 요청 값을 믿지 않고 확장자로 정한다
- 파일명: 경로 구분자·제어 문자를 거부하고 최대 255자. 압축 파일은 서버에서 풀지 않는다
- 내려받기는 항상 `Content-Disposition: attachment`, `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`
- 조각을 검증한 뒤에만 내보낸다. 중간 조각이 손상됐으면 연결을 끊어 정상 완료로 보이지 않게 한다

### C.5 화면
- 폼 상단에 첨부 개수와 목록(파일명·크기·작성자·시각), 추가(파일 선택, 끌어다 놓기), 내려받기, 삭제(확인 창). 업로드 진행률과 거부 이유를 표시한다
- 새 레코드는 저장한 뒤부터 첨부할 수 있다

### C.6 인수 조건
- [ ] 업로드한 파일을 내려받으면 원본과 바이트가 같음 (0바이트, 1MiB 경계, 최대 크기 포함)
- [ ] `sys_attachment_doc`에 원문의 문자열이 없고, 조각 교체·누락·다른 첨부로 이동은 복호화 실패
- [ ] 마스터 키 rekey 후 이전 키 없이 내려받기 성공, 조각은 바뀌지 않음
- [ ] 레코드 read가 없는 사용자의 목록·내려받기 404, write가 없는 사용자의 추가·삭제 거부
- [ ] 크기 초과 413, 허용하지 않은 확장자와 확장자를 속인 파일 거부, 저장된 조각 없음
- [ ] 속성으로 크기·확장자를 바꾸면 다음 업로드부터 적용, 범위를 벗어난 값은 저장 거부
- [ ] 레코드 삭제 시 첨부와 조각 삭제, 롤백되면 함께 유지. `delete_with_record=false`면 첨부가 남고 admin만 접근
- [ ] 다른 테넌트의 첨부에 접근할 수 없음

### C.7 범위 밖
- 첨부 파일명·본문 검색(P-21, M8.1~M8.3에서 첨부 다음에 구현. 그때 기존 첨부도 복호화해 색인한다), 리치 텍스트 이미지 삽입, 악성코드 검사, 미리보기, S3 저장소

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
- 2026-12-08: §B·§C 초안 (M8.1)
  - 사용자 결정: 작업노트·댓글은 평문 저장, 수정 불가, admin만 삭제(본문은 감사에 남기지 않음). 첨부 본문은 암호화하되 통합검색에서 파일명과 본문을 찾을 수 있어야 함(ADR-010, P-21)
  - 사용자 결정: 크기 25MB, §C.4의 허용 확장자, 레코드 삭제 시 첨부 삭제를 기본값으로 하고 시스템 속성으로 바꿀 수 있게 함
  - 제안(승인 대기): 첨부 본문은 PostgreSQL에 저장, §B·§C의 나머지 상세
- 2026-12-08: M8.1을 M14 뒤로 옮김 (사용자 결정). §B·§C는 초안으로 두고 착수할 때 다시 확인해 승인받는다
