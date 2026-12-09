import { useMutation, useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { ApiError } from '../../api/http';
import { runScheduledJob } from '../../api/job';
import { displayText, queryRecords, rawValue, type DisplayPair } from '../../api/table';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { appPaths, isSysId } from '../../shared/url';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

const RECENT = 10;

/** 예약 작업: 다음 실행 시각, 지금 실행, 최근 실행 기록 (P-12 §A.8). 다음 실행 시각은 정의가 아니라 작업 큐에 있다. */
export function ScheduledJobPanel({ sysId, record }: FormExtensionProps) {
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const time = (pair: DisplayPair | undefined) => formatDateTime(String(rawValue(pair) ?? ''), dates);
  const open = useQuery({
    queryKey: ['scheduled-job', sysId, 'next'],
    queryFn: () =>
      queryRecords('sys_job', { query: `group_key=schedule:${sysId}^stateINready,running`, fields: ['state', 'run_at'], limit: 1 }),
    staleTime: 0,
  });
  const runs = useQuery({
    queryKey: ['scheduled-job', sysId, 'runs'],
    queryFn: () =>
      queryRecords('sysauto_run', {
        query: `scheduled_job=${sysId}^ORDERBYDESCstarted_at`,
        fields: ['sys_id', 'state', 'started_at', 'finished_at', 'error'],
        limit: RECENT,
      }),
    staleTime: 0,
  });
  const refresh = () => {
    void open.refetch();
    void runs.refetch();
  };
  const run = useMutation({ mutationFn: () => runScheduledJob(sysId), onSuccess: refresh });
  const next = open.data?.rows[0];

  return (
    <section className={styles.panel} aria-labelledby="schedule-panel">
      <h2 id="schedule-panel">{t('admin.schedule.title')}</h2>
      {open.data && (
        <p>
          {!next
            ? t('admin.schedule.noNext')
            : rawValue(next.state) === 'running'
              ? t('admin.schedule.running')
              : t('admin.schedule.next', { time: time(next.run_at) })}
        </p>
      )}
      <div className={styles.toolbar}>
        <button
          type="button"
          disabled={run.isPending}
          onClick={() => {
            if (window.confirm(t('admin.schedule.runNowConfirm', { user: displayText(record.run_as) }))) run.mutate();
          }}
        >
          {t('admin.schedule.runNow')}
        </button>
        <button type="button" onClick={refresh}>
          {t('admin.schedule.refresh')}
        </button>
      </div>
      {run.isSuccess && <p role="status">{t('admin.schedule.requested')}</p>}
      {run.error && (
        <p role="alert" className={styles.error}>
          {run.error instanceof ApiError ? run.error.message : String(run.error)}
        </p>
      )}
      {(open.isError || runs.isError) && <p role="alert">{t('admin.loadFailed')}</p>}
      <h3>{t('admin.schedule.recent')}</h3>
      {runs.data?.rows.length === 0 && <p className={styles.muted}>{t('admin.schedule.noRuns')}</p>}
      {runs.data && runs.data.rows.length > 0 && (
        <table>
          <thead>
            <tr>
              <th>{t('admin.schedule.started')}</th>
              <th>{t('admin.schedule.finished')}</th>
              <th>{t('admin.schedule.state')}</th>
              <th>{t('admin.schedule.error')}</th>
            </tr>
          </thead>
          <tbody>
            {runs.data.rows.map((r) => {
              const id = String(rawValue(r.sys_id) ?? '');
              return (
                <tr key={id}>
                  <td>{isSysId(id) ? <Link to={appPaths.record('sysauto_run', id)}>{time(r.started_at)}</Link> : time(r.started_at)}</td>
                  <td>{time(r.finished_at)}</td>
                  <td>{displayText(r.state)}</td>
                  <td>{displayText(r.error)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
    </section>
  );
}
