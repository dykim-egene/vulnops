import { createRecord, deleteRecord, queryValues, updateRecord, type RecordValues } from '../../api/table';
import { serializeQuery, type Condition } from '../query/encodedQuery';

/** 번역할 필드 값 (P-19 §3). `translated_field`는 원문별, 그 밖의 번역 필드는 레코드별로 저장한다 */
export interface TranslationTarget {
  /** 폼의 테이블 */
  table: string;
  /** 필드를 정의한 테이블 (상속받은 필드면 부모) */
  owner: string;
  field: string;
  /** 딕셔너리 타입 */
  type: string;
  sysId: string;
  original: string;
}

export interface Translation {
  sysId: string;
  text: string;
  modCount: number;
}

/** 같은 원문을 쓰는 다른 레코드에도 적용되는 타입 */
export const isShared = (target: Pick<TranslationTarget, 'type'>) => target.type === 'translated_field';

const eq = (field: string, value: string): Condition => ({ field, operator: '=', value, or: false });

function source(t: TranslationTarget) {
  if (isShared(t)) {
    return {
      table: 'sys_translated',
      textField: 'label',
      key: { name: t.owner, element: t.field, value: t.original } satisfies RecordValues,
      // 서버는 자식 테이블의 번역을 부모보다 먼저 쓰므로 있으면 그것을 고친다
      where: [{ field: 'name', operator: 'IN' as const, value: [...new Set([t.table, t.owner])].join(','), or: false }, eq('element', t.field), eq('value', t.original)],
    };
  }
  const key = { tablename: t.owner, fieldname: t.field, documentkey: t.sysId } satisfies RecordValues;
  return { table: 'sys_translated_text', textField: 'value', key, where: Object.entries(key).map(([f, v]) => eq(f, v)) };
}

/** 언어 → 저장된 번역 */
export async function loadTranslations(target: TranslationTarget): Promise<Map<string, Translation>> {
  const s = source(target);
  const { rows } = await queryValues(s.table, {
    query: serializeQuery({ groups: [s.where], orderBy: [] }),
    fields: ['sys_id', 'language', s.textField, 'sys_mod_count', ...(isShared(target) ? ['name'] : [])],
    limit: 1000,
  });
  const out = new Map<string, Translation>();
  // 폼 테이블의 번역이 부모 테이블의 번역을 덮도록 뒤에 둔다
  for (const r of [...rows].sort((a, b) => Number(a.name === target.table) - Number(b.name === target.table))) {
    out.set(String(r.language), { sysId: String(r.sys_id), text: String(r[s.textField] ?? ''), modCount: Number(r.sys_mod_count) });
  }
  return out;
}

/** 바뀐 언어만 저장한다. 빈 값은 번역 레코드를 지운다 */
export async function saveTranslations(target: TranslationTarget, saved: Map<string, Translation>, changes: Record<string, string>): Promise<void> {
  const s = source(target);
  for (const [language, text] of Object.entries(changes)) {
    const before = saved.get(language);
    if (text === (before?.text ?? '')) continue;
    if (text.trim() === '') {
      if (before) await deleteRecord(s.table, before.sysId);
    } else if (before) {
      await updateRecord(s.table, before.sysId, { [s.textField]: text }, before.modCount);
    } else {
      await createRecord(s.table, { ...s.key, language, [s.textField]: text });
    }
  }
}
