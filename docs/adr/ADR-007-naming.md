# ADR-007: 서비스나우 고유 명칭 대체 (명명 정리)

- 상태: ACCEPTED (2026-12-10 사용자 승인 — 아래 "결정 1~4"는 검토안의 추천안 채택, "결정 5~6"은 같은 날 추가)
- 날짜: 2026-12-10
- 적용: M12 (P-18과 함께). M12 전(M7~M9.5)에는 지금 규칙대로 이름을 짓는다 (ROADMAP 2026-12-04 결정)
- 관련: ADR-003(스크립트 샌드박스), ADR-004(Update Set·패키지), ADR-005(expand/contract), ADR-006(테이블 상속)

## 배경
- 기능은 서비스나우를 벤치마킹하지만, 서비스나우 고유 명칭(Glide 계열, `gs`·`g_*`, `glide_*` 타입, 같은 테이블·컬럼 이름, 같은 API 메서드 이름)은 쓰지 않기로 했다.
- 이미 정리된 것: 화면 URL(`/now/`·`.do`·`sysparm_*` → `/app/`, P-09), 시스템 속성 이름(`glide.*` → `vulnops.*`, 결정 5에서 `core.*`로 다시 정함), 클라이언트 스크립트 전역(`g_form` → `form`), 서버 레코드 객체 이름(`GlideRecord` → `Record`).
- 남은 것: 2026-12-10 조사 기준으로 `gs.*` 174회, `glide_*` 타입 약 300회, `sysevent*`/`sysauto*` 약 530회, `itil` 175회, `x_vuln` 318회, 원본과 같은 테이블 약 50개, GlideRecord와 같은 `Record` 메서드 이름.
- M12는 AWS 배포(M10·M11)보다 앞이다. 이관 대상은 개발용 로컬·내부 테넌트와 저장소의 패키지 JSON뿐이고 고객 환경은 없다.

## 원칙
1. **대체 대상**: 서비스나우 고유의 조합어·줄임말(`sys_db_object`, `sysevent_script_action`, `sys_user_grmember`), 브랜드성 식별자(`Glide*`, `gs`, `g_*`), 원본과 1:1로 같은 API 메서드 이름.
2. **유지 허용**: 어느 플랫폼이든 쓸 법한 일반 명사 하나로 된 이름 — `sys_user`, `sys_audit`, `sys_email`, `sys_language`, `task`, `current`, `previous`, `include()`. 업계 공통 용어(ACL, Dictionary, Impersonate, Scheduled Job, Choice)도 유지한다.
3. **`sys_` 접두는 유지**한다. 플랫폼 메타데이터 테이블의 네임스페이스로 쓴다 (일반 관례).
4. **다른 벤더 고유 명칭으로 바꾸지 않는다** (예: Salesforce "Change Set", SAP "Transport").
5. 새 이름은 영어 소문자 snake_case, 축약하지 않는다 (`grmember`, `fn`, `ws` 같은 줄임말 금지).

## 결정
### 결정 1. 일반 명사 하나로 된 이름은 유지
원칙 2와 같다. 아래 "유지" 목록 참고.

### 결정 2. 표준 컬럼을 바꾼다
| 현재 | 새 이름 | 비고 |
|---|---|---|
| `sys_id` | `id` | UUID, PK |
| `sys_created_on` / `sys_created_by` | `created_at` / `created_by` | |
| `sys_updated_on` / `sys_updated_by` | `updated_at` / `updated_by` | |
| `sys_mod_count` | `row_version` | 낙관적 잠금 |
| `sys_class_name` | `record_class` | 테이블 상속(ADR-006) |
| `sys_scope` (메타데이터) | `scope` | 참조 대상은 `sys_app` |
| `sys_update_name` (메타데이터) | `meta_key` | Update 캡처 키 |
| `sys_policy` (메타데이터) | `protection` | baseline 보호 |
- 위 새 이름은 **예약 컬럼**이다. 딕셔너리는 앱 필드에 이 이름을 허용하지 않는다.
- REST 응답·패키지 JSON·Encoded Query의 필드 이름도 함께 바뀐다.

