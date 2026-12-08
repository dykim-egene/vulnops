import { currentLanguage } from '../i18n';

/**
 * 화면에 나오는 모든 날짜·시간의 표시와 입력 해석 (P-19 §4.1). 서버는 ISO-8601 UTC로 저장하고, 화면에서만 사용자 TZ와
 * 테넌트 형식으로 바꾼다. 날짜만 있는 값은 TZ를 바꾸지 않는다. 서버 표시값은 `DateTimeFormats`가 같은 규칙으로 만든다.
 * 다른 파일에서 `toLocaleString`·`Intl.DateTimeFormat`을 쓰지 않는다 (lint로 막음).
 */

/** 고를 수 있는 형식. 첫 번째가 기본값 */
export const DATE_FORMATS = [
  'yyyy-MM-dd',
  'yyyy/MM/dd',
  'yyyy.MM.dd',
  'MM/dd/yyyy',
  'dd/MM/yyyy',
  'dd.MM.yyyy',
  'dd-MM-yyyy',
  'dd MMM yyyy',
  'MMM dd, yyyy',
] as const;
export const TIME_FORMATS = ['HH:mm:ss', 'HH:mm', 'hh:mm:ss a', 'hh:mm a'] as const;
export const WEEK_STARTS = ['monday', 'sunday'] as const;

export interface DateSettings {
  timeZone: string;
  dateFormat: (typeof DATE_FORMATS)[number];
  timeFormat: (typeof TIME_FORMATS)[number];
  firstDayOfWeek: (typeof WEEK_STARTS)[number];
}

export const DEFAULT_DATE_SETTINGS: DateSettings = {
  timeZone: 'UTC',
  dateFormat: DATE_FORMATS[0],
  timeFormat: TIME_FORMATS[0],
  firstDayOfWeek: WEEK_STARTS[0],
};

/** 속성 값은 자유 문자열이라 목록에 없으면 기본값 */
export function oneOf<T extends string>(allowed: readonly [T, ...T[]], value: string | null | undefined): T {
  return allowed.find((a) => a === value) ?? allowed[0];
}

interface Parts {
  y: number;
  mo: number;
  d: number;
  h: number;
  mi: number;
  s: number;
}

const ISO_DATE = /^(\d{4})-(\d{2})-(\d{2})$/;
const ISO_LOCAL = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?$/;

const pad = (n: number, w = 2) => String(n).padStart(w, '0');

export function isValidTimeZone(tz: string | null | undefined): tz is string {
  if (!tz) return false;
  try {
    new Intl.DateTimeFormat('en-US', { timeZone: tz });
    return true;
  } catch {
    return false;
  }
}

export const browserTimeZone = (): string => new Intl.DateTimeFormat().resolvedOptions().timeZone;

// ---------------------------------------------------------------- 시간대

/** 해당 시각의 TZ 벽시계 값을 UTC 밀리초처럼 계산 */
function wallClock(ms: number, tz: string): number {
  const parts = new Intl.DateTimeFormat('en-US', {
    timeZone: tz,
    hourCycle: 'h23',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  }).formatToParts(new Date(ms));
  const get = (type: string) => Number(parts.find((p) => p.type === type)?.value ?? 0);
  return Date.UTC(get('year'), get('month') - 1, get('day'), get('hour'), get('minute'), get('second'));
}

function partsAt(ms: number, tz: string): Parts {
  const w = new Date(wallClock(ms, tz));
  return { y: w.getUTCFullYear(), mo: w.getUTCMonth() + 1, d: w.getUTCDate(), h: w.getUTCHours(), mi: w.getUTCMinutes(), s: w.getUTCSeconds() };
}

function isRealDate({ y, mo, d }: Pick<Parts, 'y' | 'mo' | 'd'>): boolean {
  const date = new Date(Date.UTC(y, mo - 1, d));
  return date.getUTCMonth() === mo - 1 && date.getUTCDate() === d;
}

/** 벽시계 값 (tz) → ISO UTC. 없는 날짜·시각이면 null */
function toUtc(p: Parts, tz: string): string | null {
  if (!isRealDate(p) || p.h > 23 || p.mi > 59 || p.s > 59) return null;
  const guess = Date.UTC(p.y, p.mo - 1, p.d, p.h, p.mi, p.s);
  // TZ 오프셋을 두 번 맞춘다 (서머타임 경계)
  let ms = guess - (wallClock(guess, tz) - guess);
  ms = guess - (wallClock(ms, tz) - ms);
  return new Date(ms).toISOString().replace('.000Z', 'Z');
}

// ---------------------------------------------------------------- 언어별 이름

/** 월 이름 12개 (`MMM`은 short) */
function monthNames(): string[] {
  const f = new Intl.DateTimeFormat(currentLanguage(), { month: 'short', timeZone: 'UTC' });
  return Array.from({ length: 12 }, (_, i) => f.format(new Date(Date.UTC(2026, i, 1))));
}

