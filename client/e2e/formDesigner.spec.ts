import { expect, test, type BrowserContext, type Locator, type Page } from '@playwright/test';

/**
 * P-08 §12 M5.3: 폼 디자이너 포인터 드래그 (jsdom에는 레이아웃이 없어 단위 테스트는 키보드 버튼만 확인한다).
 * 실제 브라우저에서 팔레트 → 캔버스, 섹션 안 이동, 섹션 순서 변경을 드래그로 하고 저장 본문을 확인한다. API는 route로 모킹.
 */

const USER = { sys_id: 'u1', user_name: 'admin', name: '관리자', time_zone: 'UTC', language: null };
const TOKEN = 'e2e-token';

const field = (label: string) => ({
  label,
  type: 'string',
  mandatory: false,
  read_only: false,
  max_length: 100,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
});

const bundle = {
  table: 'c_dnd',
  label: '드래그',
  view: 'default',
  resolved_from: 'auto',
  display_field: null,
  layout: {
    version: 1,
    sections: [
      { id: 'main', title: '기본', columns: 1, elements: [{ field: 'a' }, { field: 'b' }] },
      { id: 'more', title: '추가 정보', columns: 1, elements: [{ field: 'c' }] },
    ],
    related_lists: [],
  },
  fields: { a: field('알파'), b: field('브라보'), c: field('찰리'), d: field('델타') },
  permissions: { create: true, write: true, delete: false },
  related_lists: [],
  tabs: { history: false, versions: false },
  ui_policies: [],
  client_scripts: [],
  ui_scripts: [],
};

async function mockApi(context: BrowserContext) {
  const posted: unknown[] = [];
  await context.route('**/api/**', async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const json = (body: unknown, status = 200, headers: Record<string, string> = {}) =>
      route.fulfill({ status, contentType: 'application/json', headers, body: JSON.stringify(body) });
    if (url.pathname === '/api/v1/auth/refresh') return json({ result: { access_token: TOKEN, token_type: 'Bearer', expires_in: 900, user: USER } });
    if (req.headers()['authorization'] !== `Bearer ${TOKEN}`) return json({ status: 401, code: 'INVALID_CREDENTIALS' }, 401);
    if (url.pathname === '/api/v1/auth/me') return json({ result: { user: USER, tenant: 'demo', roles: ['admin'] } });
    if (url.pathname === '/api/v1/i18n/messages') return json({ result: { language: 'en', languages: [], messages: {} } });
    if (url.pathname === '/api/v1/ui/navigator') return json({ result: { applications: [] } });
    if (url.pathname === '/api/v1/ui/form/c_dnd') return json({ result: bundle });
    if (url.pathname === '/api/v1/updateset/current') return json({ result: { sysId: null, name: 'Default', state: 'in_progress', application: null } });
    if (url.pathname === '/api/v1/table/sys_ui_view') return json({ result: [{ sys_id: 'view-1' }] }, 200, { 'X-Total-Count': '1' });
    if (url.pathname === '/api/v1/table/sys_ui_form' && req.method() === 'POST') {
      posted.push(req.postDataJSON());
      return json({ result: { sys_id: 'form-1' } }, 201);
    }
    if (req.method() === 'GET') return json({ result: [] }, 200, { 'X-Total-Count': '0' });
    return json({ result: {} });
  });
  return posted;
}

/** dnd-kit PointerSensor(4px 이동 후 시작)를 위해 여러 단계로 움직인다 */
async function drag(page: Page, from: Locator, to: Locator, position: 'top' | 'bottom' | 'center' = 'center') {
  const a = await from.boundingBox();
  const b = await to.boundingBox();
  if (!a || !b) throw new Error('no bounding box');
  const y = position === 'top' ? b.y + 4 : position === 'bottom' ? b.y + b.height - 4 : b.y + b.height / 2;
  await page.mouse.move(a.x + a.width / 2, a.y + a.height / 2);
  await page.mouse.down();
  await page.mouse.move(a.x + a.width / 2 + 10, a.y + a.height / 2 + 10, { steps: 5 });
  await page.mouse.move(b.x + b.width / 2, y, { steps: 15 });
  await page.mouse.up();
  // dnd-kit은 드롭 직후 click 하나를 막는다 (드롭이 버튼 클릭이 되지 않게). 빈 곳을 눌러 소모시킨다
  await page.getByRole('heading', { level: 1 }).click();
}

const fieldsIn = (body: unknown, i: number) =>
  (body as { layout: { sections: { elements: { field?: string }[] }[] } }).layout.sections[i]?.elements.map((e) => e.field);

test('드래그로 팔레트 필드 배치·섹션 간 이동·섹션 순서 변경 후 저장', async ({ page, context }) => {
  const posted = await mockApi(context);
  await page.goto('/app/form-designer?table=c_dnd');
  const more = page.getByRole('region', { name: '추가 정보' });
  const main = page.getByRole('region', { name: '기본' });
  await expect(more).toBeVisible();

  // 팔레트 → 두 번째 섹션
  await drag(page, page.getByRole('button', { name: 'Drag 델타' }), more.getByRole('list'));
  await expect(more.getByRole('button', { name: '델타 d' })).toBeVisible();

  // 첫 섹션의 알파 → 두 번째 섹션 찰리 위치
  await drag(page, main.getByRole('button', { name: 'Drag 알파' }), more.getByRole('button', { name: '찰리 c' }));
  await expect(more.getByRole('button', { name: '알파 a' })).toBeVisible();

  // 섹션 순서: 추가 정보 → 맨 위
  await drag(page, page.getByRole('button', { name: 'Drag section 추가 정보' }), main, 'top');
  await expect(page.getByRole('region', { name: /^(기본|추가 정보)$/ }).first()).toHaveAccessibleName('추가 정보');

  await page.getByRole('button', { name: 'Save' }).click();
  await expect.poll(() => posted.length).toBe(1);
  const body = posted[0];
  expect((body as { layout: { sections: { id: string }[] } }).layout.sections.map((s) => s.id)).toEqual(['more', 'main']);
  expect(fieldsIn(body, 0)).toEqual(expect.arrayContaining(['a', 'c', 'd']));
  expect(fieldsIn(body, 1)).toEqual(['b']);
});
