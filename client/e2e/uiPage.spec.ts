import { expect, test, type BrowserContext, type Page } from '@playwright/test';

/**
 * UI 페이지 화면과 `page` API (P-20 §3·§5·§8). 운영 빌드와 CSP(`vite preview`)로 실제 프레임을 실행한다. API는 route로 모킹한다.
 * 프레임 격리 자체는 pageFrameSandbox.spec.ts.
 */

const USER = { sys_id: 'u1', user_name: 'kim', name: 'Kim', time_zone: 'UTC', language: null };
const SYS_ID = '00000000-0000-7000-8000-0000000000a1';

interface PageDef {
  title?: string;
  access?: string;
  show_shell?: boolean;
  html?: string;
  css?: string;
  script?: string;
  messages?: Record<string, string>;
}
interface Options {
  roles?: string[];
  signedIn?: boolean;
  pages: Record<string, PageDef>;
  ajax?: (path: string, body: unknown) => { status?: number; body: unknown };
}

async function mockApi(context: BrowserContext, { roles = [], signedIn = true, pages, ajax }: Options) {
  const calls: string[] = [];
  const history: { title?: string; url?: string }[] = [];
  let session = signedIn;
  let publicStatus = 200;
  const token = { access_token: 'e2e-token', token_type: 'Bearer', expires_in: 900, user: USER };
  await context.route('**/api/**', async (route) => {
    const req = route.request();
    const { pathname: path } = new URL(req.url());
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (path === '/api/v1/auth/refresh') return session ? json({ result: token }) : json({}, 401);
    if (path === '/api/v1/auth/login') {
      session = true;
      return json({ result: token });
    }
    if (path === '/api/v1/auth/me') return json({ result: { user: USER, tenant: 'demo', roles } });
    if (path === '/api/v1/i18n/messages') return json({ result: { language: 'en', languages: [], messages: {} } });
    if (path === '/api/v1/ui/navigator') return json({ result: { applications: [] } });
    if (path === '/api/v1/updateset/current') return json({ result: { sysId: null, name: 'Default', state: 'in_progress', application: null } });
    if (path.startsWith('/api/v1/ui/page/')) {
      const id = decodeURIComponent(path.slice('/api/v1/ui/page/'.length));
      const def = pages[id];
      if (!def) return json({ code: 'PAGE_NOT_FOUND', detail: 'Page not found' }, 404);
      return json({
        result: { page_id: id, title: `Title ${id}`, access: 'authenticated', show_shell: true, html: '', css: null, script: null, messages: {}, ...def },
      });
    }
    if (path.startsWith('/api/v1/public/page/')) {
      expect(req.headers()['authorization']).toBeUndefined();
      const id = decodeURIComponent(path.slice('/api/v1/public/page/'.length));
      if (publicStatus !== 200) return json({ code: 'X', detail: 'x' }, publicStatus);
      const def = pages[id];
      if (def?.access !== 'public') return json({ code: 'PAGE_NOT_FOUND', detail: 'Page not found' }, 404);
      return json({ result: { page_id: id, title: `Title ${id}`, html: '', css: null, script: null, messages: {}, ...def, show_shell: false } });
    }
    if (path.startsWith('/api/v1/ajax/')) {
      calls.push(path);
      const r = ajax?.(path, req.postDataJSON()) ?? { body: { result: null } };
      return json(r.body, r.status);
    }
    if (path === '/api/v1/ui/form/sys_ui_page') return json({ result: formBundle });
    if (path === `/api/v1/table/sys_ui_page/${SYS_ID}`) {
      return json({ result: Object.fromEntries(Object.entries({ sys_id: SYS_ID, ...editing }).map(([k, v]) => [k, { value: v, display_value: String(v) }])) });
    }
    if (path === '/api/v1/table/sys_ui_navigator_history' && req.method() === 'POST') {
      history.push(req.postDataJSON() as { title: string; url: string });
      return json({ result: { sys_id: 'h1' } }, 201);
    }
    return json({ result: [] });
  });
  return { calls, history, failPublic: (status: number) => (publicStatus = status) };
}

const field = (label: string, type: string, attributes: Record<string, string> = {}) => ({
  label, type, mandatory: false, read_only: false, max_length: null, choices: null, reference: null, reference_display: null,
  attributes, default_value: null, auto_number: false, can_read: true, can_write: true,
});
const editing = {
  page_id: 'stuck',
  title: 'Stuck',
  access: 'authenticated',
  html: '<p>stored</p>',
  css: '',
  script: 'for (;;) {}',
};
const formBundle = {
  table: 'sys_ui_page', label: 'UI Page', view: 'default', resolved_from: 'auto', display_field: 'title',
  layout: { version: 1, sections: [{ id: 'm', title: null, columns: 1, elements: ['title', 'html', 'css', 'script'].map((f) => ({ field: f })) }] },
  fields: {
    title: field('Title', 'string'),
    page_id: field('Page ID', 'string'),
    access: field('Access', 'string'),
    html: field('HTML', 'script', { language: 'html' }),
    css: field('CSS', 'script', { language: 'css' }),
    script: field('Script', 'script', { language: 'javascript', script_api: 'page' }),
  },
  permissions: { create: true, write: true, delete: true }, related_lists: [], tabs: { history: false, versions: false },
  ui_policies: [], client_scripts: [], ui_scripts: [],
};

