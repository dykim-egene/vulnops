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
| sys_update_name | varchar(250) | 메타데이터 | `{table}_{sys_id}`, Update Set 엔트리 키. 생성 컬럼(STORED) |
| sys_policy | varchar(20) | 메타데이터 | `""` / `read` / `protected` (baseline 보호) |

## 테이블 목록
### 스코프·딕셔너리 (M1)
| 테이블 | 핵심 컬럼 | 비고 |
|---|---|---|
| sys_scope | scope(unique), name, version, vendor | `global`, 앱 스코프 |
| sys_db_object | name(unique), label, super_class, is_extendable, number_prefix, update_synch, no_audit, access(public/private) | update_synch=true면 Update Set 캡처, no_audit=true면 감사 제외 |
| sys_dictionary | name(table), element, column_label, internal_type, max_length, reference, mandatory, read_only, unique, default_value, display, active, attributes(M5.1) | element 빈 값 = 테이블 레코드 |
| sys_glide_object | name, label, scalar_type, sql_type(PostgreSQL udt), scalar_length, ui_type | 필드 타입 정의 (string, integer, long, decimal, boolean, glide_date_time, glide_date, reference, choice, GUID, sys_class_name, script, conditions, json, html, url, email, password, password2, journal, collection). 정합성 테스트가 sql_type으로 물리 타입을 검사 |
| sys_choice | name, element, value, label, sequence, language, inactive | |
| sys_number | category(table), prefix, maximum_digits | 번호 규칙 (메타데이터) |
| sys_number_counter | category(table), number | 현재 번호. 운영 데이터(캡처 안 함), 원자적 증가 (`UPDATE … RETURNING`) |
| sys_properties | name(unique), value, type, description, private | 이름은 `vulnops.*` |
| sys_package_history | package, version, checksum, applied_on, entries_applied, entries_skipped(jsonb) | 패키지 적용 이력 (Package Loader) |

### 사용자·권한 (M1 테이블, M2~M3 기능)
| 테이블 | 핵심 컬럼 |
|---|---|
| sys_user | user_name(unique), name, email, password_hash, active, locked_out, locked_on, failed_attempts, time_zone, language, user_type(human/integration), last_login_time |
| sys_user_session | user, refresh_hash(unique), previous_hash, issued_on, expires_on, last_used_on, revoked_on, revoked_reason, client_ip, user_agent, elevated_roles, impersonated_user, impersonation_language(가장 중에 고른 언어, P-19) — 운영 데이터 (P-04, M2) |
| sys_user_role | name(unique), description, elevated_privilege, assignable_by |
| sys_user_role_contains | role, contains (역할 포함 관계) |
| sys_user_has_role | user, role, inherited, granted_by |
| sys_user_group | name(unique), description, manager, email, parent, active |
| sys_user_grmember | user, group |
| sys_group_has_role | group, role, inherits |
| sys_security_acl | type(record/field/rest_endpoint/script_include/ui_page), operation(create/read/write/delete/execute), name(`table` 또는 `table.field`), condition(encoded query), script, admin_overrides, active |
| sys_security_acl_role | acl, role |

### 스크립트·로직 (M3)
| 테이블 | 핵심 컬럼 |
|---|---|
| sys_script (Business Rule) | name, collection(table), when(before/after/async/display/query), order, action_insert/update/delete/query, condition, script, active, description |
| sys_script_include | name, api_name(`{scope}.{name}`, unique, 저장 시 자동), script, client_callable, access(public/package_private), active, description |
| sys_ws_definition (Scripted REST API) | name, api_id(스코프 안 unique), default_version, active, description — P-10 §3 |
| sys_ws_operation (Scripted REST 리소스) | web_service_definition, name, http_method, relative_path, version, script(`script_api=rest`), roles, active, description. (definition, method, path, version) unique |
| syslog | level(debug/info/warn/error), source, source_table, source_sys_id, message, request_id(요청 ID 또는 `job:{sys_id}`, P-17) — 운영 로그(update_synch=false, no_audit=true). 쓰기는 SyslogWriter(별도 트랜잭션)만, 엔진 경로는 system 전용. `vulnops.syslog.min_level`보다 낮은 수준은 저장하지 않는다 |
| sys_login_log | user(없는 사용자면 빈 값), event(login/login_failed/logout/token_reuse), reason(unknown_user/bad_password/locked/inactive), client_ip, user_agent, request_id — 로그인 기록(운영). 쓰기는 LoginLogWriter만 (P-17 §A.4) |
| sys_data_policy | model_table, conditions, apply_import_set, apply_ws, rules[] |

