# P-07: Update Set + 앱 패키지 + 환경 간 이관

> 상태: APPROVED (2026-12-02) · 마일스톤: M2(캡처) / M4(이관) / M7(원격 가져오기) · 참조: ADR-004

## 1. 목적
작업자가 개발계에서 변경한 메타데이터(테이블, 필드, 폼, ACL, 스크립트, 메뉴, REST 정의 …)를 작업 단위로 묶어 버전 관리하고, 검증 후 운영계에 적용한다.

## 2. 권한
| 역할 | 할 수 있는 것 |
|---|---|
| admin | Update Set 생성·전환·완료, Export, Import, Preview, Commit, Back out |
| 그 외 메타데이터 편집자 | 본인의 현재 Update Set 선택, 자신의 변경 확인 |

## 3. 캡처 (M2)
- 대상: `sys_db_object.update_synch=true`인 테이블의 레코드 insert/update/delete. 업무 데이터는 대상 아님.
- 위치: 레코드 엔진 쓰기 경로의 **같은 트랜잭션** 안에서 기록 (누락 방지)
- 현재 스코프: 사용자 기본설정 `vulnops.current_scope`, 없으면 global. 새 메타데이터 레코드는 현재 스코프로 만들고, 다른 스코프의 레코드는 바꿀 수 없다 (400, 스코프 전환 안내).
- 현재 Update Set: 스코프별 사용자 기본설정 `sys_update_set.{스코프 sys_id}`(예전 `sys_update_set`도 그 세트의 스코프에서 인정). 없으면 그 스코프의 `Default`. 상태가 complete인 세트에는 기록 불가.
- 같은 세트 안에서 같은 레코드(`sys_update_name`)를 여러 번 바꾸면 엔트리 1개로 덮어쓰고 `sequence` 갱신 (최종 상태만 이관)
- 엔트리 payload = 변경 후 레코드 전체(JSON). 삭제는 action=DELETE + 삭제 직전 payload
- 모든 변경은 `sys_update_version`에도 쌓아서 레코드별 버전 비교·특정 버전 복원 지원
- 스코프 규칙: 레코드 스코프와 Update Set 스코프가 다르면 저장 거부(“현재 Update Set의 스코프를 전환하세요”)

## 4. 이관 (M4)
### 흐름
`In progress → Complete → Export(JSON) 또는 원격 가져오기 → Loaded → Preview → (문제 해결) → Commit → (필요 시) Back out`
### Preview 검사
| 문제 | 유형 | 해결 선택 |
|---|---|---|
| 대상 환경 레코드가 base 이후 변경됨 (sys_mod_count 불일치) | warning | 원격 적용 / 건너뛰기 |
| 참조 대상 레코드 없음 (예: 필드의 reference 테이블 없음) | error | 선행 세트 적용 후 재검사 / 건너뛰기 |
| baseline protected 레코드 변경 | warning | 원격 적용 / 건너뛰기 |
| 스코프 미설치 | error | 해결 전 Commit 불가 |
| 패키지 checksum 불일치 | error | Commit 불가 |
- error가 하나라도 남아 있으면 Commit 버튼 비활성
### Commit
- 한 트랜잭션 + DDL 처리: 엔트리를 타입 순서(스코프 → 테이블 → 필드 → choice → 그 외)로 적용, `sys_dictionary` 적용 시 DDL 실행
- 적용 직전 대상 레코드 상태를 저장 → Back out 시 복원 (DDL로 생성된 컬럼은 비활성 처리만, 데이터 보존)
- 커밋된 엔트리는 대상 환경의 현재 Update Set에 다시 캡처하지 않음
### 원격 가져오기 (M7.3 DONE — 상세는 P-10 §6.7)
- `sys_remote_instance`(원본 URL, OAuth client credentials 자격증명 alias)를 등록하고, 원본의 `/api/v1/updateset/source/**`(연계 토큰 + Role `update_set_source`)에서 complete 세트 Export를 받아 Loaded로 만든다. 이후 Preview(checksum 검증)·Commit은 파일 Import와 같다
### 배치(Batch)
- 부모 Update Set 아래 자식 세트를 묶어 한 번에 Preview/Commit (순서 보장)

## 5. 앱 패키지
- 스코프 단위로 현재 메타데이터 전체를 패키지(JSON)로 Export → baseline/배포용
- 설치·업그레이드 = Package Loader(P-01)로 적용, 버전 비교로 업그레이드 경로 결정

