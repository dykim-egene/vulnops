import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';

/** 테스트용 인증 서버 상태. 각 테스트가 beforeEach에서 초기화한다. */
export const authState = {
  hasRefreshCookie: false,
  refreshCalls: 0,
  /** 이 값이 아닌 access token은 401 */
  validToken: 'access-1',
};

export const user = { sys_id: 'u1', user_name: 'admin', name: '시스템 관리자', time_zone: null, language: null };

const unauthorized = () =>
  HttpResponse.json(
    { type: 'about:blank', title: 'Unauthorized', status: 401, code: 'INVALID_CREDENTIALS' },
    { status: 401 },
  );

const tokens = (token: string) => ({
  result: { access_token: token, token_type: 'Bearer', expires_in: 900, user },
});

export const handlers = [
  http.post('/api/v1/auth/login', async ({ request }) => {
    const body = (await request.json()) as { tenant: string; user_name: string; password: string };
    if (body.tenant !== 'demo' || body.user_name !== 'admin' || body.password !== 'pw') return unauthorized();
    authState.hasRefreshCookie = true;
    return HttpResponse.json(tokens(authState.validToken));
  }),
  http.post('/api/v1/auth/refresh', () => {
    authState.refreshCalls += 1;
    if (!authState.hasRefreshCookie) return unauthorized();
    authState.validToken = `access-r${authState.refreshCalls}`;
    return HttpResponse.json(tokens(authState.validToken));
  }),
  http.post('/api/v1/auth/logout', () => {
    authState.hasRefreshCookie = false;
    return new HttpResponse(null, { status: 204 });
  }),
  http.get('/api/v1/auth/me', ({ request }) => {
    if (request.headers.get('Authorization') !== `Bearer ${authState.validToken}`) return unauthorized();
    return HttpResponse.json({ result: { user, tenant: 'demo', roles: ['admin'] } });
  }),
  http.get('/actuator/health', () => HttpResponse.json({ status: 'UP' })),
];

export const server = setupServer(...handlers);

export function resetAuthState() {
  authState.hasRefreshCookie = false;
  authState.refreshCalls = 0;
  authState.validToken = 'access-1';
}
