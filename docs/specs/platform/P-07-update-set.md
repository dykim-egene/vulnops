# P-07: Update Set + 앱 패키지 + 환경 간 이관

> 상태: DRAFT · 마일스톤: M2(캡처) / M4(이관) · 참조: ADR-004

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
- 현재 Update Set: 사용자 기본설정 `sys_update_set`. 없으면 스코프별 `Default`. 상태가 complete인 세트에는 기록 불가.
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
### 원격 가져오기
- `sys_remote_instance`(대상 URL, 자격증명 → `sys_credential`)를 등록하고, 원격 환경의 complete 세트를 Table API로 받아옴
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
| GET | /api/v1/updateset/versions/{table}/{sysId} | 레코드 버전 이력 / diff |

## 7. 화면
- 상단바에 현재 Update Set 선택기 (스코프와 함께 항상 표시)
- Update Set 상세: 엔트리 목록(테이블, 레코드 표시명, 동작, 변경자, 시각), 엔트리별 JSON diff
- Remote Update Set: Preview 문제 목록과 해결 선택, Commit/Back out 버튼
- 레코드 폼의 "버전" 관련 목록: 버전 비교 및 복원

## 8. 인수 조건
- [x] 필드 추가 → 현재 Update Set에 sys_dictionary 엔트리 1건 생성
- [ ] 같은 스크립트를 3번 수정 → 엔트리 1건(최종 내용)
- [ ] 업무 레코드(취약점) 수정 → 엔트리 생성 안 됨
- [ ] dev에서 테이블+필드+폼+BR 생성 → Export → prod Import → Preview 문제 없음 → Commit → prod에 테이블과 DDL 생성, Table API로 CRUD 가능
- [ ] prod에서 같은 BR을 먼저 수정해 둔 경우 Preview에 충돌 warning
- [ ] Commit 도중 오류 시 전체 롤백
- [ ] Back out 후 대상 레코드가 Commit 이전 상태로 복원
- [x] complete 상태 세트에는 캡처 불가

## 9. 범위 밖
- 업무 데이터 이관(별도 Export/Import 도구), Git 연동(추후 검토)

## 10. 결정 로그
- 2026-11-26: 초안. 캡처는 M2, 이관은 M4
- 2026-12-01: M2 캡처 구현 상세는 P-03 §8에 둔다. Package Loader 적용분은 캡처하지 않는다. M2에서는 `GET/PUT /api/v1/updateset/current`만 구현한다
- 2026-12-01: M2 캡처 구현 (상세 결정은 P-03 결정 로그). `sys_update_version`·`sys_user_preference` 코어 테이블 추가
