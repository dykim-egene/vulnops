import { apiFetch, publicFetch, refreshAccessToken, setAccessToken, type AuthUser, type TokenResult } from './http';

export type { AuthUser } from './http';

/** `GET /api/v1/auth/me` (P-04 §4) */
export interface Me {
  user: AuthUser;
  tenant: string;
  roles: string[];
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
