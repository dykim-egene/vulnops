import type { Plugin } from 'vite';

/**
 * CSP (P-08 §8.2, ADR-003). nginx(`docker/nginx/default.conf.template`)와 같은 값을 Vite dev·preview 서버에도 붙인다.
 * - 페이지: eval 없음(`script-src 'self'`), Worker는 같은 출처 파일만. Monaco가 `<style>`을 주입하므로 style만 inline 허용.
 * - Client Script Worker 응답: 스크립트 컴파일용 `'unsafe-eval'`만 허용하고 네트워크·하위 Worker 금지.
 */
export const PAGE_CSP = [
  "default-src 'self'",
  "script-src 'self'",
  "worker-src 'self'",
  "style-src 'self' 'unsafe-inline'",
  "img-src 'self' data:",
  "font-src 'self' data:",
  "connect-src 'self'",
  "object-src 'none'",
  "base-uri 'self'",
  "form-action 'self'",
  "frame-ancestors 'none'",
].join('; ');

export const WORKER_CSP = "default-src 'none'; script-src 'self' 'unsafe-eval'; connect-src 'none'; worker-src 'none'";

/** dev: `/src/platform/script/clientScriptWorker.ts?…`, build: `/assets/clientScriptWorker-[hash].js` */
export const isClientScriptWorker = (url: string): boolean => /\/clientScriptWorker[-.][^/]*$/.test(url.split('?')[0] ?? '');

/**
 * @param pageCsp dev 서버는 React Fast Refresh 인라인 스크립트가 있어 페이지 CSP를 붙이지 않는다 (preview·nginx만)
 */
export function cspPlugin(): Plugin {
  const middleware = (pageCsp: boolean) => (req: { url?: string }, res: { setHeader(n: string, v: string): void }, next: () => void) => {
    const url = req.url ?? '';
    if (isClientScriptWorker(url)) res.setHeader('Content-Security-Policy', WORKER_CSP);
    else if (pageCsp && !url.startsWith('/api/') && !url.startsWith('/assets/')) res.setHeader('Content-Security-Policy', PAGE_CSP);
    next();
  };
  return {
    name: 'vulnops-csp',
    configureServer(server) {
      server.middlewares.use(middleware(false));
    },
    configurePreviewServer(server) {
      server.middlewares.use(middleware(true));
    },
  };
}
