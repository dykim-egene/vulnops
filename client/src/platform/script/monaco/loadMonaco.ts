/** Monaco 지연 로드 (P-08 §6.3). Worker를 못 쓰는 환경(jsdom 테스트 등)에서는 거부하고 위젯은 textarea로 남는다. */

type Setup = typeof import('./monacoSetup');

let loading: Promise<Setup> | null = null;

export function loadMonaco(): Promise<Setup> {
  if (typeof Worker === 'undefined') return Promise.reject(new Error('Web Workers are not available'));
  loading ??= import('./monacoSetup').then((m) => {
    m.setup();
    return m;
  });
  return loading;
}
