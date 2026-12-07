import { expect, test, type BrowserContext, type Page } from '@playwright/test';
import { PAGE_CSP, WORKER_CSP } from '../config/csp.ts';

/**
 * P-08 §8.5 Client Script 샌드박스 PoC 체크리스트 (ADR-003 클라이언트).
 * 실제 브라우저(Chromium)의 모듈 Worker + CSP(`vite preview`, nginx와 같은 값)로 검증한다. API는 route로 모킹.
 */

const USER = { sys_id: 'u1', user_name: 'admin', name: '관리자', time_zone: 'UTC', language: null };
const TOKEN = 'e2e-token';

const field = (label: string, extra: Record<string, unknown> = {}) => ({
  label,
  type: 'string',
  mandatory: false,
  read_only: false,
  max_length: 1000,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
  ...extra,
});

let seq = 0;
const script = (type: 'onLoad' | 'onChange' | 'onSubmit', source: string, f: string | null = null) => {
  seq += 1;
  return { sys_id: `e2e-${seq}`, name: `poc-${type}-${seq}`, type, field: f, order: seq, script: source };
};

function bundle(clientScripts: ReturnType<typeof script>[]) {
  return {
    table: 'c_poc',
    label: 'PoC',
    view: 'default',
    resolved_from: 'auto',
    display_field: 'title',
    layout: {
      version: 1,
      sections: [{ id: 'main', title: null, columns: 1, elements: [{ field: 'title' }, { field: 'loop' }, { field: 'other' }, { field: 'out' }] }],
    },
    fields: { title: field('제목'), loop: field('루프'), other: field('다른 필드'), out: field('결과') },
    permissions: { create: true, write: true, delete: false },
    related_lists: [],
    tabs: { history: false, versions: false },
    ui_policies: [],
    client_scripts: clientScripts,
    ui_scripts: [{ sys_id: 'ui-1', name: 'poc_util', script: "function pocReport(name, ok) { form.addInfoMessage('PROBE ' + name + '=' + ok); }" }],
  };
}

/** 셸·폼에 필요한 API 모킹. Worker에서 같은 출처 API를 부르면 인증 헤더가 없어 401 */
async function mockApi(context: BrowserContext, formBundle: unknown) {
  const unauthenticated: string[] = [];
  await context.route('**/api/**', async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const auth = req.headers()['authorization'];
    const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
      route.fulfill({ status, contentType: 'application/json', headers, body: JSON.stringify(body) });
    if (url.pathname === '/api/v1/auth/refresh') return json({ result: { access_token: TOKEN, token_type: 'Bearer', expires_in: 900, user: USER } });
    if (auth !== `Bearer ${TOKEN}`) {
      unauthenticated.push(url.pathname);
      return json({ title: 'Unauthorized', status: 401, code: 'INVALID_CREDENTIALS' }, 401);
    }
    if (url.pathname === '/api/v1/auth/me') return json({ result: { user: USER, tenant: 'demo', roles: ['admin'] } });
    if (url.pathname === '/api/v1/i18n/messages') return json({ result: { language: 'en', languages: [], messages: {} } });
    if (url.pathname === '/api/v1/ui/navigator') return json({ result: { applications: [] } });
    if (url.pathname === '/api/v1/ui/form/c_poc') return json({ result: formBundle });
    if (url.pathname === '/api/v1/updateset/current') {
      return json({ result: { sysId: null, name: 'Default', state: 'in_progress', application: null } });
    }
    if (req.method() === 'GET') return json({ result: [] }, 200, { 'X-Total-Count': '0' });
    return json({ result: { sys_id: '00000000-0000-7000-8000-000000000001' } }, 201);
  });
  return unauthenticated;
}

async function openForm(page: Page) {
  const workerResponse = page.waitForResponse((r) => /clientScriptWorker-[\w-]+\.js$/.test(new URL(r.url()).pathname));
  const pageResponse = await page.goto('/app/c_poc/new');
  return { pageResponse, workerResponse: await workerResponse };
}

const probe = (page: Page, name: string) => page.getByText(new RegExp(`^PROBE ${name}=`));

