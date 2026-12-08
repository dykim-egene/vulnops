import { fetchMe } from './auth';
import { apiFetch } from './http';
import { createRecord, deleteRecord, queryValues, runSerialized, updateRecord } from './table';
import { browserTimeZone, DATE_FORMATS, isValidTimeZone, oneOf, TIME_FORMATS, WEEK_STARTS, type DateSettings } from '../shared/format/datetime';
import { isSysId, isTableName } from '../shared/url';

/** `GET /api/v1/ui/navigator`의 `result` 형식 (P-09 §4, snake_case). 서버가 Role 필터링·order 정렬을 마친 트리. */
export type ModuleLinkType = 'LIST' | 'NEW' | 'HOMEPAGE' | 'URL' | 'SEPARATOR';

export interface NavModule {
  sys_id: string;
  title: string;
  link_type: ModuleLinkType;
  table: string | null;
  filter: string;
  view: string;
  /** 서버가 link_type 규칙으로 계산한 경로. SEPARATOR는 null. 클라이언트에서 toSafeLink로 재검증. */
  url: string | null;
  target: 'self' | 'blank';
  hint: string | null;
}

export interface NavApplication {
  sys_id: string;
  title: string;
  hint: string | null;
  modules: NavModule[];
}

export interface NavigatorTree {
  applications: NavApplication[];
}

export interface CurrentUser {
  sys_id: string;
  user_name: string;
  name: string;
  roles: string[];
  /** 가장 중이면 실제 사용자 user_name */
  impersonator: string | null;
  /** 로그인한 테넌트 키 (탭 제목 표시용) */
  tenant: string;
}

export interface HomePageSetting {
  /** sys_user_preference `vulnops.ui.home_page` */
  user_preference: string | null;
  /** sys_properties `vulnops.ui.home_page` */
  system_property: string | null;
}

/** 즐겨찾기·히스토리 항목 (`sys_ui_bookmark`, `sys_ui_navigator_history`) */
export interface SavedLink {
  sys_id: string;
  title: string;
  url: string;
}

export interface ShellUserData {
  bookmarks: SavedLink[];
  history: SavedLink[];
  /** `vulnops.ui.navigator.pinned` (설정 없으면 null) */
  pinned: boolean | null;
}

export const PREF_HOME_PAGE = 'vulnops.ui.home_page';
export const PREF_PINNED = 'vulnops.ui.navigator.pinned';
export const SHELL_HISTORY_LIMIT = 30;

const BOOKMARK = 'sys_ui_bookmark';
const HISTORY = 'sys_ui_navigator_history';
const PREFERENCE = 'sys_user_preference';

// 메뉴는 서버가 Role 필터링한 트리 (P-09 §4). 즐겨찾기·히스토리·설정은 Table API (§7.5).
// 서버가 user를 현재 사용자로 강제하므로 쓰기에는 user를 보내지 않는다. 읽기는 admin도 자기 것만 보도록 user 조건을 붙인다.

export function fetchNavigator(): Promise<NavigatorTree> {
  return apiFetch<NavigatorTree>('/api/v1/ui/navigator');
}

export async function fetchCurrentUser(): Promise<CurrentUser> {
  const { user, roles, impersonator, tenant } = await fetchMe();
  return {
    sys_id: user.sys_id,
    user_name: user.user_name,
    name: user.name ?? user.user_name,
    roles,
    impersonator: impersonator?.user_name ?? null,
    tenant,
  };
}

const str = (v: unknown): string => (typeof v === 'string' ? v : '');

export async function fetchHomePage(userSysId: string): Promise<HomePageSetting> {
  const [pref, prop] = await Promise.all([
    queryValues(PREFERENCE, { query: `user=${userSysId}^name=${PREF_HOME_PAGE}`, fields: ['value'], limit: 1 }),
    queryValues('sys_properties', { query: `name=${PREF_HOME_PAGE}`, fields: ['value'], limit: 1 }),
  ]);
  return {
    user_preference: str(pref.rows[0]?.value) || null,
    system_property: str(prop.rows[0]?.value) || null,
  };
}

const toLink = (r: Record<string, unknown>): SavedLink => ({ sys_id: str(r.sys_id), title: str(r.title), url: str(r.url) });

