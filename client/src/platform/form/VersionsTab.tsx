import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { fetchTimeZone } from '../../api/navigation';
import { ApiError } from '../../api/http';
import { fetchVersionDiff, fetchVersions, restoreVersion } from '../../api/updateSet';
import { formatDateTime } from '../../shared/datetime';
import { t } from '../../shared/i18n';
import styles from './form.module.css';

const text = (v: unknown): string => (v === null || v === undefined ? '∅' : typeof v === 'string' ? v : JSON.stringify(v));

/**
 * 버전 탭: 메타데이터 레코드의 저장 버전 목록, 선택 버전 ↔ 현재 diff, [복원] (P-08 §6.4, P-07 §6). 복원은 일반 저장과 같은
 * 쓰기 경로라 현재 Update Set에 캡처된다.
 */
export function VersionsTab({ table, sysId, onRestored }: { table: string; sysId: string; onRestored: () => void }) {
  const timeZone = useQuery({ queryKey: ['ui', 'timeZone'], queryFn: fetchTimeZone, staleTime: Infinity }).data ?? 'UTC';
  const versions = useQuery({ queryKey: ['versions', table, sysId], queryFn: () => fetchVersions(table, sysId) });
  const [selected, setSelected] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const diff = useQuery({
    queryKey: ['versions', table, sysId, 'diff', selected],
    queryFn: () => fetchVersionDiff(table, sysId, selected ?? ''),
    enabled: selected !== null,
  });

  async function restore(versionId: string) {
    if (!window.confirm(t('versions.restoreConfirm'))) return;
    setBusy(true);
    setError(null);
    try {
      await restoreVersion(table, sysId, versionId);
      onRestored();
    } catch (e) {
      setError(e instanceof ApiError ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  }

  if (versions.isError) return <p role="alert">{t('versions.loadFailed')}</p>;
  if (!versions.data) return <p className={styles.muted}>{t('page.loading')}</p>;
  if (versions.data.length === 0) return <p className={styles.muted}>{t('versions.empty')}</p>;

  return (
    <>
      {error && <p role="alert">{error}</p>}
      <ol className={styles.timeline}>
        {versions.data.map((v, i) => (
          <li key={v.sysId}>
            <div className={styles.timelineHead}>
              <strong>{v.createdBy}</strong>
              <span>{formatDateTime(v.createdOn, timeZone)}</span>
              <span className={styles.muted}>{v.action}</span>
              {i === 0 && <span className={styles.muted}>{t('versions.latest')}</span>}
              <button type="button" aria-pressed={selected === v.sysId} onClick={() => setSelected(selected === v.sysId ? null : v.sysId)}>
                {t('versions.compare')}
              </button>
              <button type="button" disabled={busy} onClick={() => void restore(v.sysId)}>
                {t('versions.restore')}
              </button>
            </div>
            {selected === v.sysId && (
              <div>
                {diff.isError && <p role="alert">{t('versions.loadFailed')}</p>}
                {diff.data && diff.data.changes.length === 0 && <p className={styles.muted}>{t('versions.same')}</p>}
                {diff.data && diff.data.changes.length > 0 && (
                  <table>
                    <caption className={styles.muted}>{t('versions.diffCaption')}</caption>
                    <thead>
                      <tr>
                        <th scope="col">{t('admin.diff.field')}</th>
                        <th scope="col">{t('versions.thisVersion')}</th>
                        <th scope="col">{t('versions.current')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {diff.data.changes.map((c) => (
                        <tr key={c.field}>
                          <th scope="row">{c.field}</th>
                          <td>
                            <pre>{text(c.from)}</pre>
                          </td>
                          <td>
                            <pre>{text(c.to)}</pre>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                )}
              </div>
            )}
          </li>
        ))}
      </ol>
    </>
  );
}
