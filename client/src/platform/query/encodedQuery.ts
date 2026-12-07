import { t } from '../../shared/i18n';

/**
 * Encoded Query 파서·직렬화 (P-03 §6 문법, 서버 `EncodedQueryParser`와 같은 규칙).
 * 리스트 필터 빌더·breadcrumb·조건 위젯이 함께 쓴다 (P-08 §11, P-09 §7.4).
 *
 * - 조건 구분 `^`, OR `^OR`(바로 앞 조건과 OR), 새 묶음 `^NQ`
 * - 조건 `{field}{operator}{value}`, 정렬 `ORDERBY{field}` / `ORDERBYDESC{field}`
 * - 값 안의 `^`는 `^^`
 */

export const OPERATORS = [
  '=',
  '!=',
  '<',
  '<=',
  '>',
  '>=',
  'IN',
  'NOT IN',
  'STARTSWITH',
  'ENDSWITH',
  'LIKE',
  'NOT LIKE',
  'ISEMPTY',
  'ISNOTEMPTY',
  'BETWEEN',
  'SAMEAS',
  'NSAMEAS',
  'ANYTHING',
] as const;

export type Operator = (typeof OPERATORS)[number];

const UNARY: ReadonlySet<Operator> = new Set<Operator>(['ISEMPTY', 'ISNOTEMPTY', 'ANYTHING']);
const BY_LENGTH: readonly Operator[] = [...OPERATORS].sort((a, b) => b.length - a.length);
const FIELD = /^[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*){0,3}/;

export interface Condition {
  field: string;
  operator: Operator;
  value: string;
  /** true면 바로 앞 조건과 OR (`^OR`) */
  or: boolean;
}

export interface OrderBy {
  field: string;
  desc: boolean;
}

export interface ParsedQuery {
  /** `^NQ`로 나뉜 묶음. 묶음 안은 AND(또는 `or`) */
  groups: Condition[][];
  orderBy: OrderBy[];
}

export class QuerySyntaxError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'QuerySyntaxError';
  }
}

export const isUnary = (op: Operator): boolean => UNARY.has(op);

/** `^`로 나누되 `^^`는 값 안의 `^` */
function split(query: string): string[] {
  const out: string[] = [];
  let current = '';
  for (let i = 0; i < query.length; i++) {
    const c = query[i];
    if (c === '^') {
      if (query[i + 1] === '^') {
        current += '^';
        i++;
        continue;
      }
      out.push(current);
      current = '';
      continue;
    }
    current += c;
  }
  out.push(current);
  return out;
}

function parseCondition(token: string, or: boolean): Condition {
  const match = FIELD.exec(token);
  if (!match) throw new QuerySyntaxError(t('query.notCondition', { token }));
  const field = match[0];
  const rest = token.slice(field.length);
  const operator = BY_LENGTH.find((op) => rest.startsWith(op));
  if (!operator) throw new QuerySyntaxError(t('query.badOperator', { token }));
  const value = rest.slice(operator.length);
  if (isUnary(operator) && value !== '') throw new QuerySyntaxError(t('query.noValueAllowed', { operator, token }));
  return { field, operator, value, or };
}

export function parseQuery(query: string | null | undefined): ParsedQuery {
  const result: ParsedQuery = { groups: [], orderBy: [] };
  if (!query) return result;
  let group: Condition[] = [];
  for (const raw of split(query)) {
    let token = raw;
    if (token === '') continue;
    if (token.startsWith('NQ')) {
      if (group.length > 0) result.groups.push(group);
      group = [];
      token = token.slice(2);
      if (token === '') continue;
    }
    if (token.startsWith('ORDERBYDESC')) {
      result.orderBy.push({ field: token.slice('ORDERBYDESC'.length), desc: true });
      continue;
    }
    if (token.startsWith('ORDERBY')) {
      result.orderBy.push({ field: token.slice('ORDERBY'.length), desc: false });
      continue;
    }
    let or = false;
    if (token.startsWith('OR')) {
      if (group.length === 0) throw new QuerySyntaxError(t('query.orWithoutCondition'));
      or = true;
      token = token.slice(2);
    }
    group.push(parseCondition(token, or));
  }
  if (group.length > 0) result.groups.push(group);
  return result;
}

/** 파싱 실패 시 null (URL을 사람이 고친 경우 등) */
export function tryParseQuery(query: string | null | undefined): ParsedQuery | null {
  try {
    return parseQuery(query);
  } catch {
    return null;
  }
}

const escapeValue = (value: string) => value.replaceAll('^', '^^');

export function serializeCondition(c: Condition): string {
  return `${c.field}${c.operator}${isUnary(c.operator) ? '' : escapeValue(c.value)}`;
}

export function serializeQuery(q: ParsedQuery): string {
  const parts: string[] = [];
  q.groups
    .filter((g) => g.length > 0)
    .forEach((group, gi) => {
      group.forEach((c, ci) => {
        const body = serializeCondition(c);
        if (ci === 0) parts.push(gi === 0 ? body : `NQ${body}`);
        else parts.push(c.or ? `OR${body}` : body);
      });
    });
  for (const o of q.orderBy) parts.push(`${o.desc ? 'ORDERBYDESC' : 'ORDERBY'}${o.field}`);
  return parts.join('^');
}

/** 필드를 아직 고르지 않은 조건(빌더에서 막 추가한 행 등)을 뺀다 — 직렬화 전에 사용 */
export function completeConditions(q: ParsedQuery): ParsedQuery {
  const done = (c: Condition) => FIELD.exec(c.field)?.[0] === c.field;
  return { groups: q.groups.map((g) => g.filter(done)).filter((g) => g.length > 0), orderBy: q.orderBy };
}

/** 조건만 (정렬 제외) 순서대로 */
export function conditionsOf(q: ParsedQuery): Condition[] {
  return q.groups.flat();
}

/** breadcrumb: 앞에서 `count`개 조건만 남긴다 (정렬 유지) */
export function truncateConditions(q: ParsedQuery, count: number): ParsedQuery {
  const groups: Condition[][] = [];
  let left = count;
  for (const g of q.groups) {
    if (left <= 0) break;
    const kept = g.slice(0, left);
    left -= kept.length;
    groups.push(kept);
  }
  return { groups, orderBy: q.orderBy };
}

/** 단일 정렬로 바꾼다 (리스트 머리글 클릭, P-09 §7.4) */
export function withOrder(q: ParsedQuery, order: OrderBy | null): ParsedQuery {
  return { groups: q.groups, orderBy: order ? [order] : [] };
}

/** `a=1^b=2` 같은 `=` 조건만 초기값으로 (P-08 §6.1 새 레코드 `query`) */
export function equalsValues(query: string | null | undefined): Record<string, string> {
  const parsed = tryParseQuery(query);
  const out: Record<string, string> = {};
  if (!parsed || parsed.groups.length !== 1) return out;
  for (const c of parsed.groups[0] ?? []) {
    if (c.operator === '=' && !c.or && !c.field.includes('.')) out[c.field] = c.value;
  }
  return out;
}

/** `ORDERBY…` 문자열 → 정렬 목록 */
export function parseOrder(order: string | null | undefined): OrderBy[] {
  return tryParseQuery(order)?.orderBy ?? [];
}