const frame = (page: Page) => page.frameLocator('iframe');
const show = (expression: string) =>
  `(async () => { let r; try { r = await (${expression}); } catch (e) { r = 'ERR ' + e.status + ' ' + e.code; }
    const p = document.createElement('p'); p.id = 'out'; p.textContent = typeof r === 'string' ? r : JSON.stringify(r); document.body.append(p); })();`;

test('로그인하지 않으면 로그인 뒤 쿼리까지 원래 페이지로 돌아온다', async ({ page, context }) => {
  await mockApi(context, { signedIn: false, pages: { notice: { script: show('page.params') } } });
  await page.goto('/p/notice?id=7&q=a%20b');
  await expect(page).toHaveURL(/\/login\?next=/);
  await page.locator('input[name=tenant]').fill('demo');
  await page.locator('input[name=user_name]').fill('kim');
  await page.locator('input[name=password]').fill('pw');
  await page.locator('button[type=submit]').click();
  await expect(page).toHaveURL(/\/p\/notice\?id=7&q=a%20b$/);
  await expect(frame(page).locator('#out')).toHaveText('{"id":"7","q":"a b"}');
});

test('공개 페이지는 로그인하지 않고 보고, 내부 링크는 로그인으로 이어진다', async ({ page, context }) => {
  const { calls, history } = await mockApi(context, {
    signedIn: false,
    pages: {
      open: {
        access: 'public',
        html: '<a href="/app/home">home</a>',
        script: show(`(async () => [page.params, page.getUser(), page.hasRole('admin'), await page.callInclude('Stats', 'count').catch((e) => e.code)])()`),
      },
    },
  });
  await page.goto('/p/open?id=7');
  await expect(frame(page).locator('#out')).toHaveText('[{"id":"7"},null,false,"PUBLIC_PAGE"]');
  await expect(page).toHaveURL(/\/p\/open\?id=7$/);
  await expect(page).toHaveTitle(/Title open/);
  await expect(page.locator('header')).toHaveCount(0);
  expect(calls).toEqual([]);
  expect(history).toEqual([]);
  await frame(page).locator('a').click();
  await expect(page).toHaveURL(/\/login\?next=%2Fapp%2Fhome$/);
});

test('공개용 API가 429이면 로그인으로 보내지 않고 다시 시도하게 한다', async ({ page, context }) => {
  const { failPublic } = await mockApi(context, { signedIn: false, pages: { open: { access: 'public', html: '<h1>hi</h1>' } } });
  failPublic(429);
  await page.goto('/p/open');
  await expect(page.getByRole('alert')).toContainText('Too many requests');
  await expect(page).toHaveURL(/\/p\/open$/);
  failPublic(200);
  await page.getByRole('button', { name: 'Try again' }).click();
  await expect(frame(page).locator('h1')).toHaveText('hi');
});

test('show_shell에 따라 상단바를 보이고, 제목과 히스토리를 기록한다', async ({ page, context }) => {
  const { history } = await mockApi(context, { pages: { shell: { html: '<h1>in</h1>' }, bare: { html: '<h1>bare</h1>', show_shell: false } } });
  await page.goto('/p/shell');
  await expect(frame(page).locator('h1')).toHaveText('in');
  await expect(page.locator('header').first()).toBeVisible();
  await expect(page).toHaveTitle(/Title shell/);
  await expect.poll(() => history.map((h) => [h.title, h.url])).toContainEqual(['Title shell', '/p/shell']);
  await page.goto('/p/bare');
  await expect(frame(page).locator('h1')).toHaveText('bare');
  await expect(page.locator('header')).toHaveCount(0);
});

test('없거나 권한 없는 페이지는 찾을 수 없음으로 보인다', async ({ page, context }) => {
  await mockApi(context, { pages: {} });
  await page.goto('/p/nothing');
  await expect(page.getByRole('heading', { name: 'Page not found' })).toBeVisible();
  await expect(page.locator('iframe')).toHaveCount(0);
});

