import { apiFetch, apiRequest } from './http';

/** Table API 클라이언트 (P-03 §7, api-contract.md). UI도 이 경로로만 레코드에 접근한다. */

export type FieldValue = string | number | boolean | null | Record<string, unknown> | unknown[];

/** `display_value=all` 응답의 필드 값 */
export interface DisplayPair {
  value: FieldValue;
  display_value: string | null;
  link?: string;
}

export type RecordValues = Record<string, FieldValue>;
export type DisplayRecord = Record<string, DisplayPair>;

export interface QueryParams {
  query?: string;
  fields?: string[];
  limit?: number;
  offset?: number;
  view?: string;
}

export interface QueryPage<T> {
  rows: T[];
  total: number;
}

const tablePath = (table: string) => `/api/v1/table/${encodeURIComponent(table)}`;
const recordPath = (table: string, sysId: string) => `${tablePath(table)}/${encodeURIComponent(sysId)}`;

function search(params: Record<string, string | number | undefined>): string {
  const s = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== '') s.set(key, String(value));
  }
  const q = s.toString();
  return q ? `?${q}` : '';
}

function queryString(params: QueryParams, displayValue: 'all' | 'false'): string {
  return search({
    query: params.query,
    fields: params.fields && params.fields.length > 0 ? params.fields.join(',') : undefined,
    limit: params.limit,
    offset: params.offset,
    view: params.view,
    display_value: displayValue === 'all' ? 'all' : undefined,
  });
}

/** 목록 (값+표시값). 총 건수는 `X-Total-Count`. */
export async function queryRecords(table: string, params: QueryParams = {}): Promise<QueryPage<DisplayRecord>> {
  const { result, headers } = await apiRequest<DisplayRecord[]>(tablePath(table) + queryString(params, 'all'));
  return { rows: result, total: Number(headers.get('X-Total-Count') ?? result.length) };
}

/** 목록 (값만) */
export async function queryValues(table: string, params: QueryParams = {}): Promise<QueryPage<RecordValues>> {
  const { result, headers } = await apiRequest<RecordValues[]>(tablePath(table) + queryString(params, 'false'));
  return { rows: result, total: Number(headers.get('X-Total-Count') ?? result.length) };
}

export function getRecord(table: string, sysId: string): Promise<DisplayRecord> {
  return apiFetch<DisplayRecord>(recordPath(table, sysId) + search({ display_value: 'all' }));
}

export function createRecord(table: string, values: RecordValues): Promise<RecordValues> {
  return apiFetch<RecordValues>(tablePath(table), { method: 'POST', body: JSON.stringify(values) });
}

/** 바뀐 필드만 PATCH. `modCount`가 있으면 `If-Match`로 낙관적 잠금 (409). */
export function updateRecord(table: string, sysId: string, changes: RecordValues, modCount?: number): Promise<RecordValues> {
  const headers: Record<string, string> = {};
  if (modCount !== undefined) headers['If-Match'] = `"${modCount}"`;
  return apiFetch<RecordValues>(recordPath(table, sysId), { method: 'PATCH', body: JSON.stringify(changes), headers });
}

export async function deleteRecord(table: string, sysId: string): Promise<void> {
  await apiFetch<unknown>(recordPath(table, sysId), { method: 'DELETE' });
}

/** `display_value=all` 값에서 원래 값 */
export function rawValue(pair: DisplayPair | undefined): FieldValue {
  return pair === undefined ? null : pair.value;
}

/** 표시용 문자열 */
export function displayText(pair: DisplayPair | undefined): string {
  if (!pair) return '';
  if (pair.display_value !== null && pair.display_value !== undefined) return pair.display_value;
  const v = pair.value;
  if (v === null || v === undefined) return '';
  return typeof v === 'object' ? JSON.stringify(v) : String(v);
}

const queues = new Map<string, Promise<unknown>>();

/**
 * 같은 key의 작업을 차례로 실행한다. "조회 후 없으면 생성" 저장이 동시에 두 번 POST해서
 * UNIQUE 위반이 나지 않게 한다. 앞 작업이 실패해도 다음 작업은 실행한다.
 */
export function runSerialized<T>(key: string, task: () => Promise<T>): Promise<T> {
  const prev = queues.get(key) ?? Promise.resolve();
  const next = prev.then(task, task);
  const tail = next.catch(() => undefined);
  queues.set(key, tail);
  void tail.then(() => {
    if (queues.get(key) === tail) queues.delete(key);
  });
  return next;
}