### UI (M5, P-08·P-09)
| 테이블 | 단계 | 핵심 컬럼 |
|---|---|---|
| sys_ui_view | M5.1 | name(unique), title |
| sys_ui_form | M5.1 | table, view, layout(json — `form-schema.md`), active. (table, view) unique |
| sys_ui_list | M5.1 | table, view, columns(json), default_order, page_size. (table, view) unique |
| sys_ui_list_user | M5.1 | user, table, view, columns(json), page_size — 사용자 데이터(캡처 안 함, no_audit) |
| sys_app_application | M5.1 | title, order, roles, active, hint, description (메뉴) |
| sys_app_module | M5.1 | title, application, order, link_type, name, filter, view_name, query, roles, override_menu_roles, window_name, active, hint |
| sys_ui_bookmark | M5.1 | user, title, url(`/app/` 경로만), module, order — 사용자 데이터(no_audit) |
| sys_ui_navigator_history | M5.1 | user, title, url(`/app/` 경로만), table_name, document_key, visited_on — 사용자 데이터(no_audit), 사용자당 100개 |
| sys_ui_policy / sys_ui_policy_action | M5.2 | table, short_description, conditions, view, on_load, reverse_if_false, inherit, order, active / ui_policy, field, visible, mandatory, read_only |
| sys_client_script | M5.2 | name, table, view, type(onLoad/onChange/onSubmit), field, order, script, messages(`getMessage` 키, 한 줄에 하나), inherit, active |
| sys_ui_script | M5.2 | name(unique), script, global, active (클라이언트 공통 함수) |
| sys_branding | M9 | name(unique), active(테넌트에 하나), title·footer(번역), message(레코드별 번역), accent_color·background_color(`#RRGGBB`), background(plain/color/gradient), layout(center/split_left/split_right) — P-15 §A. 로그인 전 공개 API로 읽음 |
| sys_request_category | M9 | title·description(번역), icon(정해진 아이콘), order, active — P-15 §C. 포털의 요청 양식 분류 |
| sys_request_form | M9 | form_id(unique), title(번역)·description(번역 긴 글), category, target_table(업무 테이블만), requester_field(sys_user 참조), state_field·closed_states(내 요청 상태), roles(보이기만), script(제출 스크립트), success_message, order, active — P-15 §C |
| sys_request_question | M9 | form, name((form, name) unique), label·help(번역), type(string/text/integer/boolean/choice/date/date_time/reference/email/label), mandatory, default_value, choices(json), reference_table, max_length, field(대상 필드), order, active — P-15 §C |
| sys_portal_link | M9 | title·description(번역), url(`/portal`·`/p/`만), roles(보이기만), order, active — P-15 §B. 포털 홈 바로가기 |
| sys_ui_page | M9 | page_id(unique, 변경 불가), title(번역), access(authenticated/public), show_shell, html, css, script, messages, active, description — P-20. 만들면 `ui_page` ACL 자동 생성 |
- M5.1에서 `sys_dictionary.attributes`(string 1000, `dependent`/`widget`/`script_api` 키, M9에서 `language`) 추가 — P-08 §4.