### 결정 3. Encoded Query 문법은 유지하고 이름과 동적 값 접두만 바꾼다
- 용어: Encoded Query → **Filter**(필터 식). 메서드 `addEncodedQuery` → `filter`.
- 동적 값 접두: `javascript:` → `expr:`.
- `^`, `^OR`, `^NQ`, 연산자 이름(`STARTSWITH` 등)은 이번 범위에서 바꾸지 않는다. 문법 교체가 필요하면 별도 ADR로 한다.

### 결정 4. `gs`를 기능별 전역 객체로 나눈다
| 현재 | 새 API |
|---|---|
| `gs.info/warn/error/debug` | `log.info/warn/error/debug` |
| `gs.getUserID()` / `gs.getUserName()` / `gs.hasRole(r)` / `gs.getUser()` | `user.id()` / `user.name()` / `user.hasRole(r)` / `user.record()` |
| `gs.getMessage(key, args)` | `i18n.msg(key, args)` |
| `gs.nowDateTime()` / `gs.now()` | `time.now()` / `time.today()` |
| `gs.getProperty(name, def)` | `settings.get(name, def)` |
| `gs.eventQueue(name, rec, p1, p2)` | `events.emit(name, rec, p1, p2)` |
| `gs.startWorkflow(...)` | `workflow.start(...)` |
| `gs.addErrorMessage(msg)` + `current.setAbortAction(true)` | `current.abort(msg)` |
- `log`·`user`·`i18n`·`time`·`settings`·`events`·`workflow`는 예약 전역이다. 스크립트에서 다시 선언할 수 없다.
- ACL 스크립트의 `answer = true`는 없애고 `return true`만 허용한다.
- `g_scratchpad` → `clientData`.

### 결정 5. `Glide`의 대체어는 `core`다
- 서비스나우의 Glide는 제품명이 아니라 **플랫폼 공통 계층**(레코드 엔진, 서버 스크립트 API, 시스템 속성)을 가리킨다. 대체어도 제품명과 무관한 일반어로 정한다. 그래야 제품명이 바뀌어도 고객 데이터를 이관하지 않는다.
- 문서·코드에서 이 계층은 **Core 계층**, 스크립트 API는 **Core API**라고 부른다.
- 플랫폼이 정하는 시스템 설정(`sys_setting`)과 사용자 설정(`sys_user_preference`)의 이름 접두는 `core.`다. 앱 설정은 자기 스코프 이름을 접두로 쓴다 (예 취약점 관리 앱 `vulnops.`). `core.` 설정은 baseline 패키지만 넣는다.
- `common`은 검토했으나 쓰지 않는다. 공용 유틸 패키지(`common`)와 헷갈리고, 계층 이름으로 부르기 어색하다.

| 현재 | 새 이름 |
|---|---|
| `vulnops.sys.*` (예 `vulnops.sys.date_format`, `vulnops.sys.default_time_zone`) | `core.*` (예 `core.date_format`, `core.default_time_zone`) — 중복되는 `sys.` 단계는 뺀다 |
| 그 밖의 `vulnops.{영역}.*` (예 `vulnops.mail.retention_days`, `vulnops.security.login.lockout_minutes`) | `core.{영역}.*` (예 `core.mail.retention_days`, `core.security.login.lockout_minutes`) |
| 사용자 설정 `vulnops.ui.*` (예 `vulnops.ui.home_page`), 현재 스코프 `vulnops.current_scope` | `core.ui.*` (예 `core.ui.home_page`), `core.current_scope` |
- `core`는 예약어다. 스코프 이름으로 쓸 수 없다.

### 결정 6. 제품명은 Plinth다. `vulnops`는 취약점 관리 앱에서만 쓴다
- 플랫폼(제품)의 이름은 **Plinth**다 (2026-12-10 사용자 결정).
- `vulnops`는 취약점 관리 앱(A-01) 한 곳의 이름이고, 이 앱의 스코프 이름이다 (`x_vuln` → `vulnops`, 대체 표 "역할·스코프"). 플랫폼 코어·공통 부분(코드·설정·인프라·고객 데이터·화면)에는 쓰지 않는다.
- 고객 데이터(테이블·컬럼·설정 이름·패키지 JSON)에는 제품명도 넣지 않는다. 설정 이름은 결정 5의 `core.`를 쓴다. 제품명은 고객 데이터가 아닌 곳에만 쓴다.
- 2026-12-10 조사로 코어·공통 부분에서 `vulnops`가 쓰이는 곳을 모두 정리했다 (약 2,100회, 대부분 Java 패키지). 취약점 관리 앱 패키지(`apps/x_vuln`)에는 `vendor` 한 곳뿐이다.

