import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen } from '@testing-library/react';
import { http, HttpResponse } from 'msw';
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

describe('safeNext', () => {
  it('같은 출처의 절대 경로만 허용한다', () => {
    expect(safeNext('/app/home')).toBe('/app/home');
    expect(safeNext('/app/t_user/list?query=a')).toBe('/app/t_user/list?query=a');
    for (const bad of [null, '', 'https://evil.example', '//evil.example', '/\\evil.example', 'app/home', '/login?next=/x']) {
      expect(safeNext(bad)).toBe('/');
    }
  });
});
