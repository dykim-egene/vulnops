import type { WorkerLike } from './workerBridge';

/** 브리지를 만들 수 있는 환경인지 (jsdom 등 Worker 없는 환경은 스크립트 없이 폼만 동작) */
export const canRunScripts = (): boolean => typeof Worker !== 'undefined';

/** 폼 전용 모듈 Worker (같은 출처 파일, Blob/data URL 금지 — P-08 §8.1) */
export function createClientScriptWorker(): WorkerLike {
  const worker = new Worker(new URL('./clientScriptWorker.ts', import.meta.url), { type: 'module', name: 'client-script' });
  const like: WorkerLike = {
    postMessage: (m) => worker.postMessage(m),
    terminate: () => worker.terminate(),
    onmessage: null,
    onerror: null,
  };
  worker.onmessage = (e: MessageEvent<unknown>) => like.onmessage?.({ data: e.data });
  worker.onerror = (e) => like.onerror?.(e);
  return like;
}
