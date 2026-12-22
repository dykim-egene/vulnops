import { http, HttpResponse } from 'msw';
import { setupServer } from 'msw/node';
import { koResult } from './langKo';

/** 테스트용 인증 서버 상태. 각 테스트가 beforeEach에서 초기화한다. */
export const authState = {
  hasRefreshCookie: false,
  refreshCalls: 0,
  /** 마지막으로 발급한 access token */
  validToken: 'access-1',
  /**
   * 이 테스트에서 발급한 access token (실제 JWT처럼 refresh 후에도 만료 전까지 유효).
   */
  issuedTokens: new Set<string>(['access-1']),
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
  // 환경 도메인이 없는 서버: 테넌트를 입력한다 (P-04 §11.6)
  http.get('/api/v1/auth/site', () => HttpResponse.json({ result: { tenant: null } })),
  // 고객 브랜딩 없음: 기본값 (P-15 §A.4)
  http.get('/api/v1/public/branding', () =>
    HttpResponse.json({
      result: { title: null, message: null, footer: null, accent_color: null, background: 'plain', background_color: null, layout: 'center' },
    }),
  ),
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
    authState.issuedTokens.add(authState.validToken);
    return HttpResponse.json(tokens(authState.validToken));
  }),
  http.post('/api/v1/auth/logout', () => {
    authState.hasRefreshCookie = false;
    return new HttpResponse(null, { status: 204 });
  }),
  http.get('/api/v1/auth/me', ({ request }) => {
    const token = request.headers.get('Authorization')?.replace(/^Bearer /, '') ?? '';
    if (!authState.issuedTokens.has(token)) return unauthorized();
    return HttpResponse.json({ result: { user, tenant: 'demo', roles: ['admin'] } });
  }),
  http.get('/actuator/health', () => HttpResponse.json({ status: 'UP' })),
  // 셸 기본값: 빈 메뉴, 빈 사용자 데이터 (P-09 §7.5). 화면 테스트는 server.use로 덮어쓴다
  http.get('/api/v1/ui/navigator', () => HttpResponse.json({ result: { applications: [] } })),
  http.get('/api/v1/table/:table', () =>
    HttpResponse.json({ result: [] }, { headers: { 'X-Total-Count': '0' } }),
  ),
  http.post('/api/v1/table/:table', () =>
    HttpResponse.json({ result: { sys_id: '00000000-0000-7000-8000-000000000001' } }, { status: 201 }),
  ),
  // admin 셸의 Update Set 선택기 (P-07 §6)
  http.get('/api/v1/updateset/current', () =>
    HttpResponse.json({ result: { sysId: null, name: 'Default', state: 'in_progress', application: null, scope: 'global' } }),
  ),
  http.get('/api/v1/approval/inbox/count', () => HttpResponse.json({ result: { todo: 0 } })),
  http.get('/api/v1/updateset/scope', () =>
    HttpResponse.json({ result: { sysId: 'scope-global', scope: 'global', name: 'Global' } }),
  ),
  // 화면 테스트는 한국어 사용자로 검증한다 (P-19)
  http.get('/api/v1/i18n/messages', () => HttpResponse.json({ result: koResult })),
  /**
   * 맨 마지막: 처리기가 없는 요청을 실제 네트워크로 내보내지 않는다. 내보내면 로컬에서 떠 있는 서버(localhost:3000)가
   * 401을 돌려줘 → refresh 후에도 401 → 세션 만료로 테스트가 간헐 실패했다. 501로 막고 어떤 요청인지 경고한다.
   */
  http.all('*', ({ request }) => {
    console.warn(`[MSW] 처리기 없는 요청: ${request.method} ${request.url}`);
    return HttpResponse.json({ title: 'No test handler', status: 501 }, { status: 501 });
  }),
];

export const server = setupServer(...handlers);

export function resetAuthState() {
  authState.hasRefreshCookie = false;
  authState.refreshCalls = 0;
  authState.validToken = 'access-1';
  authState.issuedTokens = new Set(['access-1']);
}
