import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { ApiError } from '../../api/http';
import { TASK_FILTERS, claimTask, fetchTasks, taskKeys, type TaskFilter } from '../../api/workflow';
import { useDateSettings } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t, type MessageKey } from '../../shared/i18n';
import { appPaths } from '../../shared/url';
import styles from './progress.module.css';

const FILTER_LABELS: Record<TaskFilter, MessageKey> = {
  mine: 'workflow.work.filter.mine',
  group: 'workflow.work.filter.group',
  done: 'workflow.work.filter.done',
};

const isFilter = (v: string | null): v is TaskFilter => TASK_FILTERS.includes(v as TaskFilter);

/**
 * `/app/tasks` — 내 작업 (P-13 §12): 나에게 할당된 작업 / 내 그룹의 작업 / 내가 처리한 작업, 대기 건수. 결과 처리는 업무 폼에서 한다 (결과마다
 * 필수 필드·의견이 다르다). 결재는 결재함(P-23).
 */
export function TasksPage() {
  const title = usePage(t('workflow.work.myTasks'));
  const [params, setParams] = useSearchParams();
  const filter: TaskFilter = isFilter(params.get('filter')) ? (params.get('filter') as TaskFilter) : 'mine';
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const list = useQuery({ queryKey: taskKeys.list(filter), queryFn: () => fetchTasks(filter) });
  const client = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const claim = useMutation({
    mutationFn: (id: string) => claimTask(id),
    onSuccess: () => setError(null),
    onError: (e) => setError(e instanceof ApiError ? e.message : String(e)),
    onSettled: () => client.invalidateQueries({ queryKey: taskKeys.all }),
  });
  const counts = list.data?.counts;
  const countOf = (f: TaskFilter) => (f === 'mine' ? counts?.mine : f === 'group' ? counts?.group : undefined) ?? 0;

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <div role="tablist" className={styles.tabs} aria-label={title}>
        {TASK_FILTERS.map((f) => (
          <button
            key={f}
            type="button"
            role="tab"
            aria-selected={f === filter}
            className={f === filter ? styles.tabActive : styles.tab}
            onClick={() => {
              setError(null);
              setParams(f === 'mine' ? {} : { filter: f });
            }}
          >
            {t(FILTER_LABELS[f])}
            {countOf(f) > 0 && (
              <span className={styles.badge} aria-label={t('workflow.work.waiting', { n: countOf(f) })}>
                {countOf(f)}
              </span>
            )}
          </button>
        ))}
      </div>
      <div role="tabpanel">
        {error && <p role="alert">{error}</p>}
        {list.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
        {list.isError && <p role="alert">{t('admin.loadFailed')}</p>}
        {list.data && list.data.tasks.length === 0 && <p className={styles.muted}>{t('workflow.work.empty')}</p>}
        {list.data && list.data.tasks.length > 0 && (
          <table className={styles.table}>
            <thead>
              <tr>
                <th>{t('workflow.work.col.task')}</th>
                <th>{t('workflow.work.col.record')}</th>
                <th>{t('workflow.work.col.workflow')}</th>
                <th>{t('workflow.work.col.assignee')}</th>
                <th>{filter === 'done' ? t('workflow.work.col.completed') : t('workflow.work.col.created')}</th>
                <th>{t('workflow.work.col.due')}</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {list.data.tasks.map((task) => (
                <tr key={task.sys_id}>
                  <td>{task.label}</td>
                  <td>
                    {task.table_name && task.document ? (
                      <Link to={appPaths.record(task.table_name, task.document)}>{task.display || task.document}</Link>
                    ) : (
                      ''
                    )}
                  </td>
                  <td>{task.workflow_name ?? ''}</td>
                  <td>{task.assigned_to_name ?? task.assignment_group_name ?? ''}</td>
                  <td>{formatDateTime(filter === 'done' ? (task.completed_on ?? null) : task.created, dates)}</td>
                  <td>
                    {formatDateTime(task.due_on ?? null, dates)}
                    {task.overdue && <span className={styles.badge}> {t('workflow.work.overdue')}</span>}
                  </td>
                  <td>
                    {task.can_claim && (
                      <button type="button" disabled={claim.isPending} onClick={() => claim.mutate(task.sys_id)}>
                        {t('workflow.work.claim')}
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </section>
  );
}
