import { displayText, type DisplayPair } from '../../api/table';
import type { FilterField, ListColumn } from '../../api/ui';
import { dateKind, DEFAULT_DATE_SETTINGS, formatDateValue, formatQueryValue, type DateSettings } from '../../shared/format/datetime';
import { t, type MessageKey } from '../../shared/i18n';
import { conditionsOf, isUnary, parseOrder, type Condition, type OrderBy, type ParsedQuery } from '../query/encodedQuery';

/** 고정 조건(관련 목록)을 모든 묶음에 AND로 붙인다 (`^NQ` 묶음마다 따로 걸리므로) */
export function withFixed(user: ParsedQuery, fixed: ParsedQuery | null): ParsedQuery {
  const fixedConditions = fixed ? conditionsOf(fixed).map((c, i) => ({ ...c, or: i === 0 ? false : c.or })) : [];
  if (fixedConditions.length === 0) return user;
  const groups = user.groups.length > 0 ? user.groups.map((g) => [...fixedConditions, ...g.map((c, i) => (i === 0 ? { ...c, or: false } : c))]) : [fixedConditions];
  return { groups, orderBy: user.orderBy };
}

/** 정렬: URL `ORDERBY…` → 번들 default_order (P-09 §7.2) */
export function effectiveOrder(user: ParsedQuery, defaultOrder: string): OrderBy[] {
  return user.orderBy.length > 0 ? user.orderBy : parseOrder(defaultOrder);
}

/** breadcrumb 한 항목 문구 */
export function conditionLabel(c: Condition, fields: FilterField[], dates: DateSettings = DEFAULT_DATE_SETTINGS): string {
  const meta = fields.find((f) => f.field === c.field);
  const label = meta?.label ?? c.field;
  const op = t(`op.${c.operator}` as MessageKey);
  if (isUnary(c.operator)) return `${label} ${op}`;
  const kind = dateKind(meta?.type);
  const choice = meta?.choices?.find((x) => x.value === c.value)?.label;
  const value =
    meta?.type === 'boolean'
      ? t(c.value === 'true' ? 'common.true' : 'common.false')
      : kind
        ? c.value
            .split('@')
            .map((v) => formatQueryValue(kind, v, dates))
            .join(' ~ ')
        : (choice ?? c.value);
  return `${c.or ? `${t('filter.or')} ` : ''}${label} ${op} ${value}`;
}

/** 셀 표시 문자열 */
export function cellText(column: ListColumn, pair: DisplayPair | undefined, dates: DateSettings): string {
  if (!pair) return '';
  if (column.type === 'boolean' && typeof pair.value === 'boolean') return t(pair.value ? 'common.true' : 'common.false');
  const kind = dateKind(column.type);
  if (kind && typeof pair.value === 'string') return formatDateValue(kind, pair.value, dates);
  return displayText(pair);
}

export const PAGE_SIZES = [20, 50, 100] as const;
