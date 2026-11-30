# 코어 스키마 레퍼런스

> M1에서 Flyway로 만드는 물리 테이블. 테넌트 스키마(`t_{tenant}`)마다 생성된다.
> 모든 코어 테이블은 baseline 패키지에서 `sys_db_object`/`sys_dictionary` 레코드로 자기 자신을 기술한다.

## 표준 컬럼
| 컬럼 | 타입 | 대상 | 설명 |
|---|---|---|---|
| sys_id | uuid PK | 전체 | UUID v7 |
| sys_created_on / sys_updated_on | timestamptz | 전체 | UTC |
| sys_created_by / sys_updated_by | varchar(100) | 전체 | user_name (FK 아님: 삭제된 사용자 이력 보존) |
| sys_mod_count | int | 전체 | 낙관적 락 + Update Set 충돌 감지 |
| sys_class_name | varchar(80) | 확장 가능 테이블 | 실제 하위 테이블명 |
| sys_scope | uuid → sys_scope | 메타데이터 | 소속 앱 스코프 (`global`, `x_vuln` …) |
| sys_update_name | varchar(250) | 메타데이터 | `{table}_{sys_id}`, Update Set 엔트리 키 |
| sys_policy | varchar(20) | 메타데이터 | `""` / `read` / `protected` (baseline 보호) |

## 테이블 목록
### 스코프·딕셔너리 (M1)
| 테이블 | 핵심 컬럼 | 비고 |
|---|---|---|
| sys_scope | scope(unique), name, version, vendor | `global`, 앱 스코프 |
| sys_db_object | name(unique), label, super_class, is_extendable, number_prefix, update_synch, access(public/private) | update_synch=true면 Update Set 캡처 |
| sys_dictionary | name(table), element, column_label, internal_type, max_length, reference, mandatory, read_only, unique, default_value, display, active | element 빈 값 = 테이블 레코드 |
| sys_glide_object | name, scalar_type, sql_type, ui_type | 필드 타입 정의 (string, integer, decimal, boolean, glide_date_time, reference, choice, journal, script, json, html …) |
| sys_choice | name, element, value, label, sequence, language, inactive | |
| sys_number | category(table), prefix, number, maximum_digits | 원자적 증가 (`UPDATE … RETURNING`) |
| sys_properties | name(unique), value, type, description, private | |

### 사용자·권한 (M1 테이블, M2~M3 기능)
| 테이블 | 핵심 컬럼 |
|---|---|
| sys_user | user_name(unique), name, email, password_hash, active, locked_out, failed_attempts, time_zone, language, user_type(human/integration) |
| sys_user_role | name(unique), description, elevated_privilege, assignable_by |
| sys_user_role_contains | role, contains (역할 포함 관계) |
| sys_user_has_role | user, role, inherited, granted_by |
| sys_user_group / sys_user_grmember / sys_group_has_role | |
| sys_security_acl | type(record/field/rest_endpoint/script_include), operation(create/read/write/delete/execute), name(`table` 또는 `table.field`), condition(encoded query), script, admin_overrides, active |
| sys_security_acl_role | acl, role |

### 스크립트·로직 (M3)
| 테이블 | 핵심 컬럼 |
|---|---|
| sys_script (Business Rule) | collection(table), when(before/after/async/display), action_insert/update/delete/query, condition, script, order, active |
| sys_script_include | name, api_name(`{scope}.{name}`), script, client_callable, access(public/package_private), active |
| sys_data_policy | model_table, conditions, apply_import_set, apply_ws, rules[] |

### UI (M5)
sys_ui_view, sys_ui_form, sys_ui_policy, sys_client_script, sys_ui_script(클라이언트 라이브러리), sys_ui_list, sys_app_application(메뉴), sys_app_module

### Update Set (M2 캡처, M4 이관)
| 테이블 | 핵심 컬럼 |
|---|---|
| sys_update_set | name, state(in_progress/complete/ignore), application(scope), parent, description, completed_on |
| sys_update_entry | update_set, name(sys_update_name), table_name, target_sys_id, action(INSERT_OR_UPDATE/DELETE), payload(jsonb), base_mod_count, sequence |
| sys_user_preference | user, name, value (`sys_update_set` = 현재 Update Set) |
| sys_remote_update_set | name, origin_env, state(loaded/previewed/committed/backed_out), manifest(jsonb), checksum |
| sys_update_preview_problem | remote_update_set, entry, type(error/warning), description, resolution(accept/skip) |
| sys_update_version | name, payload, source, created_on (레코드별 버전 이력, 비교·복원용) |

### 감사·Journal·첨부 (M3/M8)
sys_audit(tablename, documentkey, fieldname, oldvalue, newvalue, user, reason), sys_journal_field(name, element_id, element, value), sys_attachment(table_name, table_sys_id, file_name, content_type, size_bytes, storage_key, hash)

### REST·연계 (M7)
sys_ws_definition, sys_ws_operation, sys_rest_message, sys_rest_message_fn, sys_credential(암호화), sys_oauth_client, sys_rest_test(Explorer 저장 케이스)

### 이벤트·작업 (M8)
sysevent_register, sysevent(queue), sysevent_email_action, sysauto_script(Scheduled Job), sys_trigger, syslog

## 공통 기반 테이블
- `task`(확장 가능): number, state, short_description, description, priority, assigned_to, assignment_group, opened_by, opened_at, closed_at, due_date, active, approval — 업무성 앱 테이블은 `task`를 상속한다 (예: `x_vuln_finding`).