| 구분 | 현재 | 새 이름 | 비고 |
|---|---|---|---|
| 고객 데이터: 설정 이름 | `vulnops.sys.*`·`vulnops.{영역}.*`·`vulnops.ui.*`·`vulnops.current_scope` | `core.*` (결정 5) | 클라이언트 상수(`navigation.ts`)·스크립트 타입 주석도 함께. 바꾼 뒤 `vulnops.` 접두는 취약점 관리 앱 설정만 쓴다. 같은 릴리스에서 코어 설정을 먼저 옮기고 앱 설정(`x_vuln.*` → `vulnops.*`)을 옮긴다 |
| 고객 데이터: 패키지의 공급자 | baseline 패키지 `vendor: "VulnOps"` | `Plinth` | 앱 패키지의 `vendor`는 그 앱을 만든 쪽 (취약점 관리 앱도 Plinth) |
| 화면 표시 | `app.name`·탭 제목 `… \| VulnOps` (en.ts·lang-ko), `index.html` `<title>`, 메일 보낸 사람 기본값 `VulnOps` | `Plinth` | P-08·P-09 spec의 화면 예시도 함께 |
| 인증 | JWT 발급자 `vulnops`, 리프레시 쿠키 `vulnops_refresh` | `plinth`, `plinth_refresh` | 바꾸면 기존 로그인이 끊긴다 (배포 공지) |
| 암호문 형식 | 자격증명 암호문의 추가 인증 데이터 `vulnops/password2/aes-256-gcm` (`MasterKeyRing`) | `core/password2/aes-256-gcm` | 이미 암호화한 값은 옛 값으로만 풀린다. 키 교체(rekey)와 같은 방식으로 옛 값으로 풀고 새 값으로 다시 암호화한다. 다 바꿀 때까지 두 값을 모두 받는다 |
| 서버 설정 | `application.yaml`의 `vulnops.*` (예 `vulnops.tenants`, `vulnops.crypto`, `vulnops.site`), 테스트의 `vulnops.test.*` | `plinth.*` | |
| 환경 변수 | `VULNOPS_*` (JWT 키, 자격증명 마스터 키, bootstrap 비밀번호, 기본 도메인, CORS, 메일, `VULNOPS_SERVER_UPSTREAM`·`VULNOPS_SERVER_URL`) | `PLINTH_*` | `.env.example`·`compose.yaml`·Dockerfile·nginx 템플릿·Playwright·Vite 설정. 운영 비밀값 저장소(SSM)의 이름도 함께 |
| 코드 | Java 패키지 `com.vulnops`, Gradle 그룹·`rootProject.name` `vulnops-server`, `spring.application.name`, npm 이름 `vulnops-client`, Vite 플러그인 `vulnops-csp`, Monaco 타입 파일 `vulnops-*.d.ts` | `com.plinth`, `plinth-server`, `plinth-client`, `plinth-csp`, `plinth-*.d.ts` | |
| 인프라 | 이미지 `ghcr.io/{owner}/vulnops-{server\|client}` (ci·release 워크플로), compose 프로젝트 `vulnops-local`, 컨테이너 사용자·그룹 `vulnops`, 로컬 DB 이름·사용자·비밀번호 기본값 `vulnops`·`vulnops_local` | `plinth-{server\|client}`, `plinth-local`, `plinth`, `plinth`·`plinth_local` | 로컬 DB 이름을 바꾸면 기존 로컬 볼륨은 새로 만든다 |
| 예시 도메인 | `vulnops.example`, 테스트 `vulnops.test` (ADR-008, 테스트, 문서) | `plinth.example`, `plinth.test` | |
| 문서 | 이 저장소의 CLAUDE.md·spec·guides의 제품 이름 | Plinth | 취약점 관리 앱을 가리키는 곳은 그대로 |
- 저장소 이름·디렉터리(`~/projects/vulnops`)·GitHub 저장소를 바꿀지는 따로 정한다. 바꾸면 CI·GHCR 설정도 함께 바꾼다.
- 상표·도메인을 쓸 수 있는지는 아직 확인하지 않았다. 외부에 공개하기 전에 확인한다.

