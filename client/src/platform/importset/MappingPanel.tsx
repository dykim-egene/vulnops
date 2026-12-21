import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { Link } from 'react-router';
import { readSample, type Sample } from '../../api/importSet';
import { createRecord, deleteRecord, queryValues, rawValue, updateRecord, type RecordValues } from '../../api/table';
import { fetchFormBundle, type FieldInfo } from '../../api/ui';
import { t } from '../../shared/i18n';
import { appPaths } from '../../shared/url';
import type { LiveFormExtensionProps } from '../admin/formExtensions';
import { errorText } from './importText';
import styles from './importset.module.css';

const MAP = 'sys_transform_map';
const ENTRY = 'sys_transform_entry';
const MAP_FIELDS = ['sys_id', 'name', 'target_table', 'order'];
const ENTRY_FIELDS = ['sys_id', 'target_field', 'value_from', 'source_column', 'match_key', 'order'];
/** 파일에서 값을 넣을 수 없는 타입 (서버 저장 검사와 같은 기준, P-14 §7.3) */
const NOT_MAPPABLE = new Set(['password', 'password2', 'journal', 'journal_input', 'journal_list', 'formula']);

export interface MappableField {
  element: string;
  label: string;
}

/** 매핑할 수 있는 대상 필드: 시스템·읽기 전용·비밀 필드 제외, 이름순 */
export function mappableFields(fields: Record<string, FieldInfo>): MappableField[] {
  return Object.entries(fields)
    .filter(([name, f]) => !name.startsWith('sys_') && !f.read_only && !NOT_MAPPABLE.has(f.type))
    .map(([element, f]) => ({ element, label: f.label }))
    .sort((a, b) => a.label.localeCompare(b.label));
}

const normalize = (s: string) => s.toLowerCase().replace(/[^a-z0-9]/g, '');

/** 이름이 같은 컬럼 (대소문자·`_`·공백 무시). 필드 이름이나 표시 이름과 비교한다 */
export function suggestColumn(field: MappableField, columns: readonly string[]): string | null {
  const names = [normalize(field.element), normalize(field.label)];
  return columns.find((c) => names.includes(normalize(c))) ?? null;
}

interface Draft {
  column: string;
  matchKey: boolean;
}

/**
 * 가져오기 정의·변환 맵 폼의 매핑 편집 (P-14 §10). 예시 파일의 컬럼과 대상 필드를 표에서 연결하고, 이름이 같은 것은 연결을 제안한다.
 * 예시 파일은 저장하지 않는다. 컬럼이 아닌 값(고정 값·스크립트)과 세부 옵션은 매핑 레코드의 폼에서 고친다.
 */
export function MappingPanel({ table, sysId, record }: LiveFormExtensionProps) {
  const id = useId();
  const onMap = table === MAP;
  const source = onMap ? String(rawValue(record.source) ?? '') : sysId;
  const maps = useQuery({
    queryKey: ['table', MAP, `source=${source}^ORDERBYorder`, MAP_FIELDS],
    queryFn: () => queryValues(MAP, { query: `source=${source}^ORDERBYorder`, fields: MAP_FIELDS, limit: 100 }),
    enabled: source !== '',
  });
  const [picked, setPicked] = useState<string | null>(null);
  const [sample, setSample] = useState<Sample | null>(null);
  const read = useMutation({ mutationFn: (file: File) => readSample(source, file), onSuccess: setSample });

  const list = maps.data?.rows ?? [];
  const mapId = onMap ? sysId : (picked ?? (list[0] ? String(list[0].sys_id) : null));
  const map = list.find((m) => m.sys_id === mapId);

  return (
    <section className={styles.panel} aria-labelledby={`${id}-title`}>
      <h2 id={`${id}-title`}>{t('import.mapping.title')}</h2>
      <p className={styles.muted}>{t('import.mapping.help')}</p>
      <div className={styles.toolbar}>
        <label htmlFor={`${id}-sample`}>{t('import.mapping.sample')}</label>
        <input
          id={`${id}-sample`}
          type="file"
          accept=".csv,.txt,.xml,.nessus,.json"
          disabled={source === '' || read.isPending}
          onChange={(e) => {
            const f = e.target.files?.[0];
            if (f) read.mutate(f);
          }}
        />
        {sample && <span role="status">{t('import.mapping.sampleRead', { columns: sample.columns.length, rows: sample.total_rows })}</span>}
      </div>
      {read.isError && (
        <p role="alert" className={styles.bad}>
          {errorText(read.error)}
        </p>
      )}
      {sample && sample.errors.length > 0 && (
        <p className={styles.bad}>{sample.errors.map((e) => t('import.mapping.sampleError', { n: e.row_number, message: e.message })).join(' ')}</p>
      )}
      {!onMap && list.length === 0 && maps.data && <p>{t('import.mapping.noMaps')}</p>}
      {!onMap && list.length > 1 && (
        <div className={styles.toolbar}>
          <label htmlFor={`${id}-map`}>{t('import.mapping.map')}</label>
          <select id={`${id}-map`} value={mapId ?? ''} onChange={(e) => setPicked(e.target.value)}>
            {list.map((m) => (
              <option key={String(m.sys_id)} value={String(m.sys_id)}>
                {`${String(m.name)} → ${String(m.target_table)}`}
              </option>
            ))}
          </select>
        </div>
      )}
      {mapId && (
        <MapEntries
          key={mapId}
          mapId={mapId}
          target={onMap ? String(rawValue(record.target_table) ?? '') : String(map?.target_table ?? '')}
          sample={sample}
        />
      )}
    </section>
  );
}