test('page API: 사용자, Role, 문구, 서버 호출 성공과 거부', async ({ page, context }) => {
  const { calls } = await mockApi(context, {
    roles: ['itil'],
    pages: {
      api: {
        messages: { greet: 'Hello {0}' },
        script: show(`(async () => [page.getUser(), page.hasRole('itil'), page.hasRole('admin'), page.getMessage('greet', 'Kim'), page.getMessage('none'),
          await page.callInclude('Stats', 'count', { a: 1 }),
          await page.callInclude('Secret', 'run').catch((e) => [e instanceof Error, e.status, e.code, e.message])])()`),
      },
    },
    ajax: (path, body) =>
      path.includes('Secret') ? { status: 403, body: { code: 'FORBIDDEN', detail: 'denied' } } : { body: { result: { echo: body } } },
  });
  await page.goto('/p/api');
  await expect(frame(page).locator('#out')).toHaveText(
    JSON.stringify([
      { sys_id: 'u1', user_name: 'kim', name: 'Kim' }, true, false, 'Hello Kim', 'none', { echo: { a: 1 } }, [true, 403, 'FORBIDDEN', 'denied'],
    ]),
  );
  expect(calls).toEqual(['/api/v1/ajax/Stats/count', '/api/v1/ajax/Secret/run']);
});

test('서버 호출은 분당 60건을 넘으면 429이고, 페이지를 다시 열어도 초기화되지 않는다', async ({ page, context }) => {
  const script = `(async () => { let ok = 0, limited = 0;
    for (let i = 0; i < 70; i++) await page.callInclude('Stats', 'count').then(() => ok++, (e) => e.status === 429 && limited++);
    document.body.dataset.r = ok + '/' + limited; })();
    document.body.insertAdjacentHTML('beforeend', '<button>again</button>');
    document.querySelector('button').addEventListener('click', () => page.navigate('/p/limit?again=1'));`;
  const { calls } = await mockApi(context, { pages: { limit: { script } } });
  await page.goto('/p/limit');
  await expect(frame(page).locator('body')).toHaveAttribute('data-r', '60/10');
  await frame(page).locator('button').click();
  await expect(page).toHaveURL(/again=1/);
  await expect(frame(page).locator('body')).toHaveAttribute('data-r', '0/70');
  expect(calls).toHaveLength(60);
});

test('공개 페이지는 로그인한 사용자가 열어도 사용자 정보와 서버 호출이 없다', async ({ page, context }) => {
  const { calls } = await mockApi(context, {
    roles: ['admin'],
    pages: {
      open: {
        access: 'public', show_shell: false,
        script: show(`(async () => [page.getUser(), page.hasRole('admin'), await page.callInclude('Stats', 'count').catch((e) => e.code)])()`),
      },
    },
  });
  await page.goto('/p/open');
  await expect(frame(page).locator('#out')).toHaveText('[null,false,"PUBLIC_PAGE"]');
  expect(calls).toEqual([]);
});

test('내부 경로만 이동하고, 외부 링크는 주소를 확인한 뒤 새 탭으로 연다', async ({ page, context }) => {
  await context.route('https://example.com/**', (r) => r.fulfill({ contentType: 'text/html', body: 'outside' }));
  await mockApi(context, {
    pages: {
      from: {
        html: `<a id="js" href="javascript:alert(1)">js</a><a id="out" href="https://example.com/a?b=1">out</a><a id="in" href="/p/to"><b>in</b></a>`,
        script: `for (const p of ['https://example.com/', '//example.com', '/login', 'javascript:alert(1)', '/api/v1/x']) page.navigate(p);
          document.body.dataset.ran = '1';`,
      },
      to: { html: '<h1>arrived</h1>' },
    },
  });
  await page.goto('/p/from');
  await expect(frame(page).locator('body')).toHaveAttribute('data-ran', '1');
  await frame(page).locator('#js').click();
  await page.waitForTimeout(300);
  await expect(page).toHaveURL(/\/p\/from$/);

  await frame(page).locator('#out').click();
  await expect(page.getByText('https://example.com/a?b=1')).toBeVisible();
  expect(context.pages()).toHaveLength(1);
  const [popup] = await Promise.all([context.waitForEvent('page'), page.getByRole('link', { name: 'Open' }).click()]);
  expect(popup.url()).toBe('https://example.com/a?b=1');
  expect(await popup.evaluate(() => window.opener)).toBeNull();

  await frame(page).locator('#in b').click();
  await expect(page).toHaveURL(/\/p\/to$/);
  await expect(frame(page).locator('h1')).toHaveText('arrived');
});