## 대체 표
### 서버 스크립트 `Record` 메서드
| 현재 | 새 이름 |
|---|---|
| `addQuery(f, [op], v)` / `addOrCondition` / `addEncodedQuery(q)` | `where(f, [op], v)` / `orWhere` / `filter(q)` |
| `orderBy(f)` / `orderByDesc(f)` | `orderBy(f, ['asc'\|'desc'])` |
| `setLimit(n)` / `setOffset(n)` | `limit(n)` / `offset(n)` |
| `getRowCount()` | `count()` |
| `getValue(f)` / `setValue(f, v)` / `getDisplayValue(f)` / `getRef(f)` | `get(f)` / `set(f, v)` / `display(f)` / `ref(f)` |
| `getUniqueValue()` / `getTableName()` / `getEncodedQuery()` | `id()` / `table()` / `filterString()` |
| `deleteRecord()` | `delete()` |
| `isNewRecord()` / `isValidRecord()` | `isNew()` / `exists()` |
| `changes([f])` / `changesTo(f, v)` | `changed([f])` / `changedTo(f, v)` |
| `setAbortAction(true)` | `abort([msg])` |
| `query()` / `next()` / `hasNext()` / `insert()` / `update()` / `static get()` | 유지 |
- `RestMessage`(Outbound) → `OutboundApi`. 클라이언트 `form.callInclude` → `form.callModule`, `form.getSysId()` → `form.getId()`.

### 필드 타입 (`internal_type` → `type`)
| 현재 | 새 이름 |
|---|---|
| `glide_date_time` / `glide_date` | `date_time` / `date` |
| `collection` (테이블 행) | `table` |
| `translated_text` / `translated_html` / `translated_field` | `i18n_text` / `i18n_html` / `i18n_field` |

### 테이블
| 영역 | 현재 → 새 이름 |
|---|---|
| 딕셔너리 | `sys_db_object` → `sys_table` · `sys_dictionary` → `sys_field` · `sys_glide_object` → `sys_field_type` · `sys_choice` → `sys_field_choice` · `sys_documentation` → `sys_field_label` · `sys_number` → `sys_numbering` · `sys_number_counter` → `sys_numbering_counter` · `sys_properties` → `sys_setting` |
| 앱·메뉴 | `sys_scope` → `sys_app` · `sys_app_application` → `sys_menu` · `sys_app_module` → `sys_menu_item` · `sys_ui_bookmark` → `sys_nav_favorite` · `sys_ui_navigator_history` → `sys_nav_history` |
| 사용자·보안 | `sys_user_group` → `sys_group` · `sys_user_role` → `sys_role` · `sys_user_has_role` → `sys_user_role_map` · `sys_group_has_role` → `sys_group_role_map` · `sys_user_grmember` → `sys_group_member` · `sys_user_role_contains` → `sys_role_include` · `sys_security_acl` → `sys_acl` · `sys_security_acl_role` → `sys_acl_role` |
| 스크립트 | `sys_script` → `sys_record_rule` · `sys_script_include` → `sys_script_module` · `sys_client_script` → `sys_form_script` · `sys_ui_script` → `sys_client_module` · `syslog` → `sys_log` |
| 폼·리스트 | `sys_ui_policy` → `sys_form_rule` · `sys_ui_policy_action` → `sys_form_rule_action` · `sys_ui_form` → `sys_form_layout` · `sys_ui_view` → `sys_view` · `sys_ui_list` → `sys_list_layout` · `sys_ui_list_user` → `sys_list_layout_user` |
| 다국어 | `sys_ui_message` → `sys_i18n_message` · `sys_translated` → `sys_i18n_choice` · `sys_translated_text` → `sys_i18n_value` |
| 변경 묶음 | `sys_update_set` → `sys_change_bundle` · `sys_update_entry` → `sys_change_bundle_entry` · `sys_update_version` → `sys_meta_version` · `sys_update_backout` → `sys_change_bundle_revert` · `sys_update_preview_problem` → `sys_change_bundle_conflict` · `sys_remote_update_set` → `sys_remote_bundle` · `sys_remote_update_entry` → `sys_remote_bundle_entry` |
| 이벤트·작업 | `sysevent` → `sys_event` · `sysevent_register` → `sys_event_def` · `sysevent_script_action` → `sys_event_handler` · `sysevent_email_action` → `sys_notification_rule` · `sysevent_email_template` → `sys_email_template` · `sysauto_script` → `sys_schedule` · `sysauto_run` → `sys_schedule_run` |
| REST | `sys_ws_definition` → `sys_rest_api` · `sys_ws_operation` → `sys_rest_endpoint` · `sys_rest_message` → `sys_outbound_api` · `sys_rest_message_fn` → `sys_outbound_method` |
| M12 뒤에 만드는 것 | `sys_journal_field` → `sys_record_note` · `sys_attachment` → `sys_file` · `sys_attachment_doc` → `sys_file_chunk` (P-11, M8.1) · `sys_ui_page` → `sys_page` (P-20, M9 — M12 전 구현이면 함께 이관) |
- **유지**: `sys_user`, `sys_user_session`, `sys_user_preference`, `sys_user_notification`, `sys_audit`, `sys_email`, `sys_email_account`, `sys_email_layout`, `sys_email_log`, `sys_language`, `sys_job`, `sys_api_log`, `sys_credential`, `sys_oauth_client`, `sys_package_history`, `sys_remote_instance`, `sys_rest_test*`, `sys_approval*`, `task`.
- 인덱스·제약 이름(`{table}_…_idx/uk`, `_protect_delete` 트리거)도 새 테이블 이름을 따른다.

