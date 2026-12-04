import type { DisplayRecord, FieldValue, RecordValues } from '../../api/table';
import type { FieldInfo, FormBundle, FormLayout } from '../../api/ui';
import { isServerDateTime, isValidDate, parseDateTime } from '../../shared/datetime';
import { t } from '../../shared/i18n';
import { equalsValues } from '../query/encodedQuery';

/** 폼 값 상태: 원래 값 + 표시값 */
export interface FormValues {
  values: Record<string, FieldValue>;
  displays: Record<string, string>;
}

const INTEGER = /^-?\d+$/;
const DECIMAL = /^-?\d+(\.\d+)?$/;
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

/** 레이아웃에 실제로 나오는 필드 (번들 `fields`에 있는 것만) */
export function layoutFields(layout: FormLayout, fields: Record<string, FieldInfo>): string[] {
  const out: string[] = [];
  for (const s of layout.sections) {
    for (const el of s.elements) {
      if ('field' in el && fields[el.field]) out.push(el.field);
    }
  }
  return out;
}

/** 기존 레코드 (`display_value=all`) → 폼 값 */
export function fromRecord(record: DisplayRecord): FormValues {
  const values: Record<string, FieldValue> = {};
  const displays: Record<string, string> = {};
  for (const [k, pair] of Object.entries(record)) {
    values[k] = pair.value;
    if (pair.display_value !== null && pair.display_value !== undefined) displays[k] = pair.display_value;
  }
  return { values, displays };
}

function defaultFor(info: FieldInfo, raw: string): FieldValue {
  if (info.type === 'boolean') return raw === 'true';
  return raw;
}

/** 새 레코드: 정적 기본값 + URL `query`의 `=` 조건 (P-08 §6.1) */
export function newRecordValues(bundle: FormBundle, query: string | null): FormValues {
  const values: Record<string, FieldValue> = {};
  for (const [name, info] of Object.entries(bundle.fields)) {
    if (info.default_value !== null && !info.auto_number) values[name] = defaultFor(info, info.default_value);
  }
  for (const [name, raw] of Object.entries(equalsValues(query))) {
    const info = bundle.fields[name];
    if (info) values[name] = defaultFor(info, raw);
  }
  return { values, displays: {} };
}

/** 사용자가 쓸 수 있는 필드 (P-08 §7 우선 규칙 4: 쓸 수 없는 필드는 클라이언트 필수 검사 제외) */
export const isWritable = (info: FieldInfo) => info.can_write && !info.read_only;

const isEmpty = (v: FieldValue) => v === null || v === undefined || (typeof v === 'string' && v.trim() === '');

/**
 * 저장 전 클라이언트 검사 (UX). 필드 → 메시지. 서버가 다시 검증한다 (P-08 §6.2).
 * 필수 여부는 UI Policy·Client Script를 반영한 상태(`mandatory`)를 따른다 (없으면 딕셔너리).
 */
export function validate(
  bundle: FormBundle,
  names: string[],
  values: Record<string, FieldValue>,
  timeZone: string,
  mandatory: Record<string, { mandatory: boolean }> = {},
): Record<string, string> {
  const errors: Record<string, string> = {};
  for (const name of names) {
    const info = bundle.fields[name];
    if (!info || !isWritable(info)) continue;
    const v = values[name] ?? null;
    if (isEmpty(v)) {
      if ((mandatory[name]?.mandatory ?? info.mandatory) && !info.auto_number && info.type !== 'boolean' && info.type !== 'password' && info.type !== 'password2') {
        errors[name] = t('form.error.mandatory');
      }
      continue;
    }
    const text = typeof v === 'string' ? v.trim() : String(v);
    switch (info.type) {
      case 'integer':
      case 'long':
        if (typeof v !== 'number' && !INTEGER.test(text)) errors[name] = t('form.error.integer');
        break;
      case 'decimal':
        if (typeof v !== 'number' && !DECIMAL.test(text)) errors[name] = t('form.error.decimal');
        break;
      case 'glide_date_time':
        if (!isServerDateTime(text) && parseDateTime(text, timeZone) === null) errors[name] = t('form.error.date');
        break;
      case 'glide_date':
        if (!isValidDate(text)) errors[name] = t('form.error.date');
        break;
      case 'url':
        if (!/^https?:\/\/[^\s]+$/i.test(text)) errors[name] = t('form.error.url');
        break;
      case 'email':
        if (!EMAIL.test(text)) errors[name] = t('form.error.email');
        break;
      case 'json':
        if (typeof v === 'string') {
          try {
            JSON.parse(v);
          } catch {
            errors[name] = t('form.error.json');
          }
        }
        break;
    }
    if (!errors[name] && info.max_length && typeof v === 'string' && v.length > info.max_length) {
      errors[name] = t('form.error.maxLength', { max: info.max_length });
    }
  }
  return errors;
}

const same = (a: FieldValue | undefined, b: FieldValue | undefined) => JSON.stringify(a ?? null) === JSON.stringify(b ?? null);

/** 입력값 → API 값 */
function toApi(info: FieldInfo | undefined, v: FieldValue, timeZone: string): FieldValue {
  if (isEmpty(v)) return null;
  if (!info || typeof v !== 'string') return v;
  const text = v.trim();
  switch (info.type) {
    case 'integer':
    case 'long':
      return Number(text);
    case 'glide_date_time':
      return isServerDateTime(text) ? text : parseDateTime(text, timeZone);
    case 'json':
      return JSON.parse(text) as FieldValue;
    default:
      return v;
  }
}

/** 바뀐 필드만 (PATCH). 새 레코드면 값이 있는 필드 전부 */
export function changedValues(
  bundle: FormBundle,
  initial: Record<string, FieldValue>,
  values: Record<string, FieldValue>,
  timeZone: string,
  isNew: boolean,
): RecordValues {
  const out: RecordValues = {};
  for (const [name, v] of Object.entries(values)) {
    const info = bundle.fields[name];
    if (!info || !isWritable(info)) continue;
    if (isNew ? isEmpty(v) : same(v, initial[name])) continue;
    out[name] = toApi(info, v, timeZone);
  }
  return out;
}

export function isDirty(initial: Record<string, FieldValue>, values: Record<string, FieldValue>): boolean {
  return Object.keys(values).some((k) => !same(values[k], initial[k]));
}