export async function fetchShellUserData(userSysId: string): Promise<ShellUserData> {
  const [bookmarks, history, pinned] = await Promise.all([
    queryValues(BOOKMARK, { query: `user=${userSysId}^ORDERBYorder^ORDERBYsys_created_on`, fields: ['sys_id', 'title', 'url'], limit: 100 }),
    queryValues(HISTORY, {
      query: `user=${userSysId}^ORDERBYDESCvisited_on`,
      fields: ['sys_id', 'title', 'url'],
      limit: SHELL_HISTORY_LIMIT,
    }),
    queryValues(PREFERENCE, { query: `user=${userSysId}^name=${PREF_PINNED}`, fields: ['value'], limit: 1 }),
  ]);
  const pinnedValue = str(pinned.rows[0]?.value);
  return {
    bookmarks: bookmarks.rows.map(toLink),
    history: history.rows.map(toLink),
    pinned: pinnedValue === '' ? null : pinnedValue === 'true',
  };
}

/** sys_ui_bookmark·sys_ui_navigator_history.title은 varchar(255). 긴 레코드 표시값 제목도 저장되게 자른다 */
const TITLE_MAX = 255;
const clipTitle = (title: string) => (title.length > TITLE_MAX ? `${title.slice(0, TITLE_MAX - 1)}…` : title);

export async function addBookmark(title: string, url: string): Promise<string> {
  const r = await createRecord(BOOKMARK, { title: clipTitle(title), url });
  return str(r.sys_id);
}

export function removeBookmark(sysId: string): Promise<void> {
  return deleteRecord(BOOKMARK, sysId);
}

/** 페이지 방문 기록 (P-09 §7.5). `table`·`documentKey`는 범용 폼 경로에서 얻는다. */
export async function addHistory(title: string, url: string): Promise<string> {
  const [, , table, key] = url.split('?')[0]?.split('/') ?? [];
  const values: Record<string, string> = { title: clipTitle(title), url, visited_on: new Date().toISOString() };
  // 범용 리스트·폼 경로(`/app/{table}/list|new|{sysId}`)일 때만 테이블 (`/app/home`, `/app/search`는 아님)
  const recordPage = isSysId(key);
  if (isTableName(table) && (key === 'list' || key === 'new' || recordPage)) values.table_name = table;
  if (recordPage) values.document_key = key;
  const r = await createRecord(HISTORY, values);
  return str(r.sys_id);
}

/** 같은 URL이 최신 항목이면 방문 시각만 갱신 */
export async function touchHistory(sysId: string, title: string): Promise<void> {
  await updateRecord(HISTORY, sysId, { visited_on: new Date().toISOString(), title: clipTitle(title) });
}

export function savePreference(userSysId: string, name: string, value: string): Promise<void> {
  const query = `user=${userSysId}^name=${name}`;
  return runSerialized(`${PREFERENCE}:${query}`, async () => {
    const existing = await queryValues(PREFERENCE, { query, fields: ['sys_id'], limit: 1 });
    const id = str(existing.rows[0]?.sys_id);
    if (id) await updateRecord(PREFERENCE, id, { value });
    else await createRecord(PREFERENCE, { name, value });
  });
}

/** 날짜·시간 표시 설정이 들어 있는 시스템 속성 (P-19 §4.1). 모든 사용자가 읽을 수 있다 */
export const DATE_PROPERTIES = {
  dateFormat: 'vulnops.sys.date_format',
  timeFormat: 'vulnops.sys.time_format',
  firstDayOfWeek: 'vulnops.sys.first_day_of_week',
} as const;
const PROP_TIME_ZONE = 'vulnops.sys.default_time_zone';

/**
 * 화면의 날짜·시간 설정. 형식은 테넌트 속성(P-19 §4.1), TZ는 `/auth/me` time_zone → `vulnops.sys.default_time_zone` →
 * 브라우저 TZ (P-08 §6.3). 사용자·속성 값은 자유 문자열이라 모르는 값이면 건너뛴다.
 */
export async function fetchDateSettings(): Promise<DateSettings> {
  const names = [...Object.values(DATE_PROPERTIES), PROP_TIME_ZONE];
  const [{ user }, page] = await Promise.all([
    fetchMe(),
    queryValues('sys_properties', { query: `nameIN${names.join(',')}`, fields: ['name', 'value'], limit: names.length }),
  ]);
  const property = (name: string) => str(page.rows.find((r) => r.name === name)?.value);
  return {
    timeZone: [user.time_zone, property(PROP_TIME_ZONE), browserTimeZone()].find(isValidTimeZone) ?? 'UTC',
    dateFormat: oneOf(DATE_FORMATS, property(DATE_PROPERTIES.dateFormat)),
    timeFormat: oneOf(TIME_FORMATS, property(DATE_PROPERTIES.timeFormat)),
    firstDayOfWeek: oneOf(WEEK_STARTS, property(DATE_PROPERTIES.firstDayOfWeek)),
  };
}
