import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { fetchImportRows, importKeys, type ImportRow, type MapResult, type RowState } from '../../api/importSet';
import { t } from '../../shared/i18n';
import { appPaths } from '../../shared/url';
import { actionLabel, errorText, rowStateLabel } from './importText';
import styles from './importset.module.css';

const PAGE = 50;
const FILTERS: readonly (RowState | '')[] = ['', 'error', 'skipped', 'done', 'pending'];

/** 행 값의 컬럼: 처음 나온 순서대로 */
export function columnsOf(rows: readonly { data: Record<string, string> | null }[]): string[] {
  const out: string[] = [];
  for (const r of rows) for (const k of Object.keys(r.data ?? {})) if (!out.includes(k)) out.push(k);
  return out;
}

/** 맵마다 한 일. 만들거나 고친 레코드는 링크로 */
/** @param links false면 링크를 만들지 않는다 (미리 실행: 레코드가 롤백됐다) */
export function MapResults({ maps, links = true }: { maps: readonly MapResult[]; links?: boolean }) {
  return (
    <ul className={styles.changes}>
      {maps.map((m) => (
        <li key={m.map}>
          {m.name}: {links && m.sys_id && m.action !== 'skipped' ? <Link to={appPaths.record(m.table, m.sys_id)}>{actionLabel(m.action)}</Link> : actionLabel(m.action)}
          {m.reason && <span className={styles.muted}> ({m.reason})</span>}
          {m.changes && Object.keys(m.changes).length > 0 && (
            <ul>
              {Object.entries(m.changes).map(([field, c]) => (
                <li key={field}>{t('import.change', { field, old: c.old ?? '—', new: c.new ?? '—' })}</li>
              ))}
            </ul>
          )}
        </li>
      ))}
    </ul>
  );
}

/** 상태별 행과 원본 값, 맵별 결과 (P-14 §10) */
export function RowsView({ setId, version }: { setId: string; version?: string }) {
  const [state, setState] = useState<RowState | ''>('');
  const [offset, setOffset] = useState(0);
  const rows = useQuery({
    queryKey: [...importKeys.rows(setId, state, offset), version ?? ''],
    queryFn: () => fetchImportRows(setId, state, PAGE, offset),
    placeholderData: keepPreviousData,
  });
  const list: ImportRow[] = rows.data?.rows ?? [];
  const columns = columnsOf(list);
  const total = rows.data?.total ?? 0;

  return (
    <div>
      <div className={styles.tabs} role="group" aria-label={t('import.rows.filter')}>
        {FILTERS.map((f) => (
          <button
            key={f || 'all'}
            type="button"
            aria-pressed={state === f}
            onClick={() => {
              setState(f);
              setOffset(0);
            }}
          >
            {f ? rowStateLabel(f) : t('import.rows.all')}
          </button>
        ))}
      </div>
      {rows.isError && (
        <p role="alert" className={styles.bad}>
          {errorText(rows.error)}
        </p>
      )}
      {rows.data && list.length === 0 && <p className={styles.muted}>{t('import.rows.none')}</p>}
      {list.length > 0 && (
        <div className={styles.scroll}>
          <table className={styles.table}>
            <thead>
              <tr>
                <th scope="col">{t('import.rows.row')}</th>
                <th scope="col">{t('import.rows.state')}</th>
                {columns.map((c) => (
                  <th key={c} scope="col">
                    {c}
                  </th>
                ))}
                <th scope="col">{t('import.rows.result')}</th>
              </tr>
            </thead>
            <tbody>
              {list.map((r) => (
                <tr key={r.sequence}>
                  <td>{r.row_number}</td>
                  <td className={r.state === 'error' ? styles.bad : undefined}>{rowStateLabel(r.state)}</td>
                  {columns.map((c) => (
                    <td key={c} className={styles.cell}>
                      {r.data?.[c] ?? ''}
                    </td>
                  ))}
                  <td>
                    {r.error && <p className={styles.bad}>{r.error}</p>}
                    {r.results && <MapResults maps={r.results} />}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {total > PAGE && (
        <div className={styles.toolbar}>
          <button type="button" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))}>
            {t('import.rows.previous')}
          </button>
          <span>{t('import.rows.range', { from: offset + 1, to: Math.min(offset + PAGE, total), total })}</span>
          <button type="button" disabled={offset + PAGE >= total} onClick={() => setOffset(offset + PAGE)}>
            {t('import.rows.next')}
          </button>
        </div>
      )}
    </div>
  );
}
