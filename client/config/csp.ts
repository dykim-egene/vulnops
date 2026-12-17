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

/**
 * UI 페이지 격리 프레임 응답 (P-20 §5, ADR-009). 응답 자체에 sandbox를 붙여 주소를 직접 열어도 출처가 null이 된다.
 * 스크립트는 pageFrame.html의 시작 스크립트(해시)만 허용하고, 페이지 스크립트는 그것이 eval로 실행한다. 중첩 프레임도 이 CSP를
 * 물려받으므로 'unsafe-inline'을 쓰면 안 된다(WebRTC 우회).
 * 이 파일만 X-Frame-Options를 붙이지 않는다.
 */
export const PAGE_FRAME_CSP = [
  'sandbox allow-scripts',
  "default-src 'none'",
  "script-src 'sha256-ytWkzqlkZi8kekc+Q1UccowvcNp4hAP5U6BEq1NG0Jg=' 'unsafe-eval'",
  "style-src 'unsafe-inline'",
  'img-src data:',
  'font-src data:',
  "connect-src 'none'",
  "form-action 'none'",
  "base-uri 'none'",
  "frame-ancestors 'self'",
].join('; ');

export const isPageFrame = (url: string): boolean => url.split('?')[0] === '/pageFrame.html';

/** dev: `/src/platform/script/clientScriptWorker.ts?…`, build: `/assets/clientScriptWorker-[hash].js` */
export const isClientScriptWorker = (url: string): boolean => /\/clientScriptWorker[-.][^/]*$/.test(url.split('?')[0] ?? '');

/**
 * @param pageCsp dev 서버는 React Fast Refresh 인라인 스크립트가 있어 페이지 CSP를 붙이지 않는다 (preview·nginx만)
 */
export function cspPlugin(): Plugin {
  const middleware = (pageCsp: boolean) => (req: { url?: string }, res: { setHeader(n: string, v: string): void }, next: () => void) => {
    const url = req.url ?? '';
    if (isClientScriptWorker(url)) res.setHeader('Content-Security-Policy', WORKER_CSP);
    else if (isPageFrame(url)) res.setHeader('Content-Security-Policy', PAGE_FRAME_CSP);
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
