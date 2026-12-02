import { createRuntime } from './clientScriptRuntime';
import { compileClientScript, errorPosition, runGlobalScript } from './scriptCompiler';
import type { MainToWorker, WorkerToMain } from './workerProtocol';

/**
 * Client Script 전용 모듈 Worker (P-08 §8.1·§8.2). 같은 출처 파일로만 만든다 (Blob/data URL 금지).
 * 응답 CSP: `default-src 'none'; script-src 'self' 'unsafe-eval'; connect-src 'none'; worker-src 'none'`.
 *
 * 방어 심화: 사용자 코드 실행 전에 네트워크·저장소·하위 Worker API를 전역과 프로토타입 체인에서 지운다.
 * `postMessage`도 지워 스크립트가 메인 스레드에 직접 메시지를 위조하지 못하게 한다 (명령은 `form` API로만).
 */

interface Scope {
  postMessage(message: unknown): void;
  addEventListener(type: 'message', listener: (e: MessageEvent<MainToWorker>) => void): void;
}

const scope = globalThis as unknown as Scope;
const post = scope.postMessage.bind(scope);
const listen = scope.addEventListener.bind(scope);

const BLOCKED_GLOBALS = [
  'fetch',
  'XMLHttpRequest',
  'WebSocket',
  'WebSocketStream',
  'WebTransport',
  'EventSource',
  'importScripts',
  'indexedDB',
  'caches',
  'BroadcastChannel',
  'Worker',
  'SharedWorker',
  'Request',
  'postMessage',
] as const;

function harden(target: object) {
  for (const name of BLOCKED_GLOBALS) {
    for (let o: object | null = target; o; o = Object.getPrototypeOf(o) as object | null) {
      const d = Object.getOwnPropertyDescriptor(o, name);
      if (d?.configurable) Reflect.deleteProperty(o, name);
    }
    try {
      Object.defineProperty(target, name, { value: undefined, writable: false, configurable: false });
    } catch {
      // 지울 수 없는 속성은 CSP(connect-src·worker-src 'none')가 막는다
    }
  }
}

harden(globalThis);

const runtime = createRuntime((m: WorkerToMain) => post(m), {
  compile: compileClientScript,
  runGlobal: runGlobalScript,
  position: (e) => errorPosition(e),
});

Object.defineProperty(globalThis, 'form', { value: runtime.form, writable: false, configurable: false });

listen('message', (e) => runtime.receive(e.data));
