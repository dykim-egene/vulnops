import { expect, test, type BrowserContext } from '@playwright/test';

/**
 * P-08 §6.5 / M7.1a: html 필드 리치 텍스트 편집기를 실제 브라우저(Chromium)와 페이지 CSP(`vite preview`)에서 확인한다.
 * API는 route로 모킹하고, 저장 요청 본문을 검사한다.
 */

const USER = { sys_id: 'u1', user_name: 'admin', name: '관리자', time_zone: 'UTC', language: null };
const TOKEN = 'e2e-token';

const field = (label: string, type: string, extra: Record<string, unknown> = {}) => ({
  label,
  type,
  mandatory: false,
  read_only: false,
  max_length: type === 'string' ? 100 : null,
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

function bundle(withHtml: boolean) {
  const elements = withHtml ? [{ field: 'title' }, { field: 'body' }, { field: 'out' }] : [{ field: 'title' }];
  return {
    table: 'c_rt',
    label: 'Rich text',
    view: 'default',
    resolved_from: 'auto',
    display_field: 'title',
    layout: { version: 1, sections: [{ id: 'main', title: null, columns: 1, elements }] },
    fields: { title: field('제목', 'string'), body: field('조치 방법', 'html'), out: field('결과', 'string') },
    permissions: { create: true, write: true, delete: false },
    related_lists: [],
    tabs: { history: false, versions: false },
    ui_policies: [],
    client_scripts: withHtml
      ? [
          {
            sys_id: 'cs-1',
            name: 'body-change',
            type: 'onChange',
            field: 'body',
            order: 1,
            script: "function onChange(oldValue, newValue) { form.setValue('out', 'len=' + newValue.length); }",
          },
        ]
      : [],
    ui_scripts: [],
  };
}

async function mockApi(context: BrowserContext, withHtml: boolean) {
  const posted: Record<string, unknown>[] = [];
  await context.route('**/api/**', async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
      route.fulfill({ status, contentType: 'application/json', headers, body: JSON.stringify(body) });
    if (url.pathname === '/api/v1/auth/refresh') return json({ result: { access_token: TOKEN, token_type: 'Bearer', expires_in: 900, user: USER } });
    if (url.pathname === '/api/v1/auth/me') return json({ result: { user: USER, tenant: 'demo', roles: ['admin'] } });
    if (url.pathname === '/api/v1/i18n/messages') return json({ result: { language: 'en', languages: [], messages: {} } });
    if (url.pathname === '/api/v1/ui/navigator') return json({ result: { applications: [] } });
    if (url.pathname === '/api/v1/ui/form/c_rt') return json({ result: bundle(withHtml) });
    if (url.pathname === '/api/v1/updateset/current') {
      return json({ result: { sysId: null, name: 'Default', state: 'in_progress', application: null } });
    }
    if (req.method() === 'POST' && url.pathname === '/api/v1/table/c_rt') {
      posted.push(req.postDataJSON() as Record<string, unknown>);
      return json({ result: { sys_id: '00000000-0000-7000-8000-000000000001' } }, 201);
    }
    return json({ result: [] }, 200, { 'X-Total-Count': '0' });
  });
  return posted;
}

const watchViolations = (context: BrowserContext) =>
  context.addInitScript(() => {
    const w = window as unknown as { __violations: string[] };
    w.__violations = [];
    document.addEventListener('securitypolicyviolation', (e) => w.__violations.push(`${e.violatedDirective} ${e.blockedURI}`));
  });

test('html 필드를 서식 편집해 저장하면 HTML 문자열이 전송되고, CSP 위반이 없다', async ({ page, context }) => {
  await watchViolations(context);
  const posted = await mockApi(context, true);
  await page.goto('/app/c_rt/new');

  await page.getByLabel('제목', { exact: true }).fill('OpenSSL');
  const editor = page.locator('#field-body');
  await expect(editor).toHaveAttribute('contenteditable', 'true');
  await editor.click();
  await page.keyboard.type('조치 방법 ');
  await page.getByRole('button', { name: 'Bold' }).click();
  await page.keyboard.type('업그레이드');
  await page.getByRole('button', { name: 'Bold' }).click();
  await page.keyboard.press('Enter');
  await page.getByRole('button', { name: 'Bulleted list' }).click();
  await page.keyboard.type('재시작');

  // 붙여넣은 스크립트·이미지는 스키마로 제거된다
  await page.evaluate(() => {
    const target = document.querySelector('#field-body');
    const data = new DataTransfer();
    data.setData('text/html', '<p>붙임<script>window.__pwned=1</script><img src="data:image/png;base64,AAAA" onerror="window.__pwned=2"></p>');
    target?.dispatchEvent(new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }));
  });

  // onChange Client Script는 디바운스 후 값으로 실행된다
  await expect(page.getByLabel('결과', { exact: true })).toHaveValue(/^len=\d+$/);

  await page.getByRole('button', { name: 'Save', exact: true }).click();
  await expect.poll(() => posted.length).toBe(1);
  const body = String(posted[0]?.body);
  expect(body).toContain('<strong>업그레이드</strong>');
  expect(body).toMatch(/<ul><li><p>재시작/);
  expect(body).toContain('붙임');
  expect(body).not.toMatch(/script|<img|onerror/);
  expect(await page.evaluate(() => (window as unknown as { __pwned?: number }).__pwned)).toBeUndefined();
  expect(await page.evaluate(() => (window as unknown as { __violations: string[] }).__violations)).toEqual([]);
});

test('편집기 코드는 html 필드가 있는 폼에서만 로드된다', async ({ page, context }) => {
  const chunks: string[] = [];
  page.on('request', (r) => {
    if (/RichTextEditor-[\w-]+\.js$/.test(new URL(r.url()).pathname)) chunks.push(r.url());
  });
  await mockApi(context, false);
  await page.goto('/app/c_rt/new');
  await expect(page.getByLabel('제목', { exact: true })).toBeVisible();
  expect(chunks).toEqual([]);

  await page.unrouteAll({ behavior: 'ignoreErrors' });
  await context.unrouteAll({ behavior: 'ignoreErrors' });
  await mockApi(context, true);
  await page.goto('/app/c_rt/new');
  await expect(page.locator('#field-body')).toHaveAttribute('contenteditable', 'true');
  expect(chunks.length).toBeGreaterThan(0);
});
