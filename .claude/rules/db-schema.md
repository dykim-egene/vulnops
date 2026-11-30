---
paths:
  - "server/src/main/resources/db/**"
  - "server/src/main/resources/packages/**"
  - "server/src/main/java/**/platform/dictionary/**"
  - "server/src/main/java/**/platform/updateset/**"
---

# DB 스키마·기본 레코드 규칙

- 먼저 `docs/platform/core-schema.md`와 `docs/specs/platform/P-01-core-schema.md`를 읽는다.
- Flyway에는 코어 sys_ 테이블 DDL만. 앱/사용자 정의 테이블은 sys_dictionary 레코드 → DDL 생성기로.
- 모든 코어 테이블에 표준 컬럼 포함. 메타데이터 테이블은 sys_scope, sys_update_name, sys_policy 포함.
- Flyway로 코어 테이블을 추가·변경하면 **같은 PR에서** baseline 패키지의 sys_db_object/sys_dictionary도 갱신한다 (정합성 테스트가 실패함).
- baseline 레코드 sys_id는 고정 UUID. 새로 만들 때 `./gradlew newSysId`로 생성해서 기입 (임의 문자열 금지).
- 패키지 JSON은 `entries`를 테이블 → sys_id 순으로 정렬해서 커밋 (diff 안정성).
- DDL 생성기: 컬럼 추가는 nullable로 생성 후 기본값 채우기, 타입 축소 변경 금지, 컬럼 삭제는 비활성 처리.