test('CSP: 페이지(eval·인라인 금지)와 Client Script Worker(unsafe-eval만, 네트워크·하위 Worker 금지) 헤더가 적용된다', async ({ page, context }) => {
  await mockApi(context, bundle([script('onLoad', "function onLoad() { pocReport('ready', true); }")]));
  const { pageResponse, workerResponse } = await openForm(page);
  expect(pageResponse?.headers()['content-security-policy']).toBe(PAGE_CSP);
  expect(workerResponse.headers()['content-security-policy']).toBe(WORKER_CSP);
  await expect(probe(page, 'ready')).toHaveText('PROBE ready=true');
  // 페이지 CSP가 실제로 적용된다: 주입된 인라인 스크립트는 실행되지 않고 script-src 위반이 보고된다.
  // (page.evaluate는 DevTools 경로라 CSP를 받지 않으므로 eval 자체는 여기서 시험할 수 없다 — 헤더 값으로 확인)
  await page.evaluate(() => {
    const w = window as unknown as { __violations: string[] };
    w.__violations = [];
    document.addEventListener('securitypolicyviolation', (e) => w.__violations.push(e.violatedDirective));
  });
  await page.addScriptTag({ content: 'window.__inline = 1;' }).catch(() => undefined);
  await expect.poll(() => page.evaluate(() => (window as unknown as { __violations: string[] }).__violations)).toContain(
    'script-src-elem',
  );
  expect(await page.evaluate(() => (window as unknown as { __inline?: number }).__inline)).toBeUndefined();
});

test('Worker 안 사용자 코드는 DOM·쿠키·저장소·네트워크·하위 Worker에 접근할 수 없다', async ({ page, context }) => {
  const unauthenticated = await mockApi(
    context,
    bundle([
      script(
        'onLoad',
        `function onLoad() {
           pocReport('document', typeof document);
           pocReport('localStorage', typeof localStorage);
           pocReport('fetch', typeof fetch);
           pocReport('postMessage', typeof postMessage);
           const attempt = (name, fn) => { try { fn(); pocReport(name, 'allowed'); } catch (e) { pocReport(name, 'blocked'); } };
           attempt('xhr', () => { const x = new XMLHttpRequest(); x.open('GET', '/api/v1/table/sys_user'); x.send(); });
           attempt('importScripts', () => importScripts('https://example.com/evil.js'));
           attempt('websocket', () => new WebSocket('wss://example.com/'));
           attempt('worker', () => new Worker('/assets/x.js'));
           attempt('sharedWorker', () => new SharedWorker('/assets/x.js'));
           attempt('eventSource', () => new EventSource('/api/v1/table/sys_user'));
           // 프로토타입 체인으로도 되살릴 수 없다
           let proto = Object.getPrototypeOf(globalThis), found = false;
           while (proto) { if (Object.getOwnPropertyDescriptor(proto, 'fetch')) found = true; proto = Object.getPrototypeOf(proto); }
           pocReport('fetchProto', found ? 'found' : 'none');
           import('https://example.com/evil.mjs').then(() => pocReport('importRemote', 'allowed'), () => pocReport('importRemote', 'blocked'));
           import('/api/v1/table/sys_user').then(() => pocReport('importSameOrigin', 'allowed'), () => pocReport('importSameOrigin', 'blocked'));
         }`,
      ),
    ]),
  );
  await openForm(page);
  const expected: Record<string, string> = {
    document: 'undefined',
    localStorage: 'undefined',
    fetch: 'undefined',
    postMessage: 'undefined',
    xhr: 'blocked',
    importScripts: 'blocked',
    websocket: 'blocked',
    worker: 'blocked',
    sharedWorker: 'blocked',
    eventSource: 'blocked',
    fetchProto: 'none',
    importRemote: 'blocked',
    importSameOrigin: 'blocked',
  };
  for (const [name, value] of Object.entries(expected)) {
    await expect(probe(page, name)).toHaveText(`PROBE ${name}=${value}`);
  }
  // 같은 출처 import()가 네트워크에 나갔다면 인증 없이 나가 401이 된다 (토큰은 메인 스레드 메모리에만)
  expect(unauthenticated.filter((p) => p !== '/api/v1/table/sys_user')).toEqual([]);
});