function MapEntries({ mapId, target, sample }: { mapId: string; target: string; sample: Sample | null }) {
  const queryClient = useQueryClient();
  const entryQuery = `map=${mapId}^ORDERBYorder`;
  const fields = useQuery({ queryKey: ['ui', 'form', target, ''], queryFn: () => fetchFormBundle(target, ''), enabled: target !== '' });
  const entries = useQuery({
    queryKey: ['table', ENTRY, entryQuery, ENTRY_FIELDS],
    queryFn: () => queryValues(ENTRY, { query: entryQuery, fields: ENTRY_FIELDS, limit: 500 }),
  });
  const [draft, setDraft] = useState<Record<string, Draft>>({});
  const [saved, setSaved] = useState(false);

  const byField = new Map((entries.data?.rows ?? []).map((e) => [String(e.target_field), e]));
  const targets = fields.data ? mappableFields(fields.data.fields) : [];
  const columns = [...(sample?.columns ?? [])];
  for (const e of byField.values()) {
    const c = e.source_column;
    if (typeof c === 'string' && c !== '' && !columns.includes(c)) columns.push(c);
  }
  const current = (f: MappableField): Draft & { suggested: boolean } => {
    const d = draft[f.element];
    if (d) return { ...d, suggested: false };
    const e = byField.get(f.element);
    if (e) return { column: e.value_from === 'column' ? String(e.source_column ?? '') : '', matchKey: e.match_key === true, suggested: false };
    const s = sample ? suggestColumn(f, sample.columns) : null;
    return { column: s ?? '', matchKey: false, suggested: s !== null };
  };
  const changes = targets.filter((f) => {
    const c = current(f);
    const e = byField.get(f.element);
    if (!e) return c.column !== '';
    if (e.value_from !== 'column') return false;
    return c.column !== String(e.source_column ?? '') || c.matchKey !== (e.match_key === true);
  });

  const save = useMutation({
    mutationFn: async () => {
      let order = Math.max(0, ...(entries.data?.rows ?? []).map((e) => Number(e.order) || 0));
      for (const f of changes) {
        const c = current(f);
        const e = byField.get(f.element);
        if (!e) {
          order += 10;
          const values: RecordValues = { map: mapId, target_field: f.element, value_from: 'column', source_column: c.column, match_key: c.matchKey, order };
          await createRecord(ENTRY, values);
        } else if (c.column === '') {
          await deleteRecord(ENTRY, String(e.sys_id));
        } else {
          await updateRecord(ENTRY, String(e.sys_id), { source_column: c.column, match_key: c.matchKey });
        }
      }
    },
    onSuccess: () => {
      setDraft({});
      setSaved(true);
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: ['table', ENTRY] }),
  });
  const edit = (f: MappableField, patch: Partial<Draft>) => {
    setSaved(false);
    save.reset();
    const c = current(f);
    setDraft((d) => ({ ...d, [f.element]: { column: c.column, matchKey: c.matchKey, ...patch } }));
  };

  if (fields.isError || entries.isError)
    return (
      <p role="alert" className={styles.bad}>
        {errorText(fields.error ?? entries.error)}
      </p>
    );
  if (!fields.data || !entries.data) return <p className={styles.muted}>{t('page.loading')}</p>;

  return (
    <div>
      {columns.length === 0 && <p className={styles.muted}>{t('import.mapping.needSample')}</p>}
      <div className={styles.scroll}>
        <table className={styles.table}>
          <thead>
            <tr>
              <th scope="col">{t('import.mapping.field')}</th>
              <th scope="col">{t('import.mapping.column')}</th>
              <th scope="col">{t('import.mapping.matchKey')}</th>
              <th scope="col">{t('import.mapping.example')}</th>
              <th scope="col">
                <span className="visually-hidden">{t('import.mapping.detail')}</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {targets.map((f) => {
              const c = current(f);
              const e = byField.get(f.element);
              const other = e && e.value_from !== 'column';
              return (
                <tr key={f.element} className={c.suggested ? styles.suggested : undefined}>
                  <td>
                    {f.label} <span className={styles.muted}>{f.element}</span>
                  </td>
                  <td>
                    {other ? (
                      <span>{t(e.value_from === 'script' ? 'import.mapping.fromScript' : 'import.mapping.fromConstant')}</span>
                    ) : (
                      <select aria-label={t('import.mapping.columnFor', { field: f.label })} value={c.column} onChange={(ev) => edit(f, { column: ev.target.value })}>
                        <option value="">{t('import.mapping.none')}</option>
                        {columns.map((col) => (
                          <option key={col} value={col}>
                            {col}
                          </option>
                        ))}
                      </select>
                    )}
                    {c.suggested && <span className={styles.muted}> {t('import.mapping.suggested')}</span>}
                  </td>
                  <td>
                    <input
                      type="checkbox"
                      aria-label={t('import.mapping.matchKeyFor', { field: f.label })}
                      checked={c.matchKey}
                      disabled={other === true || c.column === ''}
                      onChange={(ev) => edit(f, { matchKey: ev.target.checked })}
                    />
                  </td>
                  <td className={styles.cell}>{c.column && sample?.rows[0]?.[c.column]}</td>
                  <td>{e && <Link to={appPaths.record(ENTRY, String(e.sys_id))}>{t('import.mapping.detail')}</Link>}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      {save.isError && (
        <p role="alert" className={styles.bad}>
          {errorText(save.error)}
        </p>
      )}
      <div className={styles.toolbar}>
        <button type="button" disabled={changes.length === 0 || save.isPending} onClick={() => save.mutate()}>
          {t('import.mapping.save', { n: changes.length })}
        </button>
        {saved && <span role="status">{t('import.mapping.saved')}</span>}
      </div>
    </div>
  );
}