### 다국어 (M7.5, P-19)
| 테이블 | 주요 컬럼 | 비고 |
|---|---|---|
| sys_language | id, name, native_name, active | 설치된 언어. `en`은 끄거나 지울 수 없음 |
| sys_ui_message | key, language, message | (key, language, sys_scope) unique |
| sys_documentation | name, element, language, label, plural, hint, help | 라벨 번역. element 빈 값 = 테이블 라벨. 영어 원문은 딕셔너리 |
| sys_translated | name, element, value, language, label | `translated_field` 값 번역 (메뉴 제목 등) |
| sys_translated_text | tablename, fieldname, documentkey, language, value | `translated_text`·`translated_html` 레코드별 번역. tablename은 필드를 소유한 테이블 |

모두 메타데이터 테이블(`update_synch=true`)이고 읽기·쓰기는 admin만 가능하다(`*` ACL). 사용자에게는 API 응답의 라벨·표시값으로만 나간다.

### Update Set (M2 캡처, M4 이관)
| 테이블 | 핵심 컬럼 |
|---|---|
| sys_update_set | name, state(in_progress/complete/ignore), application(scope), parent, description, completed_on |
| sys_update_entry | update_set, name(sys_update_name), table_name, target_sys_id, action(INSERT_OR_UPDATE/DELETE), payload(jsonb), base_mod_count, sequence |
| sys_user_preference | user, name, value (`sys_update_set` = 현재 Update Set) |
| sys_remote_update_set | name, origin_env, scope, state(loaded/previewed/committed/backed_out), description, manifest(jsonb), document(jsonb), checksum, committed_on, backed_out_on |
| sys_remote_update_entry | remote_update_set, name, table_name, target_sys_id, action, payload(jsonb), base_mod_count, sequence |
| sys_update_preview_problem | remote_update_set, entry, type(error/warning), code, description, allowed_resolutions, resolution(accept/skip) |
| sys_update_backout | remote_update_set, sequence, table_name, target_sys_id, existed, payload(jsonb, Commit 직전), mod_count_after |
| sys_update_version | name, table_name, target_sys_id, action, payload, source(로컬 세트), remote_update_set(Commit 출처), created_on (레코드별 버전 이력, 비교·복원용) |

### 감사·Journal·첨부 (M3/M8)
sys_audit(tablename, documentkey, fieldname, oldvalue, newvalue, user, reason, record_checkpoint, operation — M3 구현, P-11 §A), sys_journal_field(name, element_id, element, value), sys_attachment(table_name, table_sys_id, file_name, content_type, size_bytes, storage_key, hash)

### REST·연계 (M7)
sys_ws_definition, sys_ws_operation, sys_rest_message, sys_rest_message_fn, sys_credential(운영, password2 암호화, M7.3), sys_remote_instance(운영, M7.3), sys_oauth_client(운영), sys_api_log(운영, M7.2), sys_rest_test_collection·sys_rest_test(Explorer 테스트 컬렉션·케이스, 메타데이터·이관, M7.4), sys_rest_test_result(운영, 응답 본문 없음, M7.4). `sys_db_object.ws_access`(기본 true, false면 연계 토큰 Table API·OpenAPI 403, M7.4)