### 컬럼 (표준 컬럼 외)
| 테이블(새 이름) | 현재 → 새 이름 |
|---|---|
| `sys_table` | `super_class` → `parent_table` · `is_extendable` → `extensible` · `update_synch` → `capture_changes` · `number_prefix` → `numbering_prefix` · `ws_access` → `rest_access` |
| `sys_field` | `element` → `field_name` · `column_label` → `label` · `internal_type` → `type` · `reference` → `ref_table` |
| `sys_user` | `user_name` → `login_id` · `locked_out` → `locked` · `failed_attempts` → `failed_login_count` · `last_login_time` → `last_login_at` |
| `task` | `short_description` → `title` · `assigned_to` → `assignee` · `assignment_group` → `assigned_group` |
- Table API 파라미터: `display_value` → `display`, `exclude_reference_link` → `ref_links`(반대 의미 주의: 기본 `true`).

### 역할·스코프
| 현재 | 새 이름 |
|---|---|
| `itil` | `agent` |
| `rest_api_explorer` | `api_explorer` |
| 앱 스코프 `x_{name}` (예 `x_vuln`) | `{name}`. 앱 테이블·Role·설정은 `{scope}_`·`{scope}.` 접두 |
| 취약점 관리 앱 `x_vuln` | `vulnops` (앱 이름 VulnOps와 같게, 2026-12-10 사용자 결정, 결정 6) |
| `x_vuln_asset` / `x_vuln_cve` / `x_vuln_finding` | `vulnops_asset` / `vulnops_cve` / `vulnops_finding` |
| Role `x_vuln.admin` / `x_vuln.analyst` / `x_vuln.viewer` | `vulnops.admin` / `vulnops.analyst` / `vulnops.viewer` |
| 설정 `x_vuln.sla.days.*` | `vulnops.sla.days.*` |
| 앱 패키지 `apps/x_vuln/x_vuln-{버전}.json` | `apps/vulnops/vulnops-{버전}.json` |
- 스코프 이름으로 `sys`, `global`, `core`(결정 5), `plinth`(결정 6)와 예약 전역(결정 4)은 쓸 수 없다. `global` 스코프는 유지.

