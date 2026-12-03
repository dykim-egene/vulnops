import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { ApiError } from '../../api/http';
import { queryValues, rawValue, type RecordValues } from '../../api/table';
import { completeUpdateSet, exportUpdateSet } from '../../api/updateSet';
import { t } from '../../shared/i18n';
import styles from './admin.module.css';
import { downloadText, safeFileName } from './download';
import type { FormExtensionProps } from './formExtensions';
import { JsonDiff } from './JsonDiff';
import { asObject } from './jsonDiff';

const ENTRY_FIELDS = ['sys_id', 'name', 'table_name', 'target_sys_id', 'action', 'payload', 'sys_updated_by', 'sys_updated_on', 'sys_created_on'];

/** Update Set 상세: [완료]·[Export], 엔트리별 payload diff (이전 버전 ↔ 엔트리) (P-08 §9.2) */
export function UpdateSetPanel({ sysId, record, onChanged }: FormExtensionProps) {
  const state = String(rawValue(record.state) ?? '');
  const name = String(rawValue(record.name) ?? 'updateset');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ error: boolean; text: string } | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const entries = useQuery({
    queryKey: ['table', 'sys_update_entry', `update_set=${sysId}^ORDERBYsequence`, ENTRY_FIELDS],
    queryFn: () => queryValues('sys_update_entry', { query: `update_set=${sysId}^ORDERBYsequence`, fields: ENTRY_FIELDS, limit: 500 }),
  });

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setMessage(null);
    try {
      await action();
    } catch (e) {
      setMessage({ error: true, text: e instanceof ApiError ? e.message : String(e) });
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className={styles.panel} aria-labelledby="us-panel">
      <h2 id="us-panel">{t('admin.updateSet.title')}</h2>
      <div className={styles.toolbar}>
        {state === 'in_progress' && (
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              if (!window.confirm(t('admin.updateSet.completeConfirm'))) return;
              void run(async () => {
                await completeUpdateSet(sysId);
                onChanged();
              });
            }}
          >
            {t('admin.updateSet.complete')}
          </button>
        )}
        {state === 'complete' && (
          <button
            type="button"
            disabled={busy}
            onClick={() =>
              void run(async () => {
                downloadText(`updateset-${safeFileName(name)}.json`, await exportUpdateSet(sysId));
              })
            }
          >
            {t('admin.updateSet.export')}
          </button>
        )}
      </div>
      {message && (
        <p role={message.error ? 'alert' : 'status'} className={message.error ? styles.error : undefined}>
          {message.text}
        </p>
      )}
      {entries.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {entries.data && entries.data.rows.length === 0 && <p className={styles.muted}>{t('admin.updateSet.noEntries')}</p>}
      {entries.data && entries.data.rows.length > 0 && (
        <table className={styles.table}>
          <thead>
            <tr>
              <th scope="col">{t('admin.updateSet.entryTable')}</th>
              <th scope="col">{t('admin.updateSet.entryName')}</th>
              <th scope="col">{t('admin.updateSet.entryAction')}</th>
              <th scope="col">{t('admin.updateSet.entryBy')}</th>
              <th scope="col" />
            </tr>
          </thead>
          <tbody>
            {entries.data.rows.map((e) => {
              const id = String(e.sys_id);
              return (
                <EntryRow key={id} entry={e} setId={sysId} open={open === id} onToggle={() => setOpen(open === id ? null : id)} />
              );
            })}
          </tbody>
        </table>
      )}
    </section>
  );
}

function EntryRow({ entry, setId, open, onToggle }: { entry: RecordValues; setId: string; open: boolean; onToggle: () => void }) {
  const target = String(entry.target_sys_id ?? '');
  const table = String(entry.table_name ?? '');
  const since = String(entry.sys_created_on ?? '');
  // 이전 버전: 이 세트가 처음 기록하기 **전**에 다른 출처가 만든 마지막 버전 (없으면 새 레코드).
  // 시점 제한이 없으면 이 세트 뒤에 다른 세트가 바꾼 상태가 "이전"으로 보인다
  const query =
    `table_name=${table}^target_sys_id=${target}^source!=${setId}^ORsourceISEMPTY` +
    (since ? `^sys_created_on<${since}` : '') +
    '^ORDERBYDESCsys_created_on';
  const previous = useQuery({
    queryKey: ['table', 'sys_update_version', query, ['payload'], 1],
    queryFn: () => queryValues('sys_update_version', { query, fields: ['payload'], limit: 1 }),
    enabled: open,
  });
  return (
    <>
      <tr>
        <td>{String(entry.table_name ?? '')}</td>
        <td>{String(entry.name ?? '')}</td>
        <td>{String(entry.action ?? '')}</td>
        <td>{String(entry.sys_updated_by ?? '')}</td>
        <td>
          <button type="button" aria-expanded={open} onClick={onToggle}>
            {open ? t('admin.updateSet.hideDiff') : t('admin.updateSet.showDiff')}
          </button>
        </td>
      </tr>
      {open && (
        <tr>
          <td colSpan={5}>
            {previous.isError && <p role="alert">{t('admin.loadFailed')}</p>}
            {previous.data && (
              <JsonDiff
                before={asObject(previous.data.rows[0]?.payload)}
                after={entry.action === 'DELETE' ? null : asObject(entry.payload)}
              />
            )}
          </td>
        </tr>
      )}
    </>
  );
}
