import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { isClientScriptWorker, isPageFrame, PAGE_CSP, PAGE_FRAME_CSP, WORKER_CSP } from './csp.ts';

const nginx = readFileSync(resolve(process.cwd(), '../docker/nginx/default.conf.template'), 'utf8');

/** `location …{ }` 블록 하나 */
const block = (location: string): string => {
  const start = nginx.indexOf(`location ${location} {`);
  expect(start, location).toBeGreaterThan(-1);
  return nginx.slice(start, nginx.indexOf('\n    }', start));
};
const csp = (location: string) => /Content-Security-Policy "([^"]*)"/.exec(block(location))?.[1];

describe('CSP', () => {
  it('nginx와 csp.ts의 값이 같다', () => {
    expect(csp('/')).toBe(PAGE_CSP);
    expect(csp('~ ^/assets/clientScriptWorker-[A-Za-z0-9_-]+\\.js$')).toBe(WORKER_CSP);
    expect(csp('= /pageFrame.html')).toBe(PAGE_FRAME_CSP);
  });

  it('UI 페이지 프레임은 시작 스크립트의 해시만 허용한다', () => {
    const html = readFileSync(resolve(process.cwd(), 'public/pageFrame.html'), 'utf8');
    const scripts = [...html.matchAll(/<script[^>]*>([\s\S]*?)<\/script>/g)];
    expect(scripts).toHaveLength(1);
    const hash = createHash('sha256').update(scripts[0]?.[1] ?? '').digest('base64');
    expect(PAGE_FRAME_CSP).toContain(`script-src 'sha256-${hash}' 'unsafe-eval';`);
  });

  it('X-Frame-Options는 UI 페이지 프레임에서만 빠진다', () => {
    expect(block('/')).toContain('X-Frame-Options DENY');
    expect(block('= /pageFrame.html')).not.toContain('X-Frame-Options');
  });

  it('경로로 응답 종류를 구분한다', () => {
    expect(isPageFrame('/pageFrame.html?x=1')).toBe(true);
    expect(isPageFrame('/app/pageFrame.html')).toBe(false);
    expect(isClientScriptWorker('/assets/clientScriptWorker-abc.js')).toBe(true);
  });
});
