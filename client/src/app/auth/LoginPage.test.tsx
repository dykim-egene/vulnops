import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { delay, http, HttpResponse } from 'msw';
import { MemoryRouter, useLocation } from 'react-router';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { setAccessToken } from '../../api/http';
import { authState, resetAuthState, server } from '../../test/msw';
import { App } from '../App';
import { safeNext } from './LoginPage';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());
beforeEach(() => {
  resetAuthState();
  setAccessToken(null);
});

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{location.pathname + location.search}</output>;
}

function renderApp(path: string) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <App />
        <LocationProbe />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

function fillAndSubmit(tenant: string, userName: string, password: string) {
  fireEvent.change(screen.getByLabelText('테넌트'), { target: { value: tenant } });
  fireEvent.change(screen.getByLabelText('사용자 ID'), { target: { value: userName } });
  fireEvent.change(screen.getByLabelText('비밀번호'), { target: { value: password } });
  fireEvent.click(screen.getByRole('button', { name: '로그인' }));
}

describe('로그인 흐름', () => {
  it('세션이 없으면 /login으로 보내고, 로그인하면 원래 경로로 돌아가 사용자 이름을 표시한다', async () => {
    renderApp('/app/home');
    expect(await screen.findByRole('heading', { name: /로그인/ })).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/login?next=%2Fapp%2Fhome');

    fillAndSubmit('demo', 'admin', 'pw');

    expect(await screen.findByText('시스템 관리자', { selector: 'span' })).toBeInTheDocument();
    expect(screen.getByTestId('location')).toHaveTextContent('/app/home');
  });

  it('로그인 실패 시 원인과 무관한 문구를 보여 주고 비밀번호를 비운다', async () => {
    renderApp('/login');
    await screen.findByRole('heading', { name: /로그인/ });
    fillAndSubmit('demo', 'admin', 'wrong');
    expect(await screen.findByRole('alert')).toHaveTextContent('로그인 정보가 올바르지 않습니다.');
    expect(screen.getByLabelText('비밀번호')).toHaveValue('');
  });

  it('refresh 쿠키가 있으면 새로고침 후에도 로그인 화면 없이 셸로 들어간다', async () => {
    authState.hasRefreshCookie = true;
    renderApp('/app/home');
    expect(await screen.findByText('시스템 관리자', { selector: 'span' })).toBeInTheDocument();
    expect(screen.queryByRole('heading', { name: /로그인/ })).not.toBeInTheDocument();
  });

  it('로그아웃하면 세션을 지우고 /login으로 이동한다', async () => {
    authState.hasRefreshCookie = true;
    renderApp('/app/home');
    fireEvent.click(await screen.findByRole('button', { name: '사용자 메뉴' }));
    fireEvent.click(screen.getByRole('button', { name: '로그아웃' }));
    expect(await screen.findByRole('heading', { name: /로그인/ })).toBeInTheDocument();
    expect(authState.hasRefreshCookie).toBe(false);
  });

  it('서버에 연결할 수 없으면 자격증명 오류와 다른 문구를 보여 준다', async () => {
    server.use(http.post('/api/v1/auth/login', () => new HttpResponse(null, { status: 502 })));
    renderApp('/login');
    await screen.findByRole('heading', { name: /로그인/ });
    fillAndSubmit('demo', 'admin', 'pw');
    expect(await screen.findByRole('alert')).toHaveTextContent('서버에 연결할 수 없습니다.');
  });

  it('네트워크 오류도 연결 불가 문구를 보여 준다', async () => {
    server.use(http.post('/api/v1/auth/login', () => HttpResponse.error()));
    renderApp('/login');
    await screen.findByRole('heading', { name: /로그인/ });
    fillAndSubmit('demo', 'admin', 'pw');
    expect(await screen.findByRole('alert')).toHaveTextContent('서버에 연결할 수 없습니다.');
  });
});