test('무한 루프 onChange는 1초 후 종료되고 폼과 다른 스크립트는 계속 동작한다', async ({ page, context }) => {
  await mockApi(
    context,
    bundle([
      script('onChange', 'function onChange() { while (true) {} }', 'loop'),
      script('onChange', "function onChange(o, n) { form.setValue('out', 'echo ' + n); }", 'other'),
    ]),
  );
  await openForm(page);
  await page.getByLabel('루프').fill('x');
  await expect(page.getByText(/Client script timed out and was disabled on this screen: poc-onChange-/)).toBeVisible({ timeout: 5000 });
  await page.getByLabel('다른 필드').fill('y');
  await expect(page.getByLabel('결과')).toHaveValue('echo y');
  // 비활성화된 스크립트는 다시 실행되지 않아 폼이 멈추지 않는다
  await page.getByLabel('루프').fill('xx');
  await page.getByLabel('다른 필드').fill('z');
  await expect(page.getByLabel('결과')).toHaveValue('echo z');
});

test('Worker가 만든 HTML 문자열은 텍스트로만 표시되고 허용 목록 밖 메시지는 보낼 수 없다', async ({ page, context }) => {
  await mockApi(
    context,
    bundle([
      script(
        'onLoad',
        `function onLoad() {
           form.addInfoMessage('<img src=x onerror="document.title=\\'pwned\\'">');
           form.showFieldMsg('title', '<script>document.title="pwned"</script>', 'error');
           try { self.postMessage({ type: 'cmd', op: 'eval', args: ['x'] }); pocReport('forge', 'sent'); }
           catch (e) { pocReport('forge', 'blocked'); }
         }`,
      ),
    ]),
  );
  await openForm(page);
  await expect(page.getByText('<img src=x onerror="document.title=\'pwned\'">')).toBeVisible();
  await expect(page.getByText('<script>document.title="pwned"</script>')).toBeVisible();
  await expect(probe(page, 'forge')).toHaveText('PROBE forge=blocked');
  expect(await page.locator('img[src="x"]').count()).toBe(0);
  expect(await page.title()).not.toBe('pwned');
});

test('script 필드는 페이지 CSP 아래에서 Monaco로 열리고, 저장 시 422 구문 오류가 편집기 마커로 표시된다', async ({ page, context }) => {
  const scriptBundle = {
    ...bundle([]),
    layout: { version: 1, sections: [{ id: 'main', title: null, columns: 1, elements: [{ field: 'title' }, { field: 'script' }] }] },
    fields: { title: field('제목'), script: field('스크립트', { type: 'script', max_length: null, attributes: { script_api: 'client' } }) },
  };
  await mockApi(context, scriptBundle);
  await context.route('**/api/v1/table/c_poc', (route) =>
    route.fulfill({
      status: 422,
      contentType: 'application/json',
      body: JSON.stringify({
        title: 'Script syntax error',
        status: 422,
        code: 'SCRIPT_SYNTAX_ERROR',
        errors: [{ field: 'script', message: 'line 2, column 3: Expected ; but found x' }],
      }),
    }),
  );
  const violations: string[] = [];
  page.on('console', (m) => {
    if (m.type() === 'error' && /Content Security Policy/i.test(m.text())) violations.push(m.text());
  });
  await page.goto('/app/c_poc/new');
  const editor = page.locator('.monaco-editor');
  await expect(editor).toBeVisible({ timeout: 15_000 });
  await editor.click();
  await page.keyboard.type('function onLoad() {\n');
  await page.getByLabel('제목').fill('t');
  await page.getByRole('button', { name: 'Save', exact: true }).click();
  await expect(page.getByText('line 2, column 3: Expected ; but found x')).toBeVisible();
  // 마커(오류 물결선)
  await expect(page.locator('.monaco-editor .squiggly-error')).toHaveCount(1, { timeout: 5000 });
  expect(violations).toEqual([]);
});
