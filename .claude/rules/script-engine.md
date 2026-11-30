---
paths:
  - "server/src/main/java/**/platform/script/**"
  - "client/src/platform/script/**"
  - "server/src/main/resources/packages/**"
---

# 스크립트 엔진 규칙

- 먼저 `docs/adr/ADR-003-script-sandbox.md`, `docs/platform/server-script-api.md`를 읽는다.
- 스크립트에 새 API를 노출할 때는 server-script-api.md(또는 client-script-api.md)를 같은 PR에서 갱신하고, Monaco 자동완성용 `.d.ts`도 갱신한다.
- 노출 객체는 `platform/script/api/` 안에만, `@HostAccess.Export` 메서드만. 컬렉션·Java 객체를 그대로 반환하지 말고 JS 값으로 변환.
- 새 API마다 샌드박스 탈출·ACL 우회 테스트를 함께 작성.
- 패키지 안 스크립트(BR, Script Include)는 공통 로직을 Script Include로 분리하고 `include()`로 사용. 같은 로직을 여러 BR에 복사하지 않는다.
- Script Include는 마지막 표현식으로 단일 심볼을 내보낸다. 이름 = 심볼명.
