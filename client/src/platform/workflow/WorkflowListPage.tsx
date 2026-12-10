import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { ApiError } from '../../api/http';
import { createRecord, updateRecord } from '../../api/table';
import { copyWorkflow, fetchWorkflows, workflowKeys, type WorkflowSummary } from '../../api/workflow';
import { useCurrentUser } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { t } from '../../shared/i18n';
import { statusLabel, triggerLabel } from './labels';
import styles from './workflow.module.css';

const errorText = (e: unknown): string => (e instanceof ApiError ? e.message : String(e));

/** `/app/workflows` — 워크플로우 목록 (P-13 §12): 상태·버전·진행 중·오류 건수, 새로 만들기·복사·중지 */
export function WorkflowListPage() {
  const title = usePage(t('workflow.list.title'));
  const me = useCurrentUser();
  const isAdmin = me.data?.roles.includes('admin') ?? false;
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const list = useQuery({
    queryKey: workflowKeys.list,
    queryFn: fetchWorkflows,
  });
  const [creating, setCreating] = useState(false);
  const [name, setName] = useState('');
  const [table, setTable] = useState('');
  const [copying, setCopying] = useState<WorkflowSummary | null>(null);
  const [copyName, setCopyName] = useState('');
  const refresh = () => queryClient.invalidateQueries({ queryKey: workflowKeys.all });

  const create = useMutation({
    mutationFn: () => createRecord('sys_workflow', table.trim() ? { name: name.trim(), table_name: table.trim() } : { name: name.trim() }),
    onSuccess: (r) => navigate(`/app/workflow-designer/${String(r.sys_id)}`),
  });
  const copy = useMutation({
    mutationFn: (w: WorkflowSummary) => copyWorkflow(w.sys_id, copyName.trim()),
    onSuccess: (id) => navigate(`/app/workflow-designer/${id}`),
  });
  const toggle = useMutation({
    mutationFn: (w: WorkflowSummary) =>
      updateRecord('sys_workflow', w.sys_id, {
        active: w.status !== 'published',
      }),
    onSettled: refresh,
  });

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <div className={styles.toolbar}>
        <button type="button" className={styles.primary} onClick={() => setCreating((v) => !v)}>
          {t('workflow.list.new')}
        </button>
      </div>
      {creating && (
        <form
          className={styles.inlineForm}
          onSubmit={(e) => {
            e.preventDefault();
            create.mutate();
          }}
        >
          <label>
            {t('workflow.field.name')}
            <input value={name} onChange={(e) => setName(e.target.value)} required />
          </label>
          <label>
            {t('workflow.field.table')}
            <input value={table} onChange={(e) => setTable(e.target.value)} placeholder="incident" />
          </label>
          <button type="submit" className={styles.primary} disabled={!name.trim() || create.isPending}>
            {t('workflow.list.create')}
          </button>
          <button type="button" onClick={() => setCreating(false)}>
            {t('common.cancel')}
          </button>
          {create.isError && <p role="alert">{errorText(create.error)}</p>}
        </form>
      )}
      {copying && (
        <form
          className={styles.inlineForm}
          onSubmit={(e) => {
            e.preventDefault();
            copy.mutate(copying);
          }}
        >
          <label>
            {t('workflow.list.copyName', { name: copying.name })}
            <input value={copyName} onChange={(e) => setCopyName(e.target.value)} required />
          </label>
          <button type="submit" className={styles.primary} disabled={!copyName.trim() || copy.isPending}>
            {t('workflow.list.copy')}
          </button>
          <button type="button" onClick={() => setCopying(null)}>
            {t('common.cancel')}
          </button>
          {copy.isError && <p role="alert">{errorText(copy.error)}</p>}
        </form>
      )}
      {toggle.isError && <p role="alert">{errorText(toggle.error)}</p>}
      {list.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
      {list.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {list.data?.length === 0 && <p className={styles.muted}>{t('workflow.list.empty')}</p>}
      {list.data && list.data.length > 0 && (
        <table className={styles.table}>
          <thead>
            <tr>
              <th>{t('workflow.field.name')}</th>
              <th>{t('workflow.field.table')}</th>
              <th>{t('workflow.field.trigger')}</th>
              <th>{t('workflow.field.status')}</th>
              <th>{t('workflow.field.version')}</th>
              <th>{t('workflow.list.running')}</th>
              <th>{t('workflow.list.errors')}</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {list.data.map((w) => (
              <tr key={w.sys_id}>
                <td>
                  <Link to={`/app/workflow-designer/${w.sys_id}`}>{w.name}</Link>
                  {w.description && <div className={styles.muted}>{w.description}</div>}
                </td>
                <td>{w.table_name ?? ''}</td>
                <td>{w.trigger ? triggerLabel(w.trigger) : ''}</td>
                <td>
                  <span className={styles.badge}>{statusLabel(w.status)}</span>
                  {w.has_draft && w.status !== 'draft' && <span className={styles.muted}> {t('workflow.list.draftPending')}</span>}
                </td>
                <td>{w.version ? `v${w.version}` : ''}</td>
                <td>
                  {w.running > 0 ? (
                    <Link to={`/app/sys_workflow_run/list?query=${encodeURIComponent(`workflow=${w.sys_id}^statusINrunning,waiting`)}`}>
                      {w.running}
                    </Link>
                  ) : (
                    0
                  )}
                </td>
                <td className={w.errors > 0 ? styles.error : undefined}>
                  {w.errors > 0 ? (
                    <Link to={`/app/sys_workflow_run/list?query=${encodeURIComponent(`workflow=${w.sys_id}^status=error`)}`}>{w.errors}</Link>
                  ) : (
                    0
                  )}
                </td>
                <td>
                  <div className={styles.row}>
                    <Link to={`/app/sys_workflow/${w.sys_id}`}>{t('workflow.list.settings')}</Link>
                    <button
                      type="button"
                      onClick={() => {
                        setCopying(w);
                        setCopyName(`${w.name} copy`);
                      }}
                    >
                      {t('workflow.list.copy')}
                    </button>
                    {isAdmin && w.status !== 'draft' && (
                      <button type="button" disabled={toggle.isPending} onClick={() => toggle.mutate(w)}>
                        {w.status === 'published' ? t('workflow.list.deactivate') : t('workflow.list.activate')}
                      </button>
                    )}
                  </div>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