### 이벤트·작업 (M8)
sys_job(작업 큐: type, name, payload(비활성 필드 — API로 읽을 수 없음), state, run_at, priority, group_key, attempts, lease_*, run_user, impersonator, depth, mail_to(실제 실행 시험에서 이어진 작업의 메일 수신자 — M8.4e-2b), last_error — 쓰기는 JobStore만, P-12 §A.1), sysauto_script(예약 작업 정의: schedule, run_time, days_of_week, day_of_month, interval_minutes, run_at, time_zone, run_as(user_name), timeout_seconds, script — admin만), sysauto_run(실행 기록 — 쓰기는 실행기만), sysevent_register(이벤트 등록부: name, table_name, description), sysevent_script_action(이벤트를 받는 스크립트: event_name, table_name, condition, order, active, script), sysevent(발생 기록: name, table_name, document, parm1, parm2, user, state, processed_at — 쓰기는 EventService만), sys_email_account(메일 설정, 테넌트에 1건, 운영: mode, test_address, from_name, reply_to, server, host, port, security, username, password(password2), from_address), sys_email(메일 한 통의 현재 상태와 만든 알림(notification), 본문은 비활성 필드이며 발송하면 지움), sys_email_log(쌓기만 하는 발송 로그) — 메일과 로그의 쓰기는 EmailStore만, P-12 §B.7, sysevent_email_action(알림: 언제 send_when·action_insert/update·frequency·change_fields·event_name·condition·weight / 누구에게 recipient_users(user_name)·recipient_groups(이름)·recipient_fields·event_parm1/2·send_to_self / 무엇을 template·subject(translated_text)·body(translated_html)·variables(json), mandatory — admin만, P-12 §B.3), sysevent_email_template(제목·본문 템플릿: table_name, subject, body, layout), sys_email_layout(머리글·바닥글, body 변수 자리에 본문 — 기본 레이아웃 Default), sys_user_notification(내 알림 설정: 사용자가 끈 알림 user, notification — admin만 읽고 쓰기는 본인 설정 API만, P-12 §B.6), sys_approval_template(결재 양식: table_name, subject, fields(보여 주고 잠글 필드), manual — admin만, P-23), sys_approval_template_line(결재선 정의: template, order, kind, approver_type, approvers, rule, rule_value, reject_rule, due_hours, allow_final, agree_continue), sys_approval_request(결재 문서 APR: template, table_name, document, subject, requested_by, state, source, source_ref, snapshot, fields, chosen, current_order), sys_approval_line(결재선 진행: 양식 설정 복사 + state, started_on, due_on, overdue_on(기한이 지나 다시 알린 시각)), sys_approval(결재자별 요청: approver, state(전결은 final_approved), comments, decided_on, decided_by(대결이면 대결자)) — 결재 문서·진행·요청은 결재 엔진만 쓰고 admin만 읽음, sys_approval_delegate(결재 위임: user, delegate, starts, ends — 본인 것만 읽고 쓰며 위임받은 사람도 읽음, admin은 모두, P-23 §10), sys_workflow(워크플로우: name, table_name, description, active, current_version(엔진만), run_as, order — workflow_admin, active·run_as는 admin, P-13), sys_workflow_version(게시한 버전: workflow, version, definition, notes, published_by/on, actions(부르는 사용자 정의 액션 이름 — M8.4d-4a) — 엔진만 쓰고 바뀌지 않음, 캡처), sys_workflow_draft(초안: workflow, definition — 워크플로우 API만, 이관 안 함), sys_workflow_action(사용자 정의 액션: name, label, description, active, current_version — 캡처, M8.4d-4a), sys_workflow_action_version(게시한 액션 버전: action, version, definition, notes, published_by/on — 액션 API만 쓰고 바뀌지 않음, 캡처), sys_workflow_action_draft(액션 초안: action, definition — 액션 API만, 이관 안 함), sys_workflow_test(저장한 시험: workflow, name(워크플로우 안에서 유일), active, request(모의 실행 조건), expected(기대 결과), last_result/last_message/last_run_on(시험 실행이 쓰고 캡처하지 않음) — workflow_admin, 캡처, M8.4e-2a), sys_workflow_run(실행: workflow, version, table_name, document, status, stage, position, steps_run, started_by, run_as, trigger_type, depth, parent_run, action_version(사용자 정의 액션의 자식 실행 — M8.4d-4a), live_test_by·definition(실제 실행 시험: 시험한 사람과 정의, version은 비어 있음 — M8.4e-2b), context, error, started_on, ended_on), sys_workflow_step_run(스텝 기록: run, step_id, step_type(단계에 들어가면 stage), action, status, run_user, inputs, outputs, error) — 버전·초안·실행은 엔진만 쓰고 workflow_admin만 읽음 (P-13 §14.1), sys_workflow_task(사람이 하는 작업: run, workflow, step_id, label, table_name, document, state(open/completed/cancelled), assigned_to, assignment_group, outcome, comments, completed_by/on, due_on(기한), overdue(기한 지남 — M8.4d-3b) — 쓰기는 작업 API·엔진만, Table API는 workflow_admin만 읽음, P-13 §14.3), sys_assignment_rule(할당 규칙: name, table_name, condition, order, group, pick(group/least_busy), active — workflow_admin, 캡처, P-13 §6.3)

