# ADR-003: 스크립트 실행 샌드박스

- 상태: PROPOSED (PoC 후 확정)
- 날짜: 2026-11-26

## 배경
테넌트 관리자가 작성한 JavaScript가 서버(Business Rule, Script Include, Scripted REST)와 다른 사용자의 브라우저(Client Script)에서 실행된다. 멀티테넌트 SaaS에서 이는 RCE, 테넌트 간 데이터 접근, 저장형 XSS, 토큰 탈취 위험이다.

## 결정
### 서버
- GraalJS(GraalVM Polyglot API)를 임베드. `Context`마다:
  - Java 호스트 접근 차단(`allowHostAccess` 최소화, 노출 객체는 `@HostAccess.Export` 메서드만)
  - 파일·프로세스·네트워크·스레드 생성 차단
  - 실행 시간 제한(기본 5초, 비동기 작업 60초), 문장 수/메모리 제한
  - 노출 API: `Record`, `gs`, `include()`, `RestMessage` (`docs/platform/server-script-api.md`)
- 사용할 GraalVM 배포판에서 지원하는 샌드박스 정책 수준을 PoC로 확인하고 이 문서에 기록한다.
- 스크립트는 **실행 사용자 권한**으로 동작하고 ACL을 그대로 적용받는다. 권한 상승 API 없음.
- 컴파일된 소스는 `sys_id + sys_mod_count` 키로 캐시.

### 클라이언트
- Client Script는 전용 Web Worker 안에서 실행 (DOM·쿠키·토큰 접근 불가, `fetch` 차단).
- 폼 조작은 메시지 기반 `form` API로만 (`docs/platform/client-script-api.md`). 서버 호출은 `callInclude()` 한 가지 경로로만 허용하며 서버에서 ACL 적용.
- 통신이 비동기이므로 onSubmit은 `Promise<boolean>`을 반환한다.
- CSP: `script-src 'self'`, `eval`은 Worker 내부에서만.

### 공통
- 클라이언트 검증은 UX용이다. 필수값·무결성은 서버(Business Rule/Data Policy)에서 다시 검증한다.

## PoC 체크리스트
- [ ] 서버 스크립트에서 `java.lang.Runtime` 접근 시도 차단
- [ ] 무한 루프 스크립트가 제한 시간 내 중단
- [ ] Client Script에서 `document.cookie`, `fetch`, `importScripts` 외부 URL 접근 불가
