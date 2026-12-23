import { expect, test } from '@playwright/test';

/**
 * 포털 (P-15 §B·§C): Role이 없는 사용자가 로그인하면 포털로 가고, 요청 양식을 제출하면 내 요청에 보인다.
 * 운영 빌드와 CSP(`vite preview`)에서 확인한다. API는 route로 모킹하고 제출 본문을 검사한다.
 */

const USER = { sys_id: 'u-req', user_name: 'requester', name: 'Requester', time_zone: 'UTC', language: null };
const TOKEN = 'e2e-token';
const REQ_ID = '01900000-0000-7000-8000-000000000001';

const BRANDING = {
  title: 'A Corp',
  message: 'Ask us anything.',
  footer: '© A Corp',
  accent_color: '#1d4ed8',
  background: 'gradient',
  background_color: '#e0e7ff',
  layout: 'center',
};

const FORM = {
  form_id: 'equipment',
  title: 'Request equipment',
  description: 'Tell us what you need.',
  category: 'c1',
  questions: [
    { name: 'summary', label: 'Summary', help: 'One line', type: 'string', mandatory: true, default_value: null, choices: null, reference_table: null, max_length: 80, reference_display: null, default_display: null },
    {
      name: 'urgency',
      label: 'Urgency',
      help: null,
      type: 'choice',
      mandatory: false,
      default_value: '2',
      choices: [
        { value: '1', label: 'High' },
        { value: '2', label: 'Low' },
      ],
      reference_table: null,
      max_length: null,
      reference_display: null,
      default_display: null,
    },
  ],
};

const row = {
  table: 'u_ticket',
  sys_id: REQ_ID,
  number: 'TKT0001',
  title: 'Request equipment',
  state: 'new',
  state_display: 'New',
  closed: false,
  created_on: '2026-12-23 01:00:00',
  updated_on: '2026-12-23 01:00:00',
};

test('Role이 없는 사용자: 로그인 → 포털 → 요청 제출 → 내 요청에 보인다', async ({ page, context }) => {
  let loggedIn = false;
  const submitted: unknown[] = [];
  await context.route('**/api/**', async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    const tokens = { result: { access_token: TOKEN, token_type: 'Bearer', expires_in: 900, user: USER } };
    switch (url.pathname) {
      case '/api/v1/auth/refresh':
        return loggedIn ? json(tokens) : json({ status: 401 }, 401);
      case '/api/v1/auth/site':
        return json({ result: { tenant: 'acorp' } });
      case '/api/v1/auth/login':
        loggedIn = true;
        return json(tokens);
      case '/api/v1/auth/me':
        return json({ result: { user: USER, tenant: 'acorp', roles: [] } });
      case '/api/v1/public/branding':
        return json({ result: BRANDING });
      case '/api/v1/i18n/messages':
        return json({ result: { language: 'en', languages: [], messages: {} } });
      case '/api/v1/portal/home':
        return json({
          result: {
            links: [],
            categories: [{ sys_id: 'c1', title: 'Hardware', description: null, icon: null, form_count: 1 }],
            uncategorized: 0,
            requests: submitted.length > 0 ? [row] : [],
          },
        });
      case '/api/v1/portal/forms':
        return json({ result: [{ form_id: 'equipment', title: FORM.title, description: FORM.description, category: 'c1' }] });
      case '/api/v1/portal/forms/equipment':
        return json({ result: FORM });
      case '/api/v1/portal/forms/equipment/submit':
        submitted.push(req.postDataJSON());
        return json({ result: { table: 'u_ticket', sys_id: REQ_ID, number: 'TKT0001', message: null } });
      case '/api/v1/portal/requests':
        return json({ result: { rows: submitted.length > 0 ? [row] : [], total_count: submitted.length } });
      default:
        // 사용자 설정·날짜 설정 등 (Table API): 빈 결과 → 기본값
        return json({ result: [] });
    }
  });

  await page.goto('/login');
  await page.getByLabel('User ID').fill('requester');
  await page.getByLabel('Password').fill('pw');
  await page.getByRole('button', { name: 'Log in' }).click();

  // Role이 없으면 설정과 상관없이 포털 (§B.3)
  await expect(page).toHaveURL(/\/portal$/);
  await expect(page.getByRole('heading', { name: 'A Corp', level: 1 })).toBeVisible();
  await expect(page.getByTestId('portal-message')).toHaveText('Ask us anything.');
  await expect(page.getByTestId('portal-footer')).toHaveText('© A Corp');
  await expect(page).toHaveTitle('Home | A Corp');
  await expect(page.getByText('You have no requests.')).toBeVisible();

  await page.getByRole('link', { name: /Hardware/ }).click();
  await page.getByRole('link', { name: /Request equipment/ }).click();
  await expect(page.getByRole('heading', { name: 'Request equipment' })).toBeVisible();

  // 필수 답이 없으면 화면에서 먼저 막는다
  const submit = page.getByRole('button', { name: 'Submit' });
  await expect(submit).toHaveCSS('background-color', 'rgb(29, 78, 216)');
  await submit.click();
  await expect(page.getByText('Check the highlighted answers.')).toBeVisible();
  expect(submitted).toHaveLength(0);

  await page.getByRole('textbox', { name: /Summary/ }).fill('New monitor');
  await page.getByRole('combobox', { name: 'Urgency' }).selectOption('1');
  await submit.click();
  await expect(page.getByText('Your request TKT0001 was submitted.')).toBeVisible();
  expect(submitted).toEqual([{ answers: { summary: 'New monitor', urgency: '1' } }]);

  await page.getByRole('link', { name: 'My requests' }).click();
  await expect(page).toHaveURL(/\/portal\/requests$/);
  await expect(page.getByRole('link', { name: 'TKT0001' })).toBeVisible();
  await expect(page.getByRole('cell', { name: 'New', exact: true })).toBeVisible();

  // 앱 셸 경로를 열어도 포털로 돌아온다
  await page.goto('/app/home');
  await expect(page).toHaveURL(/\/portal$/);
  await expect(page.getByRole('link', { name: 'TKT0001' })).toBeVisible();
});
