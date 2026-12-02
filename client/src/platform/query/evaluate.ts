import type { FieldValue } from '../../api/table';
import type { FieldInfo } from '../../api/ui';
import type { Condition, ParsedQuery } from './encodedQuery';

/**
 * Encoded Query 클라이언트 평가기 (P-08 §7 UI Policy 조건). 서버 `RecordMatcher`와 같은 의미:
 * 묶음(`^NQ`)은 OR, 묶음 안은 AND, `^OR`은 바로 앞 조건과 OR. `=`·`IN`은 정확히 같은 값, 패턴 연산자는 대소문자 무시,
 * 빈 값과의 크기 비교는 거짓. 정렬(`ORDERBY`)은 무시한다. dot-walk는 서버가 저장 시 막는다.
 */

/** UI Policy 조건에서 허용하는 유일한 동적 값 (현재 사용자 sys_id로 치환) */
export const USER_ID_TOKEN = 'javascript:gs.getUserID()';

export interface EvalContext {
  values: Record<string, FieldValue>;
  fields: Record<string, FieldInfo>;
  /** 현재 사용자 sys_id (`javascript:gs.getUserID()`) */
  userId: string;
}

const NUMERIC_TYPES = new Set(['integer', 'long', 'decimal']);
const DATE_TYPES = new Set(['glide_date_time', 'glide_date']);

const isEmpty = (v: FieldValue | undefined): boolean => v === null || v === undefined || v === '';

/** 날짜시간을 비교 가능한 `YYYY-MM-DD HH:mm:ss` 꼴로 (ISO `T`/`Z`/밀리초 제거) */
function normalizeDate(text: string): string {
  return text.trim().replace('T', ' ').replace(/(\.\d+)?Z$/, '');
}

function text(v: FieldValue | undefined): string {
  if (v === null || v === undefined) return '';
  if (typeof v === 'object') return JSON.stringify(v);
  return String(v);
}

/** 정렬 비교. 숫자 필드는 수로, 날짜는 정규화한 문자열로, 그 밖은 문자열로 */
function cmp(type: string | undefined, a: string, b: string): number {
  if (type && NUMERIC_TYPES.has(type)) {
    const x = Number(a);
    const y = Number(b);
    if (Number.isNaN(x) || Number.isNaN(y)) return Number.NaN;
    return x - y;
  }
  if (type && DATE_TYPES.has(type)) {
    const x = normalizeDate(a);
    const y = normalizeDate(b);
    return x < y ? -1 : x > y ? 1 : 0;
  }
  return a < b ? -1 : a > b ? 1 : 0;
}

function same(type: string | undefined, a: string, b: string): boolean {
  if (type === 'boolean') return a.toLowerCase() === b.toLowerCase();
  if ((type && NUMERIC_TYPES.has(type)) || (type && DATE_TYPES.has(type))) return cmp(type, a, b) === 0;
  return a === b;
}

function resolveValue(raw: string, ctx: EvalContext): string {
  return raw.trim() === USER_ID_TOKEN ? ctx.userId : raw;
}

export function evaluateCondition(c: Condition, ctx: EvalContext): boolean {
  const type = ctx.fields[c.field]?.type;
  const actual = ctx.values[c.field];
  const a = text(actual);
  const raw = resolveValue(c.value, ctx);
  const lower = raw.toLowerCase();
  switch (c.operator) {
    case '=':
      return raw === '' ? isEmpty(actual) : !isEmpty(actual) && same(type, a, raw);
    case '!=':
      return raw === '' ? !isEmpty(actual) : isEmpty(actual) || !same(type, a, raw);
    case '<':
      return !isEmpty(actual) && raw !== '' && cmp(type, a, raw) < 0;
    case '<=':
      return !isEmpty(actual) && raw !== '' && cmp(type, a, raw) <= 0;
    case '>':
      return !isEmpty(actual) && raw !== '' && cmp(type, a, raw) > 0;
    case '>=':
      return !isEmpty(actual) && raw !== '' && cmp(type, a, raw) >= 0;
    case 'IN':
      return !isEmpty(actual) && raw.split(',').some((item) => same(type, a, resolveValue(item.trim(), ctx)));
    case 'NOT IN':
      return isEmpty(actual) || !raw.split(',').some((item) => same(type, a, resolveValue(item.trim(), ctx)));
    case 'STARTSWITH':
      return !isEmpty(actual) && a.toLowerCase().startsWith(lower);
    case 'ENDSWITH':
      return !isEmpty(actual) && a.toLowerCase().endsWith(lower);
    case 'LIKE':
      return !isEmpty(actual) && a.toLowerCase().includes(lower);
    case 'NOT LIKE':
      return isEmpty(actual) || !a.toLowerCase().includes(lower);
    case 'ISEMPTY':
      return isEmpty(actual);
    case 'ISNOTEMPTY':
      return !isEmpty(actual);
    case 'BETWEEN': {
      const at = raw.indexOf('@');
      if (at < 0 || isEmpty(actual)) return false;
      return cmp(type, a, raw.slice(0, at)) >= 0 && cmp(type, a, raw.slice(at + 1)) <= 0;
    }
    case 'SAMEAS': {
      const other = ctx.values[c.value];
      return !isEmpty(actual) && !isEmpty(other) && same(type, a, text(other));
    }
    case 'NSAMEAS': {
      const other = ctx.values[c.value];
      if (isEmpty(actual)) return !isEmpty(other);
      return isEmpty(other) || !same(type, a, text(other));
    }
    case 'ANYTHING':
      return true;
  }
}

/** 쿼리 전체. 빈 쿼리는 참 */
export function evaluateQuery(q: ParsedQuery, ctx: EvalContext): boolean {
  if (q.groups.length === 0) return true;
  return q.groups.some((group) => {
    // `or=true`인 조건은 바로 앞 조건과 OR → 연속된 OR 묶음(clause)마다 하나라도 참이어야 한다
    const clauses: Condition[][] = [];
    for (const c of group) {
      const last = clauses[clauses.length - 1];
      if (c.or && last) last.push(c);
      else clauses.push([c]);
    }
    return clauses.every((clause) => clause.some((c) => evaluateCondition(c, ctx)));
  });
}
