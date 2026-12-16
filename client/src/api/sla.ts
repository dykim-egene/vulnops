import { apiFetch } from './http';
import { queryValues } from './table';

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

// ---------------------------------------------------------------- 휴일 달력 (P-16 §3.1)

/** 검사·저장할 휴일. 날짜는 `yyyy-MM-dd` */
export interface HolidayItem {
  name: string;
  start_date: string;
  end_date: string;
  repeat_yearly: boolean;
}

export interface Holiday extends HolidayItem {
  sys_id: string;
}

export interface CheckedHoliday extends HolidayItem {
  status: 'new' | 'duplicate' | 'error';
  message?: string;
}

export interface HolidayCheck {
  items: CheckedHoliday[];
  /** 파일에서 읽지 못한 항목 */
  errors: { line: number; name: string; message: string }[];
}

export const holidayKeys = {
  all: (calendar: string) => ['sla', 'holidays', calendar] as const,
  check: (calendar: string, items: HolidayItem[]) => ['sla', 'holidays', calendar, 'check', items] as const,
  affected: (calendar: string) => ['sla', 'holidays', calendar, 'affected'] as const,
};

const PAGE = 1000;

export async function fetchHolidays(calendar: string): Promise<Holiday[]> {
  const out: Holiday[] = [];
  for (;;) {
    const page = await queryValues('sys_holiday', {
      query: `calendar=${calendar}^ORDERBYstart_date^ORDERBYsys_id`,
      fields: ['sys_id', 'name', 'start_date', 'end_date', 'repeat_yearly'],
      limit: PAGE,
      offset: out.length,
    });
    for (const r of page.rows) {
      const start = String(r.start_date);
      out.push({
        sys_id: String(r.sys_id),
        name: String(r.name),
        start_date: start,
        end_date: r.end_date ? String(r.end_date) : start,
        repeat_yearly: r.repeat_yearly === true,
      });
    }
    if (page.rows.length < PAGE) return out;
  }
}

const holidayPath = (calendar: string) => `/api/v1/sla/holiday-calendar/${encodeURIComponent(calendar)}`;

/** 저장하지 않고 검사한다. 파일 내용이나 휴일 목록 */
export const checkHolidays = (
  calendar: string,
  input: { format: 'csv' | 'ics'; content: string } | { items: HolidayItem[] },
): Promise<HolidayCheck> => apiFetch<HolidayCheck>(`${holidayPath(calendar)}/check`, post(input));

/** 모두 저장하거나 하나도 저장하지 않는다 */
export const saveHolidays = (calendar: string, items: HolidayItem[]): Promise<number> =>
  apiFetch<{ count: number }>(`${holidayPath(calendar)}/holidays`, post({ items })).then((r) => r.count);

/** 이 달력을 쓰는 진행 중인 측정 수 */
export const fetchAffected = (calendar: string): Promise<number> =>
  apiFetch<{ count: number }>(`${holidayPath(calendar)}/recalculate`).then((r) => r.count);

export const recalculateAll = (calendar: string): Promise<number> =>
  apiFetch<{ count: number }>(`${holidayPath(calendar)}/recalculate`, post({})).then((r) => r.count);
