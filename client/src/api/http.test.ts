import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { authState, resetAuthState, server } from '../test/msw';
import { ApiError, apiFetch, setAccessToken, setSessionExpiredHandler } from './http';

beforeAll(() => server.listen());
afterEach(() => server.resetHandlers());
afterAll(() => server.close());
beforeEach(() => {
  resetAuthState();
  setAccessToken(null);
  setSessionExpiredHandler(null);
});

describe('apiFetch', () => {
  it('access token을 붙여 result를 돌려준다', async () => {
    setAccessToken('access-1');
    const me = await apiFetch<{ tenant: string }>('/api/v1/auth/me');
    expect(me.tenant).toBe('demo');
    expect(authState.refreshCalls).toBe(0);
  });

  it('401이면 refresh 후 한 번 재시도한다', async () => {
    authState.hasRefreshCookie = true;
    setAccessToken('expired');
    const me = await apiFetch<{ tenant: string }>('/api/v1/auth/me');
    expect(me.tenant).toBe('demo');
    expect(authState.refreshCalls).toBe(1);
  });

  it('동시에 받은 401은 refresh 한 번으로 묶는다', async () => {
    authState.hasRefreshCookie = true;
    setAccessToken('expired');
    await Promise.all([apiFetch('/api/v1/auth/me'), apiFetch('/api/v1/auth/me'), apiFetch('/api/v1/auth/me')]);
    expect(authState.refreshCalls).toBe(1);
  });

  it('refresh도 실패하면 세션 만료 핸들러를 부르고 ApiError(401)를 던진다', async () => {
    const expired = vi.fn();
    setSessionExpiredHandler(expired);
    setAccessToken('expired');
    const error = await apiFetch('/api/v1/auth/me').catch((e: unknown) => e);
    expect(error).toBeInstanceOf(ApiError);
    expect((error as ApiError).status).toBe(401);
    expect((error as ApiError).code).toBe('INVALID_CREDENTIALS');
    expect(expired).toHaveBeenCalledTimes(1);
  });
});