## 6. API
| Method | Path | 설명 |
|---|---|---|
| (Table API) | /api/v1/table/sys_update_set, sys_update_entry | 조회·관리 |
| PUT | /api/v1/updateset/current | 현재 세트 변경 `{sysId}` |
| POST | /api/v1/updateset/{id}/complete | 완료 |
| GET | /api/v1/updateset/{id}/export | 패키지 JSON 다운로드 |
| POST | /api/v1/updateset/import | 패키지 업로드 → Loaded |
| POST | /api/v1/updateset/remote/{id}/preview | Preview 실행 |
| PATCH | /api/v1/updateset/remote/{id}/problems/{pid} | 문제 해결 선택 |
| POST | /api/v1/updateset/remote/{id}/commit | Commit |
| POST | /api/v1/updateset/remote/{id}/backout | Back out |
| GET | /api/v1/updateset/versions/{table}/{sysId} | 레코드 버전 이력 |
| GET | /api/v1/updateset/versions/{table}/{sysId}/diff?from=&to= | 버전 비교 (to 생략 = 현재 레코드) |
| POST | /api/v1/updateset/versions/{table}/{sysId}/restore | 버전 복원 `{versionId}` (현재 세트에 캡처) |
| GET | /api/v1/package/{scope}/export?version=X.Y.Z | 앱 패키지 Export (`type=application`) |

## 7. 화면
- 상단바에 현재 Update Set 선택기 (스코프와 함께 항상 표시) — M4. 아래 화면은 M5 범용 List/Form 렌더러 위에서
- Update Set 상세: 엔트리 목록(테이블, 레코드 표시명, 동작, 변경자, 시각), 엔트리별 JSON diff
- Remote Update Set: Preview 문제 목록과 해결 선택, Commit/Back out 버튼
- 레코드 폼의 "버전" 관련 목록: 버전 비교 및 복원

## 8. 인수 조건
- [x] 필드 추가 → 현재 Update Set에 sys_dictionary 엔트리 1건 생성
- [x] 같은 스크립트를 3번 수정 → 엔트리 1건(최종 내용)
- [x] 업무 레코드(취약점) 수정 → 엔트리 생성 안 됨 (task로 검증, 취약점 테이블은 M6)
- [x] dev에서 테이블+필드+폼+BR 생성 → Export → prod Import → Preview 문제 없음 → Commit → prod에 테이블과 DDL 생성, Table API로 CRUD 가능 (폼은 P-08 이후, 테넌트 demo → us_tgt로 검증)
- [x] prod에서 같은 BR을 먼저 수정해 둔 경우 Preview에 충돌 warning
- [x] Commit 도중 오류 시 전체 롤백 (DDL 포함)
- [x] Back out 후 대상 레코드가 Commit 이전 상태로 복원
- [x] complete 상태 세트에는 캡처 불가

## 9. 범위 밖
- 업무 데이터 이관(별도 Export/Import 도구), Git 연동(추후 검토)

