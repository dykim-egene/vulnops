/** 셸 화면 경로 규칙 (P-09 §2.3, §3). */
const INTERNAL_PREFIXES = ['/app/', '/p/'] as const;
export const DEFAULT_HOME = '/app/home';

export type SafeLink = { kind: 'internal'; to: string } | { kind: 'external'; href: string };

export const PORTAL_HOME = '/portal';

/** `/portal`, `/portal/…`, `/portal?…` (`/portalx`는 아님, P-15 §B.3) */
const isPortalPath = (url: string) => url === PORTAL_HOME || url.startsWith('/portal/') || url.startsWith('/portal?');

/** `/app/`·`/p/`(UI 페이지)·`/portal`(포털)로 시작하는 내부 경로인지. `//`·역슬래시·공백·제어문자가 있으면 거부한다 (서버 `UserDataWriteHook`과 같은 규칙). */
export function isAppPath(url: string): boolean {
  const prefixed = INTERNAL_PREFIXES.some((prefix) => url.startsWith(prefix)) || isPortalPath(url);
  // eslint-disable-next-line no-control-regex
  return prefixed && !url.includes('//') && !/[\\\s\u0000-\u001f\u007f]/.test(url);
}

/**
 * 메뉴·즐겨찾기·히스토리 URL을 렌더링 가능한 링크로 바꾼다.
 * 내부 경로는 셸 안에서, http/https는 새 탭으로 연다. 그 외(`javascript:` 등)는 null.
 */
export function toSafeLink(url: string | null | undefined): SafeLink | null {
  if (!url) return null;
  if (isAppPath(url)) return { kind: 'internal', to: url };
  try {
    const parsed = new URL(url);
    if (parsed.protocol === 'http:' || parsed.protocol === 'https:') {
      return { kind: 'external', href: parsed.href };
    }
  } catch {
    // 절대 URL이 아니면 허용하지 않는다.
  }
  return null;
}

/**
 * 사용자 설정 → 시스템 속성 → 기본값 순서로 홈 페이지를 정한다 (P-09 §2.4).
 * 유효 Role이 하나도 없으면 설정과 상관없이 포털이다 (P-15 §B.3 Q-B1). `roles`가 null이면(사용자를 못 읽음) 이 규칙을 건너뛴다.
 */
export function resolveHomePage(userPreference: string | null, systemProperty: string | null, roles: readonly string[] | null = null): string {
  if (roles?.length === 0) return PORTAL_HOME;
  for (const candidate of [userPreference, systemProperty]) {
    if (candidate && isAppPath(candidate)) return candidate;
  }
  return DEFAULT_HOME;
}

function withParams(path: string, params: Record<string, string>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value) search.set(key, value);
  }
  const query = search.toString();
  return query ? `${path}?${query}` : path;
}

export const appPaths = {
  list: (table: string, query = '', view = '') => withParams(`/app/${table}/list`, { query, view }),
  newRecord: (table: string, view = '') => withParams(`/app/${table}/new`, { view }),
  record: (table: string, sysId: string, view = '') => withParams(`/app/${table}/${sysId}`, { view }),
  uiPage: (pageId: string) => `/p/${encodeURIComponent(pageId)}`,
  search: (q: string) => withParams('/app/search', { q }),
  /** 폼 디자이너 (P-08 §10). default 뷰는 생략 */
  designer: (table: string, view = '') => withParams('/app/form-designer', { table, view: view === 'default' ? '' : view }),
};

/** 포털 화면 (P-15 §B.2) */
export const portalPaths = {
  home: () => PORTAL_HOME,
  forms: (category = '') => withParams('/portal/forms', { category }),
  form: (formId: string) => `/portal/forms/${encodeURIComponent(formId)}`,
  requests: (state = '') => withParams('/portal/requests', { state }),
  request: (table: string, sysId: string) => `/portal/requests/${table}/${sysId}`,
};

const TABLE_NAME = /^[a-z][a-z0-9_]{0,79}$/;
const SYS_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export const isTableName = (value: string | undefined): value is string => !!value && TABLE_NAME.test(value);
export const isSysId = (value: string | undefined): value is string => !!value && SYS_ID.test(value);
