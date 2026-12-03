/** 최상위 키 단위 JSON 비교 (Update Set 엔트리 payload ↔ 이전 버전, P-08 §9.2). 값은 문자열로만 표시한다. */
export type DiffKind = 'added' | 'removed' | 'changed';

export interface DiffRow {
  key: string;
  kind: DiffKind;
  before: string | null;
  after: string | null;
}

const text = (v: unknown): string => (typeof v === 'string' ? v : JSON.stringify(v, null, 2));

export function diffJson(before: Record<string, unknown> | null, after: Record<string, unknown> | null): DiffRow[] {
  const a = before ?? {};
  const b = after ?? {};
  const keys = [...new Set([...Object.keys(a), ...Object.keys(b)])].sort();
  const rows: DiffRow[] = [];
  for (const key of keys) {
    const inA = Object.hasOwn(a, key);
    const inB = Object.hasOwn(b, key);
    if (inA && !inB) rows.push({ key, kind: 'removed', before: text(a[key]), after: null });
    else if (!inA && inB) rows.push({ key, kind: 'added', before: null, after: text(b[key]) });
    else if (text(a[key]) !== text(b[key])) rows.push({ key, kind: 'changed', before: text(a[key]), after: text(b[key]) });
  }
  return rows;
}

/** payload 컬럼 값 (json 필드는 객체 또는 JSON 문자열로 온다) */
export function asObject(v: unknown): Record<string, unknown> | null {
  if (v && typeof v === 'object' && !Array.isArray(v)) return v as Record<string, unknown>;
  if (typeof v === 'string' && v.trim().startsWith('{')) {
    try {
      const parsed: unknown = JSON.parse(v);
      return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? (parsed as Record<string, unknown>) : null;
    } catch {
      return null;
    }
  }
  return null;
}
