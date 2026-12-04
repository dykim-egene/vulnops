---
name: implement-feature
description: docs/specs/platform/P-XX 또는 docs/specs/apps/A-XX 명세를 구현할 때 사용. "P-07 구현해줘", "A-01 패키지 만들어줘" 같은 요청.
---

# 기능 구현 절차

1. spec을 읽고 상단의 마일스톤을 확인한다. `docs/ROADMAP.md`에서 앞 마일스톤이 미완료면 멈추고 보고한다.
2. spec이 APPROVED가 아니면 모호한 점을 질문 목록으로 먼저 제시한다. 참조된 ADR과 `docs/platform/*.md`도 읽는다.
3. 변경 파일 목록과 순서를 계획으로 제시하고 승인받는다.

## 플랫폼 기능 (P-XX)
1. 코어 테이블 필요 시: Flyway 마이그레이션 + baseline 패키지의 sys_db_object/sys_dictionary 갱신
2. 플랫폼 서비스 구현 (쓰기는 반드시 RecordService 경로)
3. 테스트: 테넌트 격리, ACL, BR 순서, Update Set 캡처, (스크립트 관련 시) 샌드박스 탈출
4. 기능 API + OpenAPI
5. 관리 화면은 가능하면 범용 List/Form 렌더러로, 불가능할 때만 `platform/admin` 전용 화면
6. `./gradlew test`, `npm run lint && npm run typecheck && npm run test`

## 앱 (A-XX)
1. Java/React 코드를 만들지 않는다. 메타데이터 레코드로만 구성.
2. 순서: 스코프 → 테이블·필드·choice → Role·ACL → Script Include → BR → 폼/리스트/UI Policy/Client Script → 메뉴 → Scripted REST
3. 결과물: `apps/{scope}/{scope}-{version}.json` (type=update_set + sys_scope 레코드, Update Set Import로 설치 — A-01 §10)
4. 패키지 설치 통합 테스트로 인수 조건 검증
5. 플랫폼 기능이 부족하면 구현하지 말고 부족한 기능 목록으로 보고

## 마무리
- spec 인수 조건 체크, 결정 로그 추가, 변경 요약과 남은 이슈 보고
