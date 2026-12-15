import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { ApiError } from '../../api/http';
import { createRecord, deleteRecord } from '../../api/table';
import { actionKeys, fetchActions, type ActionSummary } from '../../api/workflow';
import { usePage } from '../../app/shell/usePage';
import { t } from '../../shared/i18n';
import styles from './workflow.module.css';

const errorText = (e: unknown): string => (e instanceof ApiError ? e.message : String(e));

/** `/app/workflow-actions` — 사용자 정의 액션 목록 (P-13 §12·§14.11): 게시 버전·사용 중인 워크플로우 수, 새로 만들기·삭제 */
export function ActionListPage() {
  const title = usePage(t('workflow.actions.title'));
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const list = useQuery({ queryKey: actionKeys.list, queryFn: fetchActions });
  const [creating, setCreating] = useState(false);
  const [name, setName] = useState('');
  const [label, setLabel] = useState('');

  const create = useMutation({
    mutationFn: () => createRecord('sys_workflow_action', label.trim() ? { name: name.trim(), label: label.trim() } : { name: name.trim() }),
    onSuccess: (r) => navigate(`/app/workflow-action/${String(r.sys_id)}`),
  });
  const remove = useMutation({
    mutationFn: (a: ActionSummary) => deleteRecord('sys_workflow_action', a.sys_id),
    onSettled: () => queryClient.invalidateQueries({ queryKey: actionKeys.all }),
  });

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <div className={styles.toolbar}>
        <button type="button" className={styles.primary} onClick={() => setCreating((v) => !v)}>
          {t('workflow.actions.new')}
        </button>
        <Link to="/app/workflows">{t('workflow.actions.workflows')}</Link>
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
            <input value={name} onChange={(e) => setName(e.target.value)} placeholder="create_ticket" required />
          </label>
          <label>
            {t('workflow.actionDesigner.label')}
            <input value={label} onChange={(e) => setLabel(e.target.value)} />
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
      {remove.isError && <p role="alert">{errorText(remove.error)}</p>}
      {list.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
      {list.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {list.data?.length === 0 && <p className={styles.muted}>{t('workflow.actions.empty')}</p>}
      {list.data && list.data.length > 0 && (
        <table className={styles.table}>
          <thead>
            <tr>
              <th>{t('workflow.field.name')}</th>
              <th>{t('workflow.field.status')}</th>
              <th>{t('workflow.field.version')}</th>
              <th>{t('workflow.actions.usedBy')}</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {list.data.map((a) => (
              <tr key={a.sys_id}>
                <td>
                  <Link to={`/app/workflow-action/${a.sys_id}`}>{a.label ? `${a.label} (${a.name})` : a.name}</Link>
                  {a.description && <div className={styles.muted}>{a.description}</div>}
                </td>
                <td>
                  <span className={styles.badge}>
                    {!a.active ? t('workflow.status.inactive') : a.version ? t('workflow.status.published') : t('workflow.status.draft')}
                  </span>
                </td>
                <td>{a.version ? `v${a.version}` : ''}</td>
                <td>{a.used_by}</td>
                <td>
                  <div className={styles.row}>
                    <Link to={`/app/sys_workflow_action/${a.sys_id}`}>{t('workflow.list.settings')}</Link>
                    <button
                      type="button"
                      disabled={remove.isPending}
                      onClick={() => {
                        if (window.confirm(t('workflow.actions.deleteConfirm', { name: a.name }))) remove.mutate(a);
                      }}
                    >
                      {t('workflow.actions.delete')}
                    </button>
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