### 기능 이름 (화면·문서·i18n 문구)
| 현재 | 새 이름 (ko) |
|---|---|
| Update Set | Change Bundle (변경 묶음) |
| Back out | Revert (되돌리기) |
| Business Rule | Record Rule (레코드 규칙) |
| Script Include | Script Module (스크립트 모듈) |
| Client Script | Form Script (폼 스크립트) |
| UI Policy | Form Rule (폼 규칙) |
| Scripted REST | Custom REST API (사용자 정의 REST API) |
| Script Action | Event Handler (이벤트 핸들러) |
| Encoded Query | Filter (필터 식) |
| System Property | Setting (시스템 설정) |
| Record Producer (P-15 계획) | Request Form (요청 양식) |

## 이관 방법
1. **스키마 (expand/contract, ADR-005)**
   - 릴리스 N(expand): 테이블·컬럼을 새 이름으로 바꾸고, 옛 이름으로 단순 뷰(옛 컬럼 별칭)를 만든다. PostgreSQL의 자동 갱신 가능 뷰로 옛 이미지 롤백 시에도 읽기·쓰기가 동작해야 한다 — `INSERT … ON CONFLICT` 등 실제 쿼리로 롤백 호환을 시험한다.
   - 런타임 DDL로 만든 앱 테이블은 Flyway Java 마이그레이션이 테넌트별 `sys_table` 목록을 돌며 같은 방식으로 처리한다.
   - 릴리스 N+1(contract): 호환 뷰를 삭제한다.
2. **메타데이터 값**: 테이블·필드 이름을 담은 값(`sys_table.name`, `sys_field.field_name`·`type`·`ref_table`, ACL·폼·리스트·메뉴의 테이블/필드 참조, 조건 식의 필드 이름과 `javascript:`, 역할 이름, 스코프 이름)을 같은 마이그레이션에서 매핑 표로 바꾼다.
3. **스크립트 본문**: 단순 치환이 가능한 패턴(`gs.*`, `Record` 메서드, `g_scratchpad`, `answer =`)은 자동 변환하고 변환 기록을 `sys_log`에 남긴다. 자동 변환하지 못한 스크립트는 목록으로 보고한다. 릴리스 N에서만 옛 API 별칭을 남기고(호출 시 경고 로그), N+1에서 지운다.
4. **패키지 JSON**: `resources/packages/*`, `apps/*`는 새 이름으로 다시 만들고 버전을 올린다. 변경 묶음 Import는 릴리스 N 동안 옛 형식 파일을 매핑 표로 변환해 받는다(checksum 검증은 원본 기준).
5. **코드**: Java·TypeScript의 클래스·변수 이름(`GlideTypes`, `glide` 변수, `UpdateSet*` 등)도 함께 바꾼다. 결정 6의 `vulnops` → Plinth 표도 같은 릴리스에서 바꾼다.
6. **설정 이름 (결정 5)**: `sys_setting`·`sys_user_preference`의 `vulnops.*` 이름을 매핑 표로 `core.*`로 바꾼다. 릴리스 N 동안 `settings.get`은 옛 이름도 받고(경고 로그), N+1에서 지운다.
7. **재발 방지**: 금지 이름 목록(예 `Glide`, `glide_`, `\bgs\.`, `g_scratchpad`, `sysevent`, `sysauto`, `sys_db_object`, `x_vuln`, `itil`)을 CI 검사로 `server/src`, `client/src`, `resources/packages`, `apps`에 적용한다. `vulnops`는 취약점 관리 앱 밖(`server/src`, `client/src`, `resources/packages`, `docker`, `.github`, `compose.yaml`)에서 금지한다 (앱 패키지 `apps/vulnops`와 앱을 설치해 시험하는 테스트는 예외). 이 ADR·옛 형식 변환 코드는 예외.

## 결과
- 좋은 점: 서비스나우와 같은 이름이 남지 않는다. 스크립트 API가 기능별로 나뉘어 읽기 쉬워진다.
- 비용: 거의 모든 테이블·패키지·테스트·문서가 바뀐다. 고객 환경이 생기기 전(M10 전)에 하므로 이관 대상은 내부 환경뿐이다.
- M12 전에 새로 만드는 기능(M8.4~M9.5)은 지금 이름으로 만들고 이 표에 추가한다. 상세 작업 순서는 P-18에 둔다.
