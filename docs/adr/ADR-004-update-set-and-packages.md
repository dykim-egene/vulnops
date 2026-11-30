# ADR-004: Update Set과 앱 패키지를 같은 형식으로

- 상태: ACCEPTED (2026-11-30, P-01 착수 시 승인)
- 날짜: 2026-11-26

## 결정
- 메타데이터 변경 이력(Update Set), 환경 간 이관 파일, 기본 레코드(Seed), 앱 배포 패키지를 **하나의 JSON 패키지 형식**으로 통일한다.
- 형식: `manifest`(이름, 스코프, 버전, 생성 환경, 체크섬, 의존 패키지) + `entries[]`(테이블, sys_id, 동작, 변경 후 전체 레코드, base mod_count)
- 따라서 M1의 "기본 레코드 스크립트"는 SQL INSERT가 아니라 `server/src/main/resources/packages/*.json` 패키지이며, Package Loader가 Update Set Commit과 같은 엔진으로 적용한다.
- 물리 스키마 중 코어 `sys_` 테이블만 Flyway로 관리한다. 그 밖의 테이블은 패키지 안의 `sys_db_object`/`sys_dictionary` 레코드가 커밋될 때 DDL로 생성된다.

## 이유
- 적용 엔진이 하나면 Seed, 앱 설치, 이관이 같은 테스트로 검증된다.
- 개발계에서 만든 앱을 그대로 패키지로 내보내 baseline으로 넣을 수 있다.

## 환경 모델
- 환경 = 독립 배포(dev / stg / prod 각각 별도 compose 스택 또는 클러스터)
- 이관 방식: (1) 패키지 파일 업로드, (2) 원격 환경에서 완료된 Update Set 가져오기(환경 간 연계 자격증명 필요), (3) CI에서 `packageApply` 실행
