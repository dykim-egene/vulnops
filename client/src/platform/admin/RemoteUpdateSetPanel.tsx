import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { ApiError } from '../../api/http';
import { queryValues, rawValue } from '../../api/table';
import {
  backoutRemote,
  commitRemote,
  previewRemote,
  resolveProblem,
  type PreviewProblem,
  type Resolution,
} from '../../api/updateSet';
import { t } from '../../shared/i18n';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

const PROBLEM_FIELDS = ['sys_id', 'type', 'code', 'description', 'allowed_resolutions', 'resolution'];

/** 저장된 문제 (Table API) → API 형식 */
function toProblem(v: Record<string, unknown>): PreviewProblem {
  const allowed = String(v.allowed_resolutions ?? '');
  const resolution = v.resolution === 'accept' || v.resolution === 'skip' ? v.resolution : null;
  return {
    sysId: String(v.sys_id),
    type: String(v.type ?? ''),
    code: String(v.code ?? ''),
    description: String(v.description ?? ''),
    table: null,
    targetSysId: null,
    allowedResolutions: allowed ? (allowed.split(',').filter((x) => x === 'accept' || x === 'skip') as Resolution[]) : [],
    resolution,
  };
}

/** 해결할 수 없거나(유형과 무관, 서버 COMMIT_BLOCKED와 같은 기준) 아직 고르지 않은 문제가 있으면 Commit 불가 (P-07 §4) */
export function blocksCommit(p: PreviewProblem): boolean {
  return p.allowedResolutions.length === 0 || p.resolution === null;
}

/** 원격 Update Set: [Preview] → 문제 해결 선택 → [Commit] → [Back out] (P-08 §9.2) */
export function RemoteUpdateSetPanel({ sysId, record, onChanged }: FormExtensionProps) {
  const state = String(rawValue(record.state) ?? '');
  const queryClient = useQueryClient();
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ error: boolean; text: string } | null>(null);
  const problemQuery = `remote_update_set=${sysId}^ORDERBYtype`;
  const problemsKey = ['table', 'sys_update_preview_problem', problemQuery, PROBLEM_FIELDS];
  const problems = useQuery({
    queryKey: problemsKey,
    queryFn: async () => (await queryValues('sys_update_preview_problem', { query: problemQuery, fields: PROBLEM_FIELDS, limit: 500 })).rows.map(toProblem),
    enabled: state === 'previewed',
  });
  const list = problems.data ?? [];
  const blocked = list.some(blocksCommit);

  async function run(confirmKey: Parameters<typeof t>[0] | null, action: () => Promise<unknown>, done: Parameters<typeof t>[0]) {
    if (confirmKey && !window.confirm(t(confirmKey))) return;
    setBusy(true);
    setMessage(null);
    try {
      await action();
      setMessage({ error: false, text: t(done) });
      await queryClient.invalidateQueries({ queryKey: problemsKey });
      onChanged();
    } catch (e) {
      setMessage({ error: true, text: e instanceof ApiError ? e.message : String(e) });
    } finally {
      setBusy(false);
    }
  }

  async function choose(problem: PreviewProblem, resolution: Resolution) {
    setBusy(true);
    setMessage(null);
    try {
      await resolveProblem(sysId, problem.sysId, resolution);
      await problems.refetch();
    } catch (e) {
      setMessage({ error: true, text: e instanceof ApiError ? e.message : String(e) });
    } finally {
      setBusy(false);
    }
  }

  return (
    <section className={styles.panel} aria-labelledby="remote-panel">
      <h2 id="remote-panel">{t('admin.remote.title')}</h2>
      <div className={styles.toolbar}>
        {(state === 'loaded' || state === 'previewed') && (
          <button type="button" disabled={busy} onClick={() => void run('admin.remote.previewConfirm', () => previewRemote(sysId), 'admin.remote.previewed')}>
            {t('admin.remote.preview')}
          </button>
        )}
        {state === 'previewed' && (
          <button
            type="button"
            disabled={busy || blocked || !problems.data}
            onClick={() => void run('admin.remote.commitConfirm', () => commitRemote(sysId), 'admin.remote.committed')}
          >
            {t('admin.remote.commit')}
          </button>
        )}
        {state === 'committed' && (
          <button type="button" disabled={busy} onClick={() => void run('admin.remote.backoutConfirm', () => backoutRemote(sysId), 'admin.remote.backedOut')}>
            {t('admin.remote.backout')}
          </button>
        )}
        {state === 'previewed' && blocked && <span className={styles.muted}>{t('admin.remote.blocked')}</span>}
      </div>
      {message && (
        <p role={message.error ? 'alert' : 'status'} className={message.error ? styles.error : undefined}>
          {message.text}
        </p>
      )}
      {state === 'previewed' && problems.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {state === 'previewed' && problems.data && list.length === 0 && <p className={styles.muted}>{t('admin.remote.noProblems')}</p>}
      {state === 'previewed' && list.length > 0 && (
        <table className={styles.table}>
          <thead>
            <tr>
              <th scope="col">{t('admin.remote.type')}</th>
              <th scope="col">{t('admin.remote.code')}</th>
              <th scope="col">{t('admin.remote.description')}</th>
              <th scope="col">{t('admin.remote.resolution')}</th>
            </tr>
          </thead>
          <tbody>
            {list.map((p) => (
              <tr key={p.sysId}>
                <td>{p.type}</td>
                <td>{p.code}</td>
                <td>{p.description}</td>
                <td>
                  {p.allowedResolutions.length === 0 ? (
                    <span className={styles.muted}>{t('admin.remote.unresolvable')}</span>
                  ) : (
                    <select
                      aria-label={t('admin.remote.resolutionFor', { code: p.code })}
                      value={p.resolution ?? ''}
                      disabled={busy}
                      onChange={(e) => void choose(p, e.target.value as Resolution)}
                    >
                      <option value="" disabled>
                        {t('admin.remote.choose')}
                      </option>
                      {p.allowedResolutions.map((r) => (
                        <option key={r} value={r}>
                          {t(r === 'accept' ? 'admin.remote.accept' : 'admin.remote.skip')}
                        </option>
                      ))}
                    </select>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