## 10. 결정 로그
- 2026-11-26: 초안. 캡처는 M2, 이관은 M4
- 2026-12-01: M2 캡처 구현 상세는 P-03 §8에 둔다. Package Loader 적용분은 캡처하지 않는다. M2에서는 `GET/PUT /api/v1/updateset/current`만 구현한다
- 2026-12-01: M2 캡처 구현 (상세 결정은 P-03 결정 로그). `sys_update_version`·`sys_user_preference` 코어 테이블 추가
- 2026-12-02: M4 승인·구현. 범위: 완료·Export·Import(파일)·Preview·Commit·Back out, 배치, 앱 패키지 Export, 버전 이력·diff·복원, 상단바 선택기. 원격 가져오기는 M7(P-10 자격증명·Outbound REST 이후), Update Set 상세·Remote 화면은 M5 범용 렌더러로. `./gradlew packageExport`는 M6(x_vuln 생성 시)
- 2026-12-02: Export 형식 = ADR-004 패키지 (`type=update_set`, manifest에 `originEnv`(`vulnops.instance.name`)·`description` 추가). payload에서 표준 컬럼·`sys_scope`·`sys_policy`를 뺀다 (스코프는 manifest.scope로 대상에서 결정). 배치는 부모를 내보내면 자식(재귀)이 완료 순서로 한 패키지에 합쳐지고, 같은 레코드는 마지막 payload + 처음 base_mod_count. 자식이 모두 complete이고 같은 스코프여야 한다. Default 세트는 완료 불가, 완료 시 그 세트를 고른 사용자 기본설정은 지운다
- 2026-12-02: Import는 JSON 본문 10MB 제한, 형식 오류만 400. checksum 불일치는 Loaded로 저장하고 Preview에서 해결 불가 error로 보고 (Commit 불가). 엔트리는 `sys_remote_update_entry`에 저장
- 2026-12-02: Preview — error(해결 불가): CHECKSUM_MISMATCH, SCOPE_NOT_INSTALLED / error(skip만): TABLE_MISSING, FIELD_MISSING, REFERENCE_MISSING, SCRIPT_SYNTAX_ERROR / warning(accept·skip): PAGE_BECOMES_PUBLIC(새로 공개되는 UI 페이지, P-20) · TARGET_MODIFIED(대상 mod_count ≠ base, 또는 base 없는데 대상에 이미 다른 내용으로 있음), PROTECTED_RECORD. 대상이 이미 같은 내용이면 문제 아님. Commit은 모든 문제에 해결 선택이 있어야 한다. Preview를 다시 하면 해결 선택은 초기화
- 2026-12-02: Commit — 적용 순서·쓰기 변환은 Package Loader와 공유(`PackageLoader.referenceOrder`, `RecordPackageWriter.input`). 레코드 엔진 system 권한(작성자는 실행한 admin), 현재 세트 캡처 없음, `sys_update_version`에 `remote_update_set` 출처로 기록. DELETE 엔트리는 대상에 없으면 무시(테이블 삭제가 부속 메타데이터를 먼저 정리). 실패 시 전체 롤백 + 409 COMMIT_FAILED
- 2026-12-02: Back out — Commit 직전 상태를 `sys_update_backout`에 저장(적용 전 일괄 스냅샷 + Commit 후 mod_count). 복원: Commit이 만든 레코드 역순 삭제(필드는 비활성, 테이블은 DROP — 그 테이블의 부속 메타데이터는 테이블 삭제가 정리) → 바뀐·지운 레코드 정순 복원. Commit 이후 다시 바뀐 레코드가 있으면 409 BACKOUT_SUPERSEDED, Commit이 만든 테이블에 데이터가 있으면 409 BACKOUT_DATA_EXISTS (전체 거부)
- 2026-12-02: 테이블 생성 시 자동으로 만드는 표준 필드 딕셔너리·번호 규칙의 sys_id를 테이블 sys_id에서 정해지는 이름 기반 UUID로 바꾼다(`SysIds.derived`). 대상 환경에서 sys_db_object Commit이 만든 레코드와 패키지의 같은 레코드가 일치해야 이관이 충돌 없이 된다. 이 변경 전에 만든 테이블은 이관 시 표준 필드가 중복될 수 있다 (로컬 개발 데이터만 해당)
- 2026-12-02: 이관 상태 테이블(`sys_remote_update_set`, `sys_remote_update_entry`, `sys_update_preview_problem`, `sys_update_backout`)은 Update Set 엔진 내부 쓰기(캡처와 같은 취급), 레코드 엔진에는 system 관리 테이블로 등록해 Table API는 조회만. 이관·버전 API는 admin 전용
- 2026-12-09: 스코프별 Default 세트를 처음 기록할 때가 아니라 미리 만든다. 테넌트를 만들거나 올릴 때 모든 스코프에, 새 스코프를 만들면 같은 트랜잭션에서 만든다 (`DefaultUpdateSets`). 아무것도 기록하지 않은 테넌트에서는 진행 중인 세트가 없어 상단바에서 고를 세트가 없었다 (사용자 보고)
- 2026-12-09: 상단바에 현재 스코프 선택기를 둔다 (사용자 결정). 기본은 global이고 마지막으로 고른 스코프가 남는다. Update Set 선택기는 현재 스코프의 진행 중인 세트만 보여 주고, 스코프를 바꾸면 그 스코프에서 마지막으로 고른 세트(없으면 Default)가 현재 세트가 된다. 세트를 고르면 세트의 스코프가 현재 스코프가 된다. 새 메타데이터 레코드는 현재 스코프로 만들고, 현재 스코프가 아닌 레코드를 바꾸면 400으로 막는다 (서비스나우와 같은 방식, 사용자 결정). 사용자가 없는 서버 작업은 레코드 스코프의 Default에 기록한다. API: `GET/PUT /api/v1/updateset/scope`, `/current` 응답에 `scope`
- 2026-12-09: 스코프와 Update Set은 Role이 하나 이상 있는 사용자(fulfiller)면 누구나 고른다 (사용자 결정). Role이 없는 사용자는 403. `sys_scope`·`sys_update_set` 테이블 읽기 권한은 그대로 admin이고, 선택기는 필요한 값만 주는 전용 API(`GET /api/v1/updateset/scopes`, `/in-progress`)를 쓴다
- 2026-12-15: 서로를 가리키는 레코드의 Commit (M8.4f). 워크플로우와 게시 버전은 서로 참조해서 적용 순서만으로는 새 환경에 넣을 수 없었다. 아직 적용하지 않은 엔트리를 가리키는 선택 참조는 비워서 넣고, 모든 엔트리를 적용한 뒤 같은 트랜잭션에서 채운다. 버전 이력은 최종 값만 남긴다. 결재선처럼 이름으로 Role·그룹을 가리키는 레코드는 그 Role·그룹 뒤에 적용한다. Package Loader(`application` 패키지)에는 순환 참조 처리가 아직 없다
