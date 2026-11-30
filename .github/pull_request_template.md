## 요약
<!-- 무엇을, 왜 바꿨는지 1~3줄 -->

## 관련 spec / 마일스톤
- spec: <!-- 예: docs/specs/platform/P-03-record-engine.md -->
- 마일스톤: <!-- 예: M2 -->

## 변경 내용
-

## 확인한 것
- [ ] server: `./gradlew spotlessCheck test` 통과
- [ ] client: `npm run lint && npm run typecheck && npm run test -- --run` 통과
- [ ] spec 체크박스·결정 로그 갱신 (spec과 다르게 구현한 부분이 있으면 기록)
- [ ] Flyway 변경은 expand/contract 원칙 준수 (컬럼 삭제·이름 변경 없음, 머지된 마이그레이션 수정 없음)
- [ ] 레코드 엔진(`RecordService`)을 우회하는 SQL 없음
- [ ] 비밀값·`.env`·토큰이 커밋·로그에 포함되지 않음
- [ ] 새 라이브러리 추가 시 승인 및 취약점 확인

## 스크린샷 / 참고
