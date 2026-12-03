/**
 * API 클라이언트 (P-04 §6). Access token은 이 모듈의 메모리에만 둔다 (localStorage 금지, client/CLAUDE.md).
 * 401이면 refresh를 1회 시도하고, 동시에 들어온 refresh는 하나로 묶는다. refresh도 실패하면 세션 만료 핸들러를 부른다.
 */

export interface FieldErrorDetail {
  field: string;
  message: string;
}

/** RFC 9457 Problem Details + `code`, `errors[]` (api-contract.md) */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string | undefined;
  readonly errors: FieldErrorDetail[];

  constructor(status: number, code: string | undefined, message: string, errors: FieldErrorDetail[] = []) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
    this.errors = errors;
  }
}

export interface AuthUser {
  sys_id: string;
  user_name: string;
  name: string | null;
  time_zone: string | null;
  language: string | null;
}

export interface TokenResult {
  access_token: string;
  token_type: 'Bearer';
  expires_in: number;
  user: AuthUser;
}

const REFRESH_PATH = '/api/v1/auth/refresh';

let accessToken: string | null = null;
let refreshing: Promise<TokenResult | null> | null = null;
let onSessionExpired: (() => void) | null = null;

export function setAccessToken(token: string | null): void {
  accessToken = token;
}

export function hasAccessToken(): boolean {
  return accessToken !== null;
}

/** refresh까지 실패해 다시 로그인해야 할 때 호출된다 (AuthProvider가 등록). */
export function setSessionExpiredHandler(handler: (() => void) | null): void {
  onSessionExpired = handler;
}

async function toApiError(res: Response): Promise<ApiError> {
  let code: string | undefined;
  let message = `HTTP ${res.status}`;
  let errors: FieldErrorDetail[] = [];
  try {
    const body = (await res.json()) as { code?: string; detail?: string; title?: string; errors?: unknown };
    code = body.code;
    message = body.detail ?? body.title ?? message;
    if (Array.isArray(body.errors)) {
      errors = body.errors.filter(
        (e): e is FieldErrorDetail =>
          typeof e === 'object' && e !== null && typeof (e as FieldErrorDetail).field === 'string' && typeof (e as FieldErrorDetail).message === 'string',
      );
    }
  } catch {
    // 본문이 JSON이 아니면 상태 코드만 사용
  }
  return new ApiError(res.status, code, message, errors);
}

/** refresh 쿠키로 새 access token을 받는다. 동시 호출은 같은 요청을 공유한다. 실패하면 null. */
export function refreshAccessToken(): Promise<TokenResult | null> {
  refreshing ??= (async () => {
    try {
      const res = await fetch(REFRESH_PATH, {
        method: 'POST',
        credentials: 'same-origin',
        headers: { Accept: 'application/json' },
      });
      if (!res.ok) {
        accessToken = null;
        return null;
      }
      const { result } = (await res.json()) as { result: TokenResult };
      accessToken = result.access_token;
      return result;
    } catch {
      return null;
    } finally {
      refreshing = null;
    }
  })();
  return refreshing;
}

function send(path: string, init: RequestInit): Promise<Response> {
  const headers = new Headers(init.headers);
  if (!headers.has('Accept')) headers.set('Accept', 'application/json');
  if (init.body !== undefined && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json');
  if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`);
  return fetch(path, { ...init, headers, credentials: 'same-origin' });
}

/** 인증이 필요한 API 호출. 성공 시 응답의 `result`를 돌려준다 (204면 undefined). */
export async function apiFetch<T>(path: string, init: RequestInit = {}): Promise<T> {
  return (await apiRequest<T>(path, init)).result;
}

export interface ApiResponse<T> {
  result: T;
  headers: Headers;
}

/** {@link apiFetch}와 같지만 응답 헤더(`X-Total-Count`, `ETag`)도 돌려준다. */
export async function apiRequest<T>(path: string, init: RequestInit = {}): Promise<ApiResponse<T>> {
  let res = await send(path, init);
  if (res.status === 401) {
    const refreshed = await refreshAccessToken();
    if (refreshed) {
      res = await send(path, init);
    }
    if (res.status === 401) {
      accessToken = null;
      onSessionExpired?.();
    }
  }
  if (!res.ok) throw await toApiError(res);
  if (res.status === 204) return { result: undefined as T, headers: res.headers };
  const body = (await res.json()) as { result: T };
  return { result: body.result, headers: res.headers };
}

/** 인증 없이 호출하는 공개 API (로그인 등). 401을 refresh로 처리하지 않는다. */
export async function publicFetch<T>(path: string, init: RequestInit = {}): Promise<T> {
  const res = await send(path, init);
  if (!res.ok) throw await toApiError(res);
  if (res.status === 204) return undefined as T;
  const body = (await res.json()) as { result: T };
  return body.result;
}

/**
 * `result`로 감싸지 않은 본문을 **받은 그대로의 문자열**로 돌려주는 API (Update Set Export 등). 401 처리는 {@link apiRequest}와 같다.
 * 파싱하지 않는다: JS로 다시 직렬화하면 숫자 표기(`100.0` → `100`, 2^53 초과 정수)가 바뀌어 패키지 체크섬이 깨진다.
 */
export async function apiFetchText(path: string, init: RequestInit = {}): Promise<string> {
  let res = await send(path, init);
  if (res.status === 401) {
    const refreshed = await refreshAccessToken();
    if (refreshed) res = await send(path, init);
    if (res.status === 401) {
      accessToken = null;
      onSessionExpired?.();
    }
  }
  if (!res.ok) throw await toApiError(res);
  return res.text();
}
