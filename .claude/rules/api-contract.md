---
paths:
  - "server/src/main/java/**/platform/rest/**"
  - "server/src/main/java/**/api/**"
  - "client/src/api/**"
---

# API 계약 규칙

## 경로 체계
| 종류 | 경로 |
|---|---|
| Table API | `/api/v1/table/{table}[/{sys_id}]` |
| 집계 | `/api/v1/stats/{table}` |
| 플랫폼 기능 API | `/api/v1/{기능}/...` (updateset, script, ajax, attachment ...) |
| Scripted REST | `/api/v1/x/{scope}/{api_id}[/v{n}]/{path}` |
| 운영자(테넌트 관리) | `/api/platform/...` (platform 스키마, 운영자 인증) |
| OAuth | `/oauth/token` |

## 응답
- 성공: `{ "result": <object | array> }`
- 목록 페이징: 쿼리 `limit`/`offset`, 헤더 `X-Total-Count`, `Link`
- 참조 필드 `display_value=all`: `{ "value": "<sys_id>", "display_value": "홍길동", "link": "/api/v1/table/sys_user/<sys_id>" }`

## 에러 (RFC 9457 Problem Details)
```json
{ "type": "about:blank", "title": "Invalid state transition", "status": 409,
  "code": "RECORD_ABORTED", "detail": "...", "errors": [{ "field": "...", "message": "..." }] }
```
- 400 검증 / 401 / 403 ACL 거부 / 404 없음 / 409 `sys_mod_count` 충돌 또는 BR abort / 422 스크립트 구문 오류

## 기타
- 시간: ISO-8601 UTC. 필드명은 딕셔너리 element 그대로(snake_case).
- 플랫폼 기능 API는 OpenAPI 어노테이션 필수. Table API 스키마는 딕셔너리에서 자동 생성.