describe('고객 주소 (P-04 §11.6)', () => {
  it('주소에 고객이 있으면 테넌트를 묻지 않고 그 이름으로 로그인한다', async () => {
    server.use(http.get('/api/v1/auth/site', () => HttpResponse.json({ result: { tenant: 'demo' } })));
    renderApp('/login');
    expect(await screen.findByText('demo')).toBeInTheDocument();
    expect(screen.queryByLabelText('테넌트')).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('사용자 ID'), { target: { value: 'admin' } });
    fireEvent.change(screen.getByLabelText('비밀번호'), { target: { value: 'pw' } });
    fireEvent.click(screen.getByRole('button', { name: '로그인' }));
    expect(await screen.findByText('시스템 관리자', { selector: 'span' })).toBeInTheDocument();
  });

  it('고객 주소가 아니면 로그인 폼 대신 안내를 보여 준다', async () => {
    server.use(
      http.get('/api/v1/auth/site', () => HttpResponse.json({ status: 404, code: 'UNKNOWN_HOST' }, { status: 404 })),
    );
    renderApp('/login');
    expect(await screen.findByRole('alert')).toHaveTextContent('주소를 확인하세요.');
    expect(screen.queryByLabelText('비밀번호')).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '다시 시도' })).not.toBeInTheDocument();
  });

  it('주소를 확인하지 못하면 다시 시도할 수 있다', async () => {
    server.use(http.get('/api/v1/auth/site', () => new HttpResponse(null, { status: 502 }), { once: true }));
    renderApp('/login');
    expect(await screen.findByRole('alert')).toHaveTextContent('서버에 연결할 수 없습니다.');
    fireEvent.click(screen.getByRole('button', { name: '다시 시도' }));
    expect(await screen.findByLabelText('테넌트')).toBeInTheDocument();
  });
});

interface BrandingFixture {
  title: string | null;
  message: string | null;
  footer: string | null;
  accent_color: string | null;
  background: string;
  background_color: string | null;
  layout: string;
}

const BRANDING: BrandingFixture = {
  title: '에이 주식회사',
  message: '사내 계정으로 로그인하세요.\n문의: 내선 1234',
  footer: '© A Corp',
  accent_color: '#1d4ed8',
  background: 'gradient',
  background_color: '#e0e7ff',
  layout: 'split_left',
};

/** 브랜딩을 그린 화면 루트 */
function mainOf(element: HTMLElement): HTMLElement {
  const main = element.closest('main');
  if (!main) throw new Error('no <main>');
  return main;
}

/** 언어별 브랜딩 응답. 받은 `lang`을 기록한다 */
function useBrandingHandler(byLang: Record<string, Partial<BrandingFixture>>, langs: string[] = []) {
  server.use(
    http.get('/api/v1/public/branding', ({ request }) => {
      const lang = new URL(request.url).searchParams.get('lang') ?? '';
      langs.push(lang);
      return HttpResponse.json({ result: { ...BRANDING, ...(byLang[lang] ?? byLang['*']) } });
    }),
  );
  return langs;
}