test('<form>의 submit 이벤트는 일어나지 않는다 (버튼의 click을 쓴다, page.d.ts 안내)', async ({ page, context }) => {
  await mockApi(context, {
    pages: {
      form: {
        html: '<form><input><button>send</button></form>',
        script: `addEventListener('submit', (e) => { e.preventDefault(); document.body.dataset.submit = '1'; });
          document.querySelector('button').addEventListener('click', () => { document.body.dataset.click = '1'; });`,
      },
    },
  });
  await page.goto('/p/form');
  await frame(page).locator('button').click();
  await expect(frame(page).locator('body')).toHaveAttribute('data-click', '1');
  await page.waitForTimeout(300);
  await expect(frame(page).locator('body')).not.toHaveAttribute('data-submit', '1');
});

test('스스로 다른 문서로 이동한 프레임은 닫는다', async ({ page, context }) => {
  await mockApi(context, { pages: { away: { script: `setTimeout(() => { location.href = '/login'; }, 100);` } } });
  await page.goto('/p/away');
  await expect(page.getByRole('alert')).toContainText('tried to open another document');
  await expect(page.locator('iframe')).toHaveCount(0);
});

test('높이는 내용에 맞추고, vh 단위로 끝없이 커지지 않는다', async ({ page, context }) => {
  await mockApi(context, {
    pages: {
      tall: {
        html: '<div id="box" style="height: 2000px"></div><button>shrink</button>',
        script: `document.querySelector('button').addEventListener('click', () => { document.getElementById('box').style.height = '1200px'; });`,
      },
      vh: { html: '<div style="height: 100vh"></div><div style="height: 50px"></div>' },
    },
  });
  const height = () => page.locator('iframe').evaluate((f) => f.getBoundingClientRect().height);
  await page.goto('/p/tall');
  await expect.poll(height).toBeGreaterThan(2000);
  await frame(page).locator('button').click();
  await expect.poll(height).toBeLessThan(1300);
  await page.goto('/p/vh');
  await page.waitForTimeout(1500);
  expect(await height()).toBeLessThan(1000);
});

test('스크립트 오류는 줄 번호와 함께 편집 권한이 있는 사용자에게만 보인다', async ({ browser }) => {
  const script = `document.body.dataset.ran = '1';\nthrow new Error('boom');`;
  for (const [roles, visible] of [[['script_admin'], 1], [['itil'], 0]] as const) {
    const context = await browser.newContext();
    await mockApi(context, { roles: [...roles], pages: { bad: { script } } });
    const page = await context.newPage();
    await page.goto('/p/bad');
    await expect(frame(page).locator('body')).toHaveAttribute('data-ran', '1');
    await page.waitForTimeout(300);
    await expect(page.getByText(/boom.*\(line 2\)/)).toHaveCount(visible);
    await context.close();
  }
});

test('멈추는 스크립트를 저장한 페이지도 편집 화면이 열리고, 고친 내용을 저장 전에 미리 본다', async ({ page, context }) => {
  await mockApi(context, { roles: ['admin'], pages: {} });
  await page.goto(`/app/sys_ui_page/${SYS_ID}`);
  await expect(page.getByRole('button', { name: 'Preview' })).toBeVisible();
  await expect(page.locator('iframe')).toHaveCount(0);
  await expect(page.locator('.monaco-editor[data-uri], .monaco-editor').nth(2)).toBeVisible({ timeout: 15_000 });

  const editor = page.locator('[data-field=script]');
  await editor.locator('.view-lines').click();
  await page.keyboard.press('ControlOrMeta+A');
  await page.keyboard.insertText(`document.body.dataset.ran = page.getUser().name; page.navigate('/app/home');`);
  await page.getByRole('button', { name: 'Preview' }).click();
  await expect(frame(page).locator('body')).toHaveAttribute('data-ran', 'Kim');
  await expect(frame(page).locator('p')).toHaveText('stored');
  await expect(page.getByText('Preview does not leave the form')).toBeVisible();
  await expect(page).toHaveURL(new RegExp(SYS_ID));
});

test('script 편집기는 page API와 DOM을 자동완성한다', async ({ page, context }) => {
  await mockApi(context, { roles: ['admin'], pages: {} });
  await page.goto(`/app/sys_ui_page/${SYS_ID}`);
  const editor = page.locator('[data-field=script]');
  for (const [object, member] of [['page', 'callInclude'], ['document', 'querySelectorAll']] as const) {
    // 자동완성 정의는 편집기가 열린 뒤 Worker가 불러온다
    await expect(async () => {
      await editor.locator('.view-lines').click();
      await page.keyboard.press('Escape');
      await page.keyboard.press('ControlOrMeta+A');
      await page.keyboard.insertText(`${object}.${member.slice(0, 6)}`);
      await page.keyboard.press('Control+Space');
      await expect(page.locator('.suggest-widget').getByText(member, { exact: true }).first()).toBeVisible({ timeout: 2000 });
    }).toPass({ timeout: 25_000 });
  }
});
