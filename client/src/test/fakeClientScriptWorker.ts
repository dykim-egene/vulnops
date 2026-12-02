import { createRuntime } from '../platform/script/clientScriptRuntime';
import { compileClientScript, errorPosition, runGlobalScript } from '../platform/script/scriptCompiler';
import type { WorkerLike } from '../platform/script/workerBridge';

/**
 * jsdom에는 Worker가 없으므로 같은 런타임을 메시지 복제(structuredClone)·비동기 전달로 연결한 가짜 Worker.
 * 격리(CSP·전역 제거)·시간 제한은 Playwright E2E(`e2e/clientScriptSandbox.spec.ts`)에서 검증한다.
 */
export function fakeClientScriptWorker(): WorkerLike & { terminated: boolean; sent: unknown[] } {
  const like: WorkerLike & { terminated: boolean; sent: unknown[] } = {
    terminated: false,
    sent: [],
    onmessage: null,
    onerror: null,
    postMessage(m) {
      if (like.terminated) return;
      const copy = structuredClone(m);
      setTimeout(() => runtime.receive(copy), 0);
    },
    terminate() {
      like.terminated = true;
    },
  };
  const runtime = createRuntime(
    (m) => {
      if (like.terminated) return;
      const copy = structuredClone(m);
      like.sent.push(copy);
      setTimeout(() => like.onmessage?.({ data: copy }), 0);
    },
    { compile: compileClientScript, runGlobal: runGlobalScript, position: (e) => errorPosition(e) },
  );
  return like;
}
