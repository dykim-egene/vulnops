import type { Holiday, HolidayItem } from '../../api/sla';

/** 날짜 계산은 `yyyy-MM-dd`를 UTC 자정으로 본다 (TZ·서머타임 영향 없음) */
const DAY = 86_400_000;
const toMs = (date: string) => Date.parse(`${date}T00:00:00Z`);
const toDate = (ms: number) => new Date(ms).toISOString().slice(0, 10);

export const addDays = (date: string, days: number) => toDate(toMs(date) + days * DAY);
export const weekday = (date: string) => new Date(toMs(date)).getUTCDay();
export const isDate = (text: string) => /^\d{4}-\d{2}-\d{2}$/.test(text) && !Number.isNaN(toMs(text));
const isLeap = (year: number) => new Date(Date.UTC(year, 1, 29)).getUTCMonth() === 1;

export interface Occurrence {
  holiday: Holiday;
  start: string;
  end: string;
}

/** 그해에 걸치는 휴일. 매년 반복은 그해 날짜로 바꾼다 (서버 `WorkCalendar.Holiday`와 같은 규칙) */
export function holidaysOf(year: number, holidays: Holiday[]): Occurrence[] {
  const out: Occurrence[] = [];
  const add = (holiday: Holiday, start: string, end: string) => {
    if (start <= `${year}-12-31` && end >= `${year}-01-01`) out.push({ holiday, start, end });
  };
  for (const h of holidays) {
    if (!h.repeat_yearly) {
      add(h, h.start_date, h.end_date);
      continue;
    }
    const length = (toMs(h.end_date) - toMs(h.start_date)) / DAY;
    const monthDay = h.start_date.slice(4);
    for (const y of [year - 1, year]) {
      if (monthDay === '-02-29' && !isLeap(y)) continue;
      const start = `${y}${monthDay}`;
      add(h, start, addDays(start, length));
    }
  }
  return out.sort((a, b) => a.start.localeCompare(b.start) || a.holiday.name.localeCompare(b.holiday.name));
}

const yearOf = (date: string) => Number(date.slice(0, 4));

/** 지난해의 반복하지 않는 휴일을 새해 날짜로. 2월 29일이 없으면 28일 */
export function copyFrom(year: number, holidays: Holiday[]): HolidayItem[] {
  return holidays
    .filter((h) => !h.repeat_yearly && yearOf(h.start_date) === year)
    .map((h) => {
      const length = (toMs(h.end_date) - toMs(h.start_date)) / DAY;
      const day = h.start_date.slice(4);
      const start = `${year + 1}${day === '-02-29' ? '-02-28' : day}`;
      return { name: h.name, start_date: start, end_date: addDays(start, length), repeat_yearly: false };
    });
}

/** 11월부터 다음 해 휴일이 없는지. 매년 반복 휴일만 쓰는 달력은 빠진 것이 아니다 */
export function missingYear(today: string, holidays: Holiday[]): number | null {
  if (today.slice(5, 7) < '11') return null;
  const next = yearOf(today) + 1;
  const dated = holidays.filter((h) => !h.repeat_yearly);
  if (dated.length === 0 && holidays.length > 0) return null;
  return dated.some((h) => yearOf(h.end_date) >= next) ? null : next;
}

/** 한글 엑셀은 CSV를 EUC-KR로 저장한다 */
export function decodeText(bytes: ArrayBuffer): string {
  const head = new Uint8Array(bytes.slice(0, 2));
  if (head[0] === 0xff && head[1] === 0xfe) return new TextDecoder('utf-16le').decode(bytes);
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch {
    return new TextDecoder('euc-kr').decode(bytes);
  }
}
