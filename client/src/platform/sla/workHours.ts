import type { FieldValue } from '../../api/table';

/** 업무 시간표의 `hours` 값: 요일 → [시작, 종료] 목록 (P-16 §3) */
export const DAYS = ['mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun'] as const;
export type Day = (typeof DAYS)[number];
export type Span = [string, string];
export type WorkHours = Record<Day, Span[]>;

export function parseWorkHours(value: FieldValue): WorkHours {
  let source: unknown = value;
  if (typeof value === 'string') {
    try {
      source = JSON.parse(value);
    } catch {
      source = null;
    }
  }
  const of = (day: Day): Span[] => {
    const spans = source && typeof source === 'object' ? (source as Record<string, unknown>)[day] : null;
    return Array.isArray(spans) ? spans.filter(Array.isArray).map((s: unknown[]): Span => [String(s[0] ?? ''), String(s[1] ?? '')]) : [];
  };
  return Object.fromEntries(DAYS.map((d) => [d, of(d)])) as WorkHours;
}

/** 시간이 있는 요일만. 하나도 없으면 빈 값 */
export function toFieldValue(hours: WorkHours): FieldValue {
  const days = DAYS.filter((d) => hours[d].length > 0);
  return days.length === 0 ? null : JSON.stringify(Object.fromEntries(days.map((d) => [d, hours[d]])));
}

/** `9:00`·`0900` → `09:00`. 해석할 수 없으면 그대로 두고 서버가 알린다 */
export function normalizeTime(text: string): string {
  const m = /^(\d{1,2}):?(\d{2})$/.exec(text.trim());
  return m ? `${(m[1] ?? '').padStart(2, '0')}:${m[2]}` : text.trim();
}
