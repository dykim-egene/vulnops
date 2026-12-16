import { apiFetch } from './http';

/** SLA 플랫폼 API (P-16 §10). 정의와 시간표의 저장은 Table API로 한다 */

export interface SlaMeasurement {
  id: string;
  sla: string;
  /** 측정을 시작할 때의 이름 */
  name: string;
  kind: string;
  state: 'running' | 'paused' | 'completed' | 'cancelled';
  breached: boolean;
  started_at: string;
  /** 목표 시간 방식이 정지 중이면 정해지지 않아 없다 */
  target_at?: string;
  paused_at?: string;
  ended_at?: string;
  elapsed_seconds: number;
  /** 남은 업무 시간. 지났으면 음수 */
  remaining_seconds: number;
  percent: number;
}

export interface SlaPreviewInput {
  start: string;
  duration_minutes: number;
  calendar: string | null;
  thresholds: string | null;
}

export interface SlaPreview {
  target_at: string;
  points: { percent: number; at: string }[];
}

export const slaKeys = {
  record: (table: string, sysId: string) => ['sla', 'record', table, sysId] as const,
  list: (table: string, ids: string[]) => ['sla', 'list', table, ids] as const,
};

const post = (body: unknown) => ({ method: 'POST', body: JSON.stringify(body) });

export const fetchRecordSla = (table: string, sysId: string): Promise<SlaMeasurement[]> =>
  apiFetch<{ records: SlaMeasurement[] }>(`/api/v1/sla/record/${encodeURIComponent(table)}/${encodeURIComponent(sysId)}`).then((r) => r.records);

/** 목록의 SLA 컬럼: sys_id → 가장 급한 측정 (읽을 수 있고 진행 중인 측정이 있는 레코드만) */
export const fetchListSla = (table: string, ids: string[]): Promise<Record<string, SlaMeasurement>> =>
  apiFetch<{ records: Record<string, SlaMeasurement> }>('/api/v1/sla/list', post({ table, ids })).then((r) => r.records);

export const previewSla = (input: SlaPreviewInput): Promise<SlaPreview> => apiFetch<SlaPreview>('/api/v1/sla/preview', post(input));

export const recalculateSla = (id: string): Promise<SlaMeasurement> =>
  apiFetch<SlaMeasurement>(`/api/v1/sla/record/${encodeURIComponent(id)}/recalculate`, post({}));
