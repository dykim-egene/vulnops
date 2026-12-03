/**
 * 날짜·시간 표시 변환. 서버는 ISO-8601 UTC로 저장하고, 화면에서만 사용자 TZ로 바꾼다 (CLAUDE.md §6, P-08 §6.3).
 * 입력·표시 형식: `YYYY-MM-DD HH:mm:ss` (사용자 TZ), 날짜만은 `YYYY-MM-DD` (TZ 변환 없음).
 */

const DATE_TIME = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?$/;
const DATE = /^(\d{4})-(\d{2})-(\d{2})$/;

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

/** ISO UTC → `YYYY-MM-DD HH:mm:ss` (tz). 해석할 수 없으면 원문 */
export function formatDateTime(iso: string | null | undefined, tz: string): string {
  if (!iso) return '';
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return iso;
  const w = new Date(wallClock(ms, tz));
  return `${w.getUTCFullYear()}-${pad(w.getUTCMonth() + 1)}-${pad(w.getUTCDate())} ${pad(w.getUTCHours())}:${pad(
    w.getUTCMinutes(),
  )}:${pad(w.getUTCSeconds())}`;
}

/** `YYYY-MM-DD HH:mm[:ss]` (tz) → ISO UTC. 형식이 틀리면 null */
export function parseDateTime(text: string, tz: string): string | null {
  const m = DATE_TIME.exec(text.trim());
  if (!m) return null;
  const [, y, mo, d, h, mi, s] = m.map(Number) as [number, number, number, number, number, number, number];
  const guess = Date.UTC(y, mo - 1, d, h, mi, Number.isNaN(s) ? 0 : s);
  const check = new Date(guess);
  if (check.getUTCMonth() !== mo - 1 || check.getUTCDate() !== d || h > 23 || mi > 59 || (!Number.isNaN(s) && s > 59)) return null;
  // TZ 오프셋을 두 번 맞춘다 (서머타임 경계)
  let ms = guess - (wallClock(guess, tz) - guess);
  ms = guess - (wallClock(ms, tz) - ms);
  return new Date(ms).toISOString().replace('.000Z', 'Z');
}

export function isValidDate(text: string): boolean {
  const m = DATE.exec(text.trim());
  if (!m) return false;
  const [y, mo, d] = [Number(m[1]), Number(m[2]), Number(m[3])];
  const date = new Date(Date.UTC(y, mo - 1, d));
  return date.getUTCMonth() === mo - 1 && date.getUTCDate() === d;
}

/** 서버 값(ISO + `Z` 또는 오프셋)인지. 사용자가 `2026-01-01T10:00`처럼 입력 중인 값은 아니다 */
export function isServerDateTime(text: string): boolean {
  return /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})$/.test(text.trim());
}

/** Encoded Query 날짜시간 값(`YYYY-MM-DD HH:mm:ss`, UTC) → 사용자 TZ 표시. 해석할 수 없으면 그대로 */
export function queryDateTimeToLocal(value: string, tz: string): string {
  const m = /^(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2}(?::\d{2})?)$/.exec(value.trim());
  return m ? formatDateTime(`${m[1]}T${m[2]}Z`, tz) : value;
}

/** 사용자 TZ 입력 → Encoded Query 날짜시간 값(`YYYY-MM-DD HH:mm:ss`, UTC). 형식이 틀리면 null */
export function localDateTimeToQuery(text: string, tz: string): string | null {
  const iso = parseDateTime(text, tz);
  return iso ? iso.replace('T', ' ').replace('Z', '') : null;
}