### SLA (M8.5, P-16)
sys_sla(정의: table_name, start/pause/stop_condition, start_field, target_type, duration_minutes, target_field, calendar, thresholds, assignee_field, group_field, notify_assignee·group·manager — admin만), sys_work_calendar(업무 시간표: time_zone, hours(json, 요일별 구간)), sys_holiday_calendar(휴일 달력), sys_holiday(calendar, start_date, end_date, repeat_yearly), sys_work_calendar_holidays(시간표 ↔ 휴일 달력), sys_sla_record(측정 기록, 운영: sla, document, state, breached, started_at, target_at, pauses, reached, definition(시작할 때의 정의), revision — 쓰기는 SLA 엔진만)

### 데이터 가져오기 (M9, P-14)
sys_import_source(정의: name, api_name(unique, 변경 불가), format, charset, delimiter, row_path, columns(json), split_column, roles, active), sys_transform_map(source, order, target_table, match_filter, on_match, on_no_match, on_empty_key, before_script), sys_transform_entry(map, order, target_field, value_from, source_column·constant_value·script, match_key, apply_on, on_empty, value_map, reference_field, on_invalid, date_format, time_zone, truncate. (map, target_field) unique) — 메타데이터, admin·script_admin. sys_import_set(number `IMP`, source, file_name, state(40자), requested_by, started_at(실행 표시), 건수 — 운영, 쓰기는 가져오기 서비스만, 올린 사람과 admin이 읽음), sys_import_row(import_set, sequence, row_number, data(json), state(pending·done·skipped·error), results(맵별 결과, 해석 오류 행은 null), error — 운영, 쓰기는 ImportRowStore만, admin만 읽음)

## M1 구현 메모
- 실제 DDL: `server/src/main/resources/db/migration/tenant/V2026113010*`. 자기 기술 레코드: `packages/baseline-core-*.json` (현재 1.11.0. P-07 이관 테이블 `V202612021000__update_set_transfer.sql`, P-08/P-09 UI 메타데이터 `V202612031000__ui_metadata.sql`·`V202612041000__ui_policy_client_script.sql`, P-10 Scripted REST `V202612051000__scripted_rest.sql`, P-10 OAuth·호출 로그 `V202612061000__oauth_api_log.sql`, P-10 자격증명·Outbound·원격 인스턴스 `V202612071000__outbound_credential.sql`).
- 메타데이터 테이블(=`update_synch=true`, `sys_scope`/`sys_update_name`/`sys_policy` 보유): sys_scope, sys_glide_object, sys_db_object, sys_dictionary, sys_choice, sys_number, sys_properties, sys_user_role, sys_user_role_contains, sys_security_acl, sys_security_acl_role, sys_script, sys_script_include. M5에서 추가: sys_ui_view, sys_ui_form, sys_ui_list, sys_app_application, sys_app_module(M5.1), sys_ui_policy, sys_ui_policy_action, sys_client_script, sys_ui_script(M5.2). M9에서 추가: sys_branding, sys_ui_page, sys_import_source, sys_transform_map, sys_transform_entry, sys_request_category, sys_request_form, sys_request_question, sys_portal_link.
- 참조 컬럼은 uuid + 인덱스(물리 FK 없음). PostgreSQL 예약어 컬럼(`user`, `group`, `unique` 등)은 항상 인용한다.

## 공통 기반 테이블
- `task`(확장 가능): number, state, short_description, description, priority, assigned_to, assignment_group, opened_by, opened_at, closed_at, due_date, active, approval — 업무성 앱 테이블은 `task`를 상속한다 (예: `x_vuln_finding`).
