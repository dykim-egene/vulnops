# P-06: 스크립트 엔진 — Business Rule, Script Include, System Property

> 상태: DRAFT · 마일스톤: M3 · 참조: ADR-003, `docs/platform/server-script-api.md`

## 1. 목적
테넌트가 서버 로직을 스크립트로 정의하고, 공통 로직은 Script Include 라이브러리로 만들어 여러 스크립트에서 재사용하게 한다.

## 2. 권한
| 역할 | 할 수 있는 것 |
|---|---|
| admin, script_admin | 스크립트 생성·수정·삭제, 백그라운드 스크립트 실행 |
| 그 외 | 실행 결과만 받음 (스크립트 조회 불가) |

## 3. 구성 요소
### Business Rule (`sys_script`)
- 시점: before / after / async / display(폼 로드 시 서버 계산값 전달) / query(조회 조건 추가)
- 조건: `condition`(encoded query) 또는 스크립트 조건
- 순서: `order` 오름차순, 같은 값이면 이름순
- 재귀 방지: 같은 레코드에 대한 BR 중첩 깊이 최대 10
### Script Include (`sys_script_include`)
- `api_name = {scope}.{name}`, 마지막 표현식이 내보내는 값
- `client_callable`, `access(public/package_private)`
- 의존: `include()`로 다른 Include 사용 가능, 순환 감지
### System Property (`sys_properties`)
- `gs.getProperty()`로 조회, 변경 시 캐시 무효화. `private=true`는 클라이언트 노출 금지.
### Background Script (관리 도구)
- admin이 임시 스크립트 실행, 결과·로그 표시, 실행 내역은 `sys_audit`에 남김. 운영 환경에서는 `script.background.enabled` 속성으로 차단 가능.

## 4. 비즈니스 규칙
- 스크립트 저장 시 구문 검사(컴파일) 실패면 저장 거부, 오류 위치 반환
- 런타임 오류: before BR 오류 → 트랜잭션 롤백 + 사용자에게 일반 메시지, 상세는 syslog
- 실행 제한: 동기 5초, async 60초 (속성으로 조정, 상한 있음)
- 스크립트 레코드 모두 `update_synch=true` (Update Set 캡처 대상)

## 5. API
| Method | Path | 설명 | 권한 |
|---|---|---|---|
| (Table API) | /api/v1/table/sys_script, sys_script_include | CRUD | script_admin |
| POST | /api/v1/script/validate | 구문 검사 `{script}` → 오류 목록 | script_admin |
| POST | /api/v1/script/background | 백그라운드 실행 | admin |
| POST | /api/v1/ajax/{apiName}/{method} | client_callable Include 호출 | ACL(execute) |

## 6. 화면
- 스크립트 편집기: Monaco, 서버 스크립트 API 자동완성(타입 정의 `.d.ts` 제공), 저장 전 검증
- Script Include 상세에 "이 Include를 사용하는 스크립트" 목록 (정적 분석: `include('…')` 검색)

## 7. 인수 조건
- [ ] before BR에서 cvss_score로 severity 설정 → Table API로 insert한 레코드에 반영
- [ ] BR이 `include('VulnUtils')` 사용 가능, 다른 스코프의 package_private Include는 거부
- [ ] 순환 include 시 명확한 오류
- [ ] 무한 루프 BR이 5초 내 중단되고 트랜잭션 롤백
- [ ] 스크립트에서 `Java.type('java.lang.Runtime')` 등 호스트 접근 시 실패
- [ ] 스크립트에서 ACL이 막은 레코드 조회 시 결과 없음
- [ ] client_callable=false Include를 /ajax로 호출 시 403

## 8. 범위 밖
- Client Script(P-08), Scripted REST(P-10), Flow/Workflow(P-13)

## 9. 결정 로그
- 2026-11-26: 초안