function dayPeriod(afternoon: boolean): string {
  const parts = new Intl.DateTimeFormat(currentLanguage(), { hour: 'numeric', hour12: true, timeZone: 'UTC' }).formatToParts(
    new Date(Date.UTC(2026, 0, 1, afternoon ? 13 : 1)),
  );
  return parts.find((p) => p.type === 'dayPeriod')?.value ?? (afternoon ? 'PM' : 'AM');
}

/** 달력 제목 (예: December 2026, 2026년 12월) */
export function monthTitle(year: number, month: number): string {
  return new Intl.DateTimeFormat(currentLanguage(), { year: 'numeric', month: 'long', timeZone: 'UTC' }).format(new Date(Date.UTC(year, month - 1, 1)));
}

/** 요일 이름. 첫 요일부터 7개 */
export function weekdayNames(first: DateSettings['firstDayOfWeek']): { short: string; long: string }[] {
  const name = (day: number, weekday: 'short' | 'long') =>
    new Intl.DateTimeFormat(currentLanguage(), { weekday, timeZone: 'UTC' }).format(new Date(Date.UTC(2026, 10, day)));
  // 2026-11-01은 일요일
  const start = first === 'sunday' ? 1 : 2;
  return Array.from({ length: 7 }, (_, i) => ({ short: name(start + i, 'short'), long: name(start + i, 'long') }));
}

// ---------------------------------------------------------------- 표시

const TOKEN = /yyyy|MMM|MM|dd|HH|hh|mm|ss|a/g;

function render(pattern: string, p: Parts): string {
  return pattern.replace(TOKEN, (token) => {
    switch (token) {
      case 'yyyy':
        return pad(p.y, 4);
      case 'MMM':
        return monthNames()[p.mo - 1] ?? pad(p.mo);
      case 'MM':
        return pad(p.mo);
      case 'dd':
        return pad(p.d);
      case 'HH':
        return pad(p.h);
      case 'hh':
        return pad(p.h % 12 || 12);
      case 'mm':
        return pad(p.mi);
      case 'ss':
        return pad(p.s);
      default:
        return dayPeriod(p.h >= 12);
    }
  });
}

export const dateTimePattern = (s: DateSettings) => `${s.dateFormat} ${s.timeFormat}`;

/** ISO UTC → 사용자 TZ, 테넌트 형식. 해석할 수 없으면 원문 */
export function formatDateTime(iso: string | null | undefined, s: DateSettings): string {
  if (!iso) return '';
  const ms = Date.parse(iso);
  return Number.isNaN(ms) ? iso : render(dateTimePattern(s), partsAt(ms, s.timeZone));
}

/** `yyyy-MM-dd` → 테넌트 형식. 해석할 수 없으면 원문 */
export function formatDate(iso: string | null | undefined, s: DateSettings): string {
  if (!iso) return '';
  const p = isoDateParts(iso);
  return p ? render(s.dateFormat, p) : iso;
}

// ---------------------------------------------------------------- 입력 해석

const escape = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

function isoDateParts(text: string): Parts | null {
  const m = ISO_DATE.exec(text.trim());
  if (!m) return null;
  const p = { y: Number(m[1]), mo: Number(m[2]), d: Number(m[3]), h: 0, mi: 0, s: 0 };
  return isRealDate(p) ? p : null;
}

/** 형식대로 읽는다. 초는 형식과 상관없이 생략하거나 넣을 수 있다 */
function read(text: string, pattern: string): Parts | null {
  const names = monthNames();
  const periods = [dayPeriod(false), dayPeriod(true)];
  // 긴 이름부터 (`11월`이 `1월`로 읽히지 않게)
  const alternatives = (list: string[]) => `(${[...list].sort((a, b) => b.length - a.length).map(escape).join('|')})`;
  const order: string[] = [];
  let source = '';
  let last = 0;
  const base = pattern.replace(':ss', '');
  for (const m of base.matchAll(TOKEN)) {
    source += escape(base.slice(last, m.index));
    last = m.index + m[0].length;
    order.push(m[0]);
    if (m[0] === 'MMM') source += alternatives(names);
    else if (m[0] === 'a') source += alternatives([...periods, 'AM', 'PM']);
    else source += `(\\d{${m[0].length}})`;
    if (m[0] === 'mm') {
      order.push('ss');
      source += '(?::(\\d{2}))?';
    }
  }
  const found = new RegExp(`^${source}$`, 'i').exec(text.trim());
  if (!found) return null;
  const raw = (token: string) => (order.includes(token) ? found[order.indexOf(token) + 1] : undefined);
  const num = (token: string) => Number(raw(token) ?? 0);
  const index = (list: string[], value: string | undefined) => list.findIndex((x) => x.toLowerCase() === value?.toLowerCase());
  let h = num('HH');
  if (order.includes('hh')) {
    const h12 = num('hh');
    if (h12 < 1 || h12 > 12) return null;
    const period = raw('a');
    const afternoon = Math.max(index(periods, period), index(['AM', 'PM'], period)) === 1;
    h = (h12 % 12) + (afternoon ? 12 : 0);
  }
  const p = { y: num('yyyy'), mo: order.includes('MMM') ? index(names, raw('MMM')) + 1 : num('MM'), d: num('dd'), h, mi: num('mm'), s: num('ss') };
  return isRealDate(p) ? p : null;
}

