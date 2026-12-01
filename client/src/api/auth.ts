import { apiFetch, publicFetch, refreshAccessToken, setAccessToken, type AuthUser, type TokenResult } from './http';

export type { AuthUser } from './http';

/** `GET /api/v1/auth/me` (P-04 §4, §8) */
export interface Me {
  user: AuthUser;
  tenant: string;
  roles: string[];
  elevated_roles?: { name: string; active: boolean }[];
  /** 가장 중이면 실제 로그인 사용자 */
  impersonator?: { sys_id: string; user_name: string } | null;
}

export async function login(tenant: string, userName: string, password: string): Promise<AuthUser> {
  const result = await publicFetch<TokenResult>('/api/v1/auth/login', {
    method: 'POST',
    body: JSON.stringify({ tenant, user_name: userName, password }),
  });
  setAccessToken(result.access_token);
  return result.user;
}

/** 새로고침 후 refresh 쿠키로 세션 복구. 쿠키가 없거나 만료되면 null. */
export async function restoreSession(): Promise<AuthUser | null> {
  const result = await refreshAccessToken();
  return result?.user ?? null;
}

export async function logout(): Promise<void> {
  try {
    await publicFetch<undefined>('/api/v1/auth/logout', { method: 'POST' });
  } finally {
    setAccessToken(null);
  }
}

export function fetchMe(): Promise<Me> {
  return apiFetch<Me>('/api/v1/auth/me');
}

/** admin이 다른 사용자로 가장한다 (P-04 §8.3). 같은 세션에 대상 사용자 토큰이 발급된다. */
export async function impersonate(userName: string): Promise<AuthUser> {
  const found = await apiFetch<{ sys_id: string }[]>(
    `/api/v1/table/sys_user?query=${encodeURIComponent(`user_name=${userName}`)}&fields=sys_id&limit=1`,
  );
  const target = found[0];
  if (!target) throw new Error('user not found');
  const result = await apiFetch<TokenResult>('/api/v1/auth/impersonate', {
    method: 'POST',
    body: JSON.stringify({ user: target.sys_id }),
  });
  setAccessToken(result.access_token);
  return result.user;
}

/** 가장 종료 → 실제 사용자 토큰 */
export async function endImpersonation(): Promise<AuthUser> {
  const result = await apiFetch<TokenResult>('/api/v1/auth/impersonate/end', { method: 'POST' });
  setAccessToken(result.access_token);
  return result.user;
}
