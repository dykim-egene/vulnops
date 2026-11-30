# ADR-002: 폼 정의는 JSON, 스크립트는 별도 레코드

- 상태: ACCEPTED
- 날짜: 2026-11-26

## 결정
- 폼 레이아웃은 선언형 JSON으로 정의하고 `form-definition.schema.json`(JSON Schema)으로 검증한다.
- Jelly 같은 실행형 XML 템플릿은 쓰지 않는다 (서버에서 테넌트 작성 코드가 렌더링 중 실행되는 구조 회피, React SPA와 충돌, Apache Commons Jelly는 개발 활동이 낮음).
- 동적 동작은 세 계층으로 나눈다.
  1. `layout`: 섹션·필드 배치 (코드 없음)
  2. `sys_ui_policy`: 조건 → 표시/필수/읽기전용 (코드 없음, 우선 사용)
  3. `sys_client_script`: onLoad / onChange(field) / onSubmit 스크립트 (샌드박스, ADR-003)
- 스크립트는 레이아웃 JSON 안이 아니라 별도 레코드(테이블·뷰·타입·필드·순서)로 저장한다. ServiceNow `sys_script_client`와 같은 구조.

## 이유
- 레이아웃과 스크립트를 분리해야 뷰 간 스크립트 공유, Update Set 단위 이관, diff가 깔끔하다.