describe('고객 브랜딩 (P-15 §A)', () => {
  afterEach(() => {
    document.documentElement.style.removeProperty('--color-accent');
    delete document.documentElement.dataset.branded;
  });

  it('제목·안내 문구·아래 문구·배치·배경·강조색을 로그인 화면에 적용한다', async () => {
    server.use(http.get('/api/v1/auth/site', () => HttpResponse.json({ result: { tenant: 'acorp' } })));
    useBrandingHandler({ '*': {} });
    renderApp('/login');
    const heading = await screen.findByRole('heading', { name: '에이 주식회사 · 로그인' });
    const main = mainOf(heading);
    expect(main).toHaveAttribute('data-layout', 'split_left');
    expect(main).toHaveAttribute('data-background', 'gradient');
    expect(main.style.getPropertyValue('--color-accent')).toBe('#1d4ed8');
    expect(main.style.getPropertyValue('--brand-bg')).toBe('#e0e7ff');
    expect(screen.getByTestId('branding-message').textContent).toBe('사내 계정으로 로그인하세요.\n문의: 내선 1234');
    expect(screen.getByTestId('branding-footer')).toHaveTextContent('© A Corp');
    expect(document.title).toBe('에이 주식회사');
  });

  it('제목이 없으면 고객 이름을 쓰고, 가운데 배치는 안내 문구를 폼 안에 둔다', async () => {
    server.use(http.get('/api/v1/auth/site', () => HttpResponse.json({ result: { tenant: 'acorp' } })));
    useBrandingHandler({ '*': { title: null, layout: 'center', background: 'plain' } });
    renderApp('/login');
    const heading = await screen.findByRole('heading', { name: 'acorp · 로그인' });
    expect(heading.closest('form')).toContainElement(screen.getByTestId('branding-message'));
  });

  it('문구의 HTML·스크립트는 글자로만 보이고, 형식이 틀린 색은 넣지 않는다', async () => {
    const evil = '<script>alert(1)</script><a href="javascript:alert(1)">x</a>';
    useBrandingHandler({ '*': { title: '<b>T</b>', message: evil, footer: '<img src=x onerror=alert(1)>', accent_color: 'red;}', background_color: 'url(x)' } });
    renderApp('/login');
    const heading = await screen.findByRole('heading', { name: '<b>T</b> · 로그인' });
    const main = mainOf(heading);
    expect(screen.getByTestId('branding-message').textContent).toBe(evil);
    expect(main.querySelector('script, a, img, b')).toBeNull();
    expect(main.style.getPropertyValue('--color-accent')).toBe('');
    expect(main.style.getPropertyValue('--brand-bg')).toBe('');
  });

  it('언어를 바꾸면 그 언어의 문구로 다시 받는다', async () => {
    const langs = useBrandingHandler({ ko: { message: '안내' }, en: { message: 'Notice' } });
    renderApp('/login');
    expect(await screen.findByTestId('branding-message')).toHaveTextContent('안내');
    fireEvent.change(screen.getByLabelText('언어'), { target: { value: 'en' } });
    await waitFor(() => expect(screen.getByTestId('branding-message')).toHaveTextContent('Notice'));
    expect(langs).toEqual(['ko', 'en']);
    // 다시 받는 동안에도 폼을 감추지 않아 입력값이 남는다
    expect(screen.getByLabelText('User ID')).toBeInTheDocument();
  });

  it('브랜딩 API가 실패하면 기본 모양으로 로그인할 수 있다', async () => {
    server.use(http.get('/api/v1/public/branding', () => new HttpResponse(null, { status: 500 })));
    renderApp('/login');
    const heading = await screen.findByRole('heading', { name: /로그인/ });
    expect(heading.closest('main')).toHaveAttribute('data-layout', 'center');
    fillAndSubmit('demo', 'admin', 'pw');
    expect(await screen.findByText('시스템 관리자', { selector: 'span' })).toBeInTheDocument();
  });

  it('브랜딩 API가 1초 넘게 걸리면 기다리지 않고 기본 모양을 보여 준다', async () => {
    server.use(
      http.get('/api/v1/public/branding', async () => {
        await delay(5000);
        return HttpResponse.json({ result: BRANDING });
      }),
    );
    renderApp('/login');
    const heading = await screen.findByRole('heading', { name: /로그인/ }, { timeout: 2500 });
    expect(heading).toHaveTextContent('VulnOps · 로그인');
    expect(screen.queryByTestId('branding-message')).not.toBeInTheDocument();
  });

  it('주소 확인 오류 화면은 브랜딩 없이 기본 모양이다', async () => {
    server.use(http.get('/api/v1/auth/site', () => HttpResponse.json({ status: 404, code: 'UNKNOWN_HOST' }, { status: 404 })));
    useBrandingHandler({ '*': {} });
    renderApp('/login');
    const alert = await screen.findByRole('alert');
    expect(mainOf(alert).style.getPropertyValue('--color-accent')).toBe('');
    expect(screen.queryByText('에이 주식회사')).not.toBeInTheDocument();
  });

  it('로그인 후 셸에는 강조색·상단 바 제목·탭 제목만 적용한다', async () => {
    authState.hasRefreshCookie = true;
    useBrandingHandler({ '*': {} });
    const { unmount } = renderApp('/app/home');
    const home = await screen.findByRole('link', { name: '홈으로 이동' });
    await waitFor(() => expect(home).toHaveTextContent('에이 주식회사'));
    await waitFor(() => expect(document.title).toBe('[demo] 홈 | 에이 주식회사'));
    const root = document.documentElement;
    await waitFor(() => expect(root.style.getPropertyValue('--color-accent')).toBe('#1d4ed8'));
    expect(root).toHaveAttribute('data-branded');
    expect(screen.queryByTestId('branding-message')).not.toBeInTheDocument();
    unmount();
    expect(root.style.getPropertyValue('--color-accent')).toBe('');
    expect(root).not.toHaveAttribute('data-branded');
  });

  it('브랜딩 제목이 없으면 셸은 기본 이름을 쓴다', async () => {
    authState.hasRefreshCookie = true;
    renderApp('/app/home');
    expect(await screen.findByRole('link', { name: '홈으로 이동' })).toHaveTextContent('VulnOps');
    expect(document.documentElement).not.toHaveAttribute('data-branded');
  });
});

describe('safeNext', () => {
  it('같은 출처의 절대 경로만 허용한다', () => {
    expect(safeNext('/app/home')).toBe('/app/home');
    expect(safeNext('/app/t_user/list?query=a')).toBe('/app/t_user/list?query=a');
    for (const bad of [null, '', 'https://evil.example', '//evil.example', '/\\evil.example', 'app/home', '/login?next=/x']) {
      expect(safeNext(bad)).toBe('/');
    }
  });
});
