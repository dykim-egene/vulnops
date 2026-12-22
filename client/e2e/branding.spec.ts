import { expect, test } from '@playwright/test';

/**
 * 고객 주소의 로그인 화면 브랜딩 (P-15 §A.6). 운영 빌드와 CSP(`vite preview`)에서 실제 CSS로 그려지는지 본다. API는 route로 모킹한다.
 */

const BRANDING = {
  title: 'A Corp',
  message: 'Sign in with your company account.\n<script>window.__pwned = true</script>',
  footer: '© A Corp',
  accent_color: '#1d4ed8',
  background: 'gradient',
  background_color: '#e0e7ff',
  layout: 'split_left',
};

test('고객 주소에서 브랜딩한 로그인 화면을 보여 준다', async ({ page, context }) => {
  const langs: string[] = [];
  await context.route('**/api/**', async (route) => {
    const req = route.request();
    const url = new URL(req.url());
    const json = (body: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (url.pathname === '/api/v1/auth/refresh') return json({}, 401);
    if (url.pathname === '/api/v1/auth/site') return json({ result: { tenant: 'acorp' } });
    if (url.pathname === '/api/v1/public/branding') {
      expect(req.headers()['authorization']).toBeUndefined();
      langs.push(url.searchParams.get('lang') ?? '');
      return json({ result: BRANDING });
    }
    if (url.pathname === '/api/v1/i18n/messages') return json({ result: { language: 'en', languages: [], messages: {} } });
    return json({ code: 'NOT_MOCKED', detail: url.pathname }, 404);
  });

  await page.goto('/login');

  const heading = page.getByRole('heading', { name: 'A Corp · Log in' });
  await expect(heading).toBeVisible();
  await expect(page).toHaveTitle('A Corp');
  await expect(page.getByTestId('branding-message')).toHaveText(BRANDING.message);
  await expect(page.getByTestId('branding-footer')).toHaveText('© A Corp');
  expect(await page.evaluate(() => (window as { __pwned?: boolean }).__pwned)).toBeUndefined();

  // 강조색은 버튼에, 배치는 안내 패널이 폼 왼쪽에 온다
  const submit = page.getByRole('button', { name: 'Log in' });
  await expect(submit).toHaveCSS('background-color', 'rgb(29, 78, 216)');
  const message = await page.getByTestId('branding-message').boundingBox();
  const form = await page.locator('form').boundingBox();
  if (!message || !form) throw new Error('message or form is not visible');
  expect(message.x + message.width).toBeLessThanOrEqual(form.x);
  await expect(page.locator('main')).toHaveCSS('background-image', /linear-gradient/);
  expect(langs.length).toBeGreaterThan(0);
});
