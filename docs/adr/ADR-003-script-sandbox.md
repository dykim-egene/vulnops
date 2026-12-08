# ADR-003: 스크립트 실행 샌드박스

- 상태: ACCEPTED (서버 PoC 2026-12-01, 클라이언트 PoC 2026-12-02 — P-08 §8.5, Playwright)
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
- (2026-12-08 추가) UI 페이지(P-20) 스크립트는 DOM이 필요해 Worker 대신 권한 없는 프레임에서 실행한다. ADR-009.

### 공통
- 클라이언트 검증은 UX용이다. 필수값·무결성은 서버(Business Rule/Data Policy)에서 다시 검증한다.

## PoC 체크리스트
- [x] 서버 스크립트에서 `java.lang.Runtime` 접근 시도 차단
- [x] 무한 루프 스크립트가 제한 시간 내 중단
- [x] Client Script에서 `document.cookie`, `fetch`, `importScripts` 외부 URL 접근 불가

## 서버 PoC 결과 (2026-12-01, `ScriptSandboxPocTests`)
- 배포판: **GraalJS Community 25.0.5** (`org.graalvm.polyglot:polyglot`, `js-community`), 표준 OpenJDK 21 → JIT 없이 인터프리터 모드. 공유 `Engine` + 실행마다 새 `Context`.
- 정책: `SandboxPolicy.CONSTRAINED`. 호스트 접근(`Java.type`, `Packages`, `java`)·파일 IO(`load('/etc/passwd')`)·프로세스·스레드 생성이 차단됨을 확인. 추가로 `js.load=false`, `js.print=false`로 전역 자체를 제거한다.
- 실행 시간: 감시 스케줄러가 제한 시간 후 `context.close(true)` → `PolyglotException.isCancelled()`. 보조로 `ResourceLimits.statementLimit` (→ `isResourceExhausted()`).
- 구문 검사: `context.parse()` → `isSyntaxError()` + 줄/열 위치.
- 성능(개발 PC): 1e6 반복 루프 약 0.5초, 컨텍스트 생성+간단 eval 평균 약 3ms. BR 용도로 충분.
- 한계: Community/CONSTRAINED는 **힙 메모리 상한이 없다** (MaxHeapMemory·MaxCPUTime은 Oracle GraalVM ISOLATED 이상). 대량 할당 스크립트는 JVM 전체에 영향 가능 → 시간 제한·문장 수 제한으로 완화하고, 스크립트 편집 권한을 admin/script_admin으로 한정한다. 멀티테넌트 상용 운영 전(M11) ISOLATED 전환 여부를 다시 검토한다.

## 클라이언트 PoC 결과 (2026-12-02, `client/e2e/clientScriptSandbox.spec.ts`, Chromium + `vite preview` + nginx와 같은 CSP)
- 구조: 폼당 모듈 Worker 1개(`platform/script/clientScriptWorker.ts`, 같은 출처 빌드 파일 `assets/clientScriptWorker-[hash].js`). 스크립트는 Worker 안에서만 `new Function`(Client Script, 스크립트별 스코프)·간접 eval(전역 UI Script)로 컴파일한다. 컴파일 코드는 `scriptCompiler.ts` 한 파일에만 두고 eslint `no-new-func` 예외도 그 파일만.
- CSP: 페이지 `default-src 'self'; script-src 'self'; worker-src 'self'; style-src 'self' 'unsafe-inline'; …; frame-ancestors 'none'` (Monaco가 `<style>`을 주입해 style만 inline 허용, 사용자 승인). Worker 응답 `default-src 'none'; script-src 'self' 'unsafe-eval'; connect-src 'none'; worker-src 'none'`. 값은 `client/config/csp.ts`와 `docker/nginx/default.conf.template`에 같이 둔다.
- 전역 제거: 사용자 코드 실행 전 `fetch`, `XMLHttpRequest`, `WebSocket(Stream)`, `WebTransport`, `EventSource`, `importScripts`, `indexedDB`, `caches`, `BroadcastChannel`, `Worker`, `SharedWorker`, `Request`, `postMessage`를 전역·프로토타입 체인에서 지우고 `undefined`(쓰기·재정의 불가)로 고정. `postMessage`를 지워 스크립트가 메인 스레드 메시지를 직접 위조하지 못한다(명령은 `form` API로만).
- 결과 (모두 통과):
  - `document`·`localStorage`·`fetch`·`postMessage` = undefined, 프로토타입 체인에도 `fetch` 없음
  - `XMLHttpRequest`·`importScripts('https://…')`·`new WebSocket`·`new EventSource`·`new Worker`·`new SharedWorker` 모두 실패
  - `import('https://…')` 실패(Worker CSP `script-src 'self'`), `import('/api/v1/table/sys_user')`는 실패하고 인증 헤더 없는 요청이라 API는 401 (토큰은 메인 스레드 메모리에만)
  - onChange 무한 루프 → 1초 후 Worker 종료·재생성, 그 스크립트만 이 폼 세션에서 비활성화, 다른 스크립트·폼은 계속 동작 (admin에게 경고)
  - 스크립트 메시지의 HTML(`<img onerror>`, `<script>`)은 텍스트로만 표시, 허용 목록 밖 메시지는 메인에서 버림(`workerBridge.validateWorkerMessage`·`validateCommand` 단위 테스트)
  - 페이지에 주입한 인라인 스크립트는 `script-src-elem` 위반으로 차단. Monaco(편집기·언어 Worker)는 페이지 CSP 아래에서 위반 없이 동작
- 한계: Worker는 같은 출처 동적 `import()`를 CSP로 막을 수 없다(`script-src 'self'`) — 인증이 쿠키가 아닌 메모리 Bearer 토큰이라 401로 끝나는 것에 기댄다. 쿠키 인증을 도입하면 이 가정이 깨지므로 다시 검토한다. 시간 제한은 메인 스레드 타이머 + `terminate()`라 Worker 안에서 동기 무한 루프도 끊는다. 클라이언트 검증은 UX이며 서버가 다시 검증한다.

