import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
import { MemoryRouter } from 'react-router';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { setAccessToken } from '../../api/http';
import { applyBuiltinLanguage } from '../../shared/i18n';
import { koResult } from '../../test/langKo';
import { authState, resetAuthState, server, user } from '../../test/msw';
import { App } from '../App';

beforeAll(() => server.listen());
afterEach(() => {
  server.resetHandlers();
  vi.restoreAllMocks();
});
afterAll(() => server.close());
beforeEach(() => {
  resetAuthState();
  setAccessToken(null);
});

/** 서버처럼 저장된 언어로 문구를 돌려준다 */
function i18nServer(initial: string | null, impersonator: string | null = null) {
  const s = { language: initial, patched: [] as unknown[], logins: [] as Record<string, unknown>[] };
  const me = () => ({ ...user, language: s.language });
  const tokens = () => ({
    result: { access_token: authState.validToken, token_type: 'Bearer', expires_in: 900, user: me() },
  });
  server.use(
    http.post('/api/v1/auth/refresh', () =>
      authState.hasRefreshCookie ? HttpResponse.json(tokens()) : new HttpResponse(null, { status: 401 }),
    ),
    http.post('/api/v1/auth/login', async ({ request }) => {
      const body = (await request.json()) as Record<string, unknown>;
      s.logins.push(body);
      if (typeof body.language === 'string') s.language = body.language;
      return HttpResponse.json(tokens());
    }),
    // Role이 없으면 앱 셸 대신 포털로 가므로(P-15 §B.3) 프로필 화면을 보려고 Role을 하나 준다
    http.get('/api/v1/auth/me', () =>
      HttpResponse.json({
        result: { user: me(), tenant: 'demo', roles: ['itil'], impersonator: impersonator && { sys_id: 'a', user_name: impersonator } },
      }),
    ),
    http.patch('/api/v1/auth/me', async ({ request }) => {
      const body = (await request.json()) as { language: string | null };
      s.patched.push(body);
      s.language = body.language;
      return HttpResponse.json({ result: me() });
    }),
    http.get('/api/v1/i18n/messages', () =>
      HttpResponse.json({ result: s.language === 'ko' ? koResult : { ...koResult, language: 'en', messages: {} } }),
    ),
  );
  return s;
}

function renderApp(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <App />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const browser = (languages: string[]) => vi.spyOn(window.navigator, 'languages', 'get').mockReturnValue(languages);

describe('로그인 화면 언어', () => {
  beforeEach(() => {
    // setup.ts가 값으로 고정한 속성을 getter로 바꿔 spy할 수 있게 한다
    Object.defineProperty(window.navigator, 'languages', { get: () => ['ko-KR', 'en'], configurable: true });
  });

  it('내장 언어에 없는 브라우저 언어면 영어로 표시하고, 고르지 않으면 language를 보내지 않는다', async () => {
    browser(['fr-FR']);
    applyBuiltinLanguage();
    const s = i18nServer('ko');
    renderApp('/login');
    fireEvent.change(await screen.findByLabelText('Tenant'), { target: { value: 'demo' } });
    fireEvent.change(screen.getByLabelText('User ID'), { target: { value: 'admin' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'pw' } });
    fireEvent.click(screen.getByRole('button', { name: 'Log in' }));
    // 저장된 언어(ko)가 적용된다
    expect(await screen.findByRole('button', { name: '사용자 메뉴' })).toBeInTheDocument();
    expect(s.logins[0]).not.toHaveProperty('language');
    expect(document.documentElement.lang).toBe('ko');
  });

  it('언어를 고르면 입력값을 유지한 채 바로 바뀌고 로그인할 때 보낸다', async () => {
    browser(['en-US']);
    applyBuiltinLanguage();
    const s = i18nServer(null);
    renderApp('/login');
    fireEvent.change(await screen.findByLabelText('Tenant'), { target: { value: 'demo' } });
    fireEvent.change(screen.getByLabelText('Language'), { target: { value: 'ko' } });
    expect(screen.getByLabelText('테넌트')).toHaveValue('demo');
    fireEvent.change(screen.getByLabelText('사용자 ID'), { target: { value: 'admin' } });
    fireEvent.change(screen.getByLabelText('비밀번호'), { target: { value: 'pw' } });
    fireEvent.click(screen.getByRole('button', { name: '로그인' }));
    expect(await screen.findByRole('button', { name: '사용자 메뉴' })).toBeInTheDocument();
    expect(s.logins[0]).toMatchObject({ language: 'ko' });
  });
});

describe('프로필 언어', () => {
  beforeEach(() => {
    authState.hasRefreshCookie = true;
  });

  it('바꾸면 다시 로그인하지 않아도 셸까지 새 언어로 바뀌고, 기본값은 null로 저장한다', async () => {
    const s = i18nServer('ko');
    renderApp('/app/profile');
    const before = await screen.findByLabelText('언어');
    fireEvent.change(before, { target: { value: 'en' } });
    // 이전 화면이 사라지고 새로 그린 화면만 남는다
    await waitFor(() => expect(before).not.toBeInTheDocument());
    expect(await screen.findByRole('button', { name: 'User menu' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '사용자 메뉴' })).not.toBeInTheDocument();
    expect(document.documentElement.lang).toBe('en');
    expect(await screen.findByLabelText('Language')).toHaveValue('en');
    fireEvent.change(screen.getByLabelText('Language'), { target: { value: '' } });
    await waitFor(() => expect(s.patched).toEqual([{ language: 'en' }, { language: null }]));
  });

  it('가장 중에도 바꿀 수 있고 이 세션에만 적용된다고 안내한다', async () => {
    const s = i18nServer('ko', 'root');
    renderApp('/app/profile');
    const select = await screen.findByLabelText('언어');
    expect(select).toBeEnabled();
    expect(select).toHaveValue('ko');
    expect(select).toHaveAccessibleDescription(/가장하는 동안에만/);
    expect(screen.queryByRole('option', { name: '시스템 기본값' })).not.toBeInTheDocument();
    fireEvent.change(select, { target: { value: 'en' } });
    await waitFor(() => expect(select).not.toBeInTheDocument());
    expect(await screen.findByRole('button', { name: 'User menu' })).toBeInTheDocument();
    expect(s.patched).toEqual([{ language: 'en' }]);
  });

  it('저장에 실패하면 알리고 언어를 유지한다', async () => {
    i18nServer('ko');
    server.use(http.patch('/api/v1/auth/me', () => new HttpResponse(null, { status: 400 })));
    renderApp('/app/profile');
    fireEvent.change(await screen.findByLabelText('언어'), { target: { value: 'en' } });
    expect(await screen.findByRole('alert')).toHaveTextContent('언어를 바꾸지 못했습니다.');
    expect(screen.getByLabelText('언어')).toHaveValue('ko');
  });

  it('문구를 받지 못하면 영어로 표시한다', async () => {
    i18nServer('ko');
    server.use(http.get('/api/v1/i18n/messages', () => new HttpResponse(null, { status: 500 })));
    renderApp('/app/home');
    expect(await screen.findByRole('button', { name: 'User menu' })).toBeInTheDocument();
  });
});
