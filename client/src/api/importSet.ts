import { apiFetch } from './http';

/** 데이터 가져오기 플랫폼 API (P-14 §8). 정의·맵·매핑의 저장은 Table API로 한다 */

export interface ImportSource {
  api_name: string;
  name: string;
  description: string | null;
  format: 'csv' | 'xml' | 'json';
}

export type ImportState = 'loaded' | 'queued' | 'running' | 'completed' | 'completed_with_errors' | 'cancelled' | 'failed';

export interface ImportSet {
  sys_id: string;
  number: string;
  source: { api_name: string; name: string } | null;
  file_name: string | null;
  file_size: number;
  state: ImportState;
  requested_by: string | null;
  loaded_at: string | null;
  started_at: string | null;
  finished_at: string | null;
  total_rows: number;
  /** 생성·갱신·변경 없음은 레코드 수, 건너뜀·오류는 행 수 */
  inserted: number;
  updated: number;
  unchanged: number;
  skipped: number;
  errors: number;
  error: string | null;
  /** 아직 처리하지 않은 행 (진행률) */
  pending_rows: number;
}

export type RowState = 'pending' | 'done' | 'skipped' | 'error';

export interface FieldChange {
  old: string | null;
  new: string | null;
}

/** 맵 하나의 결과 */
export interface MapResult {
  map: string;
  name: string;
  table: string;
  action: 'insert' | 'update' | 'unchanged' | 'skipped';
  sys_id?: string;
  reason?: string;
  /** 미리 실행에서만 */
  changes?: Record<string, FieldChange>;
}

export interface ImportRow {
  sequence: number;
  row_number: number;
  data: Record<string, string> | null;
  state: RowState;
  /** 처리 전이거나 파일 해석 오류 행이면 null */
  results: MapResult[] | null;
  error: string | null;
}

export interface ImportRows {
  total: number;
  rows: ImportRow[];
}

export interface PreviewRow {
  sequence: number;
  row_number: number;
  state: 'done' | 'skipped' | 'error';
  error: string | null;
  maps: MapResult[];
}

export interface Preview {
  rows: PreviewRow[];
  timed_out: boolean;
  effects: { kind: string; target: string; summary: string }[];
}

export interface Sample {
  columns: string[];
  rows: Record<string, string>[];
  total_rows: number;
  errors: { row_number: number; message: string }[];
}

/** 끝나지 않은 상태: 진행률을 다시 읽는다 */
export const ACTIVE_STATES: readonly ImportState[] = ['queued', 'running'];

export const importKeys = {
  sources: ['import', 'sources'] as const,
  set: (id: string) => ['import', 'set', id] as const,
  rows: (id: string, state: RowState | '', offset: number) => ['import', 'rows', id, state, offset] as const,
};

const base = '/api/v1/import';
const fileBody = (file: Blob): RequestInit => ({
  method: 'POST',
  body: file,
  headers: { 'Content-Type': 'application/octet-stream' },
});
const post = (body?: unknown): RequestInit => ({ method: 'POST', body: JSON.stringify(body ?? {}) });

export const fetchImportSources = (): Promise<ImportSource[]> => apiFetch(`${base}/sources`);

/** 본문 = 파일 (multipart 아님, §8) */
export const uploadImport = (apiName: string, file: File): Promise<ImportSet> =>
  apiFetch(`${base}/sources/${encodeURIComponent(apiName)}/sets?file_name=${encodeURIComponent(file.name)}`, fileBody(file));

export const fetchImportSet = (id: string): Promise<ImportSet> => apiFetch(`${base}/sets/${encodeURIComponent(id)}`);

export const fetchImportRows = (id: string, state: RowState | '', limit: number, offset: number): Promise<ImportRows> => {
  const params = new URLSearchParams({ limit: String(limit), offset: String(offset) });
  if (state) params.set('state', state);
  return apiFetch(`${base}/sets/${encodeURIComponent(id)}/rows?${params.toString()}`);
};

/** 고른 행이 없으면 앞 100행 */
export const previewImport = (id: string, rows?: number[]): Promise<Preview> =>
  apiFetch(`${base}/sets/${encodeURIComponent(id)}/preview`, post(rows ? { rows } : {}));

export const runImport = (id: string, onlyErrors = false): Promise<ImportSet> =>
  apiFetch(`${base}/sets/${encodeURIComponent(id)}/run`, post(onlyErrors ? { only: 'error' } : {}));

export const cancelImport = (id: string): Promise<ImportSet> => apiFetch(`${base}/sets/${encodeURIComponent(id)}/cancel`, post());

/** 매핑 편집: 정의의 형식으로 예시 파일을 읽는다. 저장하지 않는다 */
export const readSample = (sourceId: string, file: File): Promise<Sample> =>
  apiFetch(`${base}/definitions/${encodeURIComponent(sourceId)}/sample`, fileBody(file));
