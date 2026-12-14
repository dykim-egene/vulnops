import { useQuery } from '@tanstack/react-query';
import { fetchRecordHistory, taskKeys, type HistoryEntry } from '../../api/workflow';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { runStateLabel } from './labels';
import styles from './progress.module.css';

const entryKind = (e: HistoryEntry): string =>
  e.type === 'stage' ? t('workflow.work.entry.stage') : e.type === 'task' ? t('workflow.work.entry.task') : t('workflow.work.entry.cancelled');

/** 업무 폼의 진행 기록 탭 (P-13 §12): 실행마다 들어간 단계와 끝낸 작업. 스텝의 입력·출력은 보이지 않는다 (§13) */
export function RunHistoryTab({ table, sysId }: { table: string; sysId: string }) {
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const data = useQuery({ queryKey: taskKeys.history(table, sysId), queryFn: () => fetchRecordHistory(table, sysId) });
  if (data.isPending) return <p className={styles.muted}>{t('page.loading')}</p>;
  if (data.isError) return <p role="alert">{t('admin.loadFailed')}</p>;
  if (data.data.length === 0) return <p className={styles.muted}>{t('workflow.work.noRuns')}</p>;
  return (
    <div>
      {data.data.map((run) => (
        <section key={run.run} className={styles.run}>
          <h3>
            {run.name ?? run.run} · {runStateLabel(run.status)} · {formatDateTime(run.started_on, dates)}
          </h3>
          {run.entries.length === 0 ? (
            <p className={styles.muted}>{t('workflow.work.noEntries')}</p>
          ) : (
            <table className={styles.table}>
              <thead>
                <tr>
                  <th>{t('workflow.work.col.when')}</th>
                  <th>{t('workflow.work.col.kind')}</th>
                  <th>{t('workflow.work.col.name')}</th>
                  <th>{t('workflow.work.col.outcome')}</th>
                  <th>{t('workflow.work.col.by')}</th>
                </tr>
              </thead>
              <tbody>
                {run.entries.map((e, i) => (
                  <tr key={`${e.on}:${i}`}>
                    <td>{formatDateTime(e.on, dates)}</td>
                    <td>{entryKind(e)}</td>
                    <td>{e.label}</td>
                    <td>{e.outcome ?? ''}</td>
                    <td>{e.by ?? ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </section>
      ))}
    </div>
  );
}