/** 테넌트 형식 또는 `yyyy-MM-dd HH:mm[:ss]` (tz) → ISO UTC. 형식이 틀리면 null */
export function parseDateTime(text: string, s: DateSettings): string | null {
  const m = ISO_LOCAL.exec(text.trim());
  if (m) {
    return toUtc({ y: Number(m[1]), mo: Number(m[2]), d: Number(m[3]), h: Number(m[4]), mi: Number(m[5]), s: Number(m[6] ?? 0) }, s.timeZone);
  }
  const p = read(text, dateTimePattern(s));
  return p && toUtc(p, s.timeZone);
}

/** 테넌트 형식 또는 `yyyy-MM-dd` → `yyyy-MM-dd`. 형식이 틀리면 null */
export function parseDate(text: string, s: DateSettings): string | null {
  const p = isoDateParts(text) ?? read(text, s.dateFormat);
  return p && render(DATE_FORMATS[0], p);
}

/** 서버 값(ISO + `Z` 또는 오프셋)인지. 사용자가 `2026-01-01T10:00`처럼 입력 중인 값은 아니다 */
export function isServerDateTime(text: string): boolean {
  return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})$/.test(text.trim());
}

// ---------------------------------------------------------------- 날짜 필드 (입력기·폼·필터 공용)

export type DateKind = 'date' | 'datetime';

/** 딕셔너리 타입 → 날짜 종류. 날짜가 아니면 null */
export function dateKind(type: string | undefined): DateKind | null {
  return type === 'glide_date_time' ? 'datetime' : type === 'glide_date' ? 'date' : null;
}

/** 입력값 → API 값. 이미 서버 값이면 그대로, 해석할 수 없으면 null */
export function toDateValue(kind: DateKind, text: string, s: DateSettings): string | null {
  if (kind === 'date') return parseDate(text, s);
  return isServerDateTime(text) ? text.trim() : parseDateTime(text, s);
}

/** API 값 → 표시 문자열. 입력 중인 값처럼 해석할 수 없으면 원문 */
export function formatDateValue(kind: DateKind, value: string, s: DateSettings): string {
  const canonical = toDateValue(kind, value, s);
  if (canonical === null) return value;
  return kind === 'date' ? formatDate(canonical, s) : formatDateTime(canonical, s);
}

/** 지금 시각의 사용자 TZ 날짜 `yyyy-MM-dd` */
export const today = (s: DateSettings): string => render(DATE_FORMATS[0], partsAt(Date.now(), s.timeZone));

/** 값의 날짜 부분 `yyyy-MM-dd` (사용자 TZ). 값이 없거나 해석할 수 없으면 null */
export function datePart(kind: DateKind, value: string, s: DateSettings): string | null {
  const canonical = toDateValue(kind, value, s);
  return canonical === null || kind === 'date' ? canonical : render(DATE_FORMATS[0], partsAt(Date.parse(canonical), s.timeZone));
}

/** 달력에서 고른 날짜를 값에 반영한다. 날짜시간은 원래 시각(없으면 0시)을 유지한다 */
export function withDatePart(kind: DateKind, value: string, date: string, s: DateSettings): string {
  if (kind === 'date') return date;
  const canonical = toDateValue(kind, value, s);
  const time = canonical === null ? '00:00:00' : render('HH:mm:ss', partsAt(Date.parse(canonical), s.timeZone));
  return parseDateTime(`${date} ${time}`, s) ?? value;
}

/** 예전 화면이 저장한 조건 값(`yyyy-MM-dd HH:mm:ss`, UTC) → ISO UTC. 다른 값은 그대로. 새 조건은 ISO로 넣는다 (P-03 §7) */
export function queryToIso(value: string): string {
  const m = /^(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2}(?::\d{2})?)$/.exec(value.trim());
  return m ? `${m[1]}T${m[2]}Z` : value;
}

/** 조건 값 표시 (필터 breadcrumb). 동적 값처럼 해석할 수 없으면 그대로 */
export function formatQueryValue(kind: DateKind, value: string, s: DateSettings): string {
  return formatDateValue(kind, kind === 'datetime' ? queryToIso(value) : value, s);
}
