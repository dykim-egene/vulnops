import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/http';
import { fetchRun, operateRun, runKeys, type ActionDefinition, type RunDetail, type RunOperation, type WorkflowDefinition } from '../../api/workflow';
import { useDateSettings } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { DEFAULT_DATE_SETTINGS, formatDateTime, type DateSettings } from '../../shared/format/datetime';
import { t, type MessageKey } from '../../shared/i18n';
import { FlowDiagram } from './FlowDiagram';
import { runStateLabel, triggerLabel } from './labels';
import { actionToWorkflow } from './model';
import styles from './workflow.module.css';

const errorText = (e: unknown): string => (e instanceof ApiError ? e.message : String(e));
const json = (v: unknown): string => (v === undefined || v === null ? '' : JSON.stringify(v, null, 2));

const OPERATIONS: Record<RunOperation, MessageKey> = {
  retry: 'workflow.runDetail.retry',
  skip: 'workflow.runDetail.skip',
  cancel: 'workflow.runDetail.cancel',
};

/** 정의 그림: 액션 실행이면 액션 정의를 단계 하나로 바꿔 그린다 */
function diagramDefinition(run: RunDetail): WorkflowDefinition | null {
  const d = run.definition;
  if (!d) return null;
  if (run.action) return actionToWorkflow(d as ActionDefinition);
  return 'stages' in d ? d : null;
}

/** 걸린 시간 (초 단위까지) */
function duration(start?: string, end?: string): string {
  if (!start || !end) return '';
  const ms = Date.parse(end) - Date.parse(start);
  if (!Number.isFinite(ms) || ms < 0) return '';
  return ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(1)} s`;
}

/** `/app/workflow-run/:id` — 실행 상세 (P-13 §11): 지나간 경로, 스텝별 상태·입력·출력·소요 시간·오류, 재시도·건너뛰기·취소 */
export function RunDetailPage() {
  const { id = '' } = useParams();
  const title = usePage(t('workflow.runDetail.title'));
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const queryClient = useQueryClient();
  const run = useQuery({ queryKey: runKeys.detail(id), queryFn: () => fetchRun(id) });
  const [operation, setOperation] = useState<RunOperation | null>(null);
  const [reason, setReason] = useState('');
  const operate = useMutation({
    mutationFn: (op: RunOperation) => operateRun(id, op, reason.trim()),
    onSuccess: (detail) => {
      queryClient.setQueryData(runKeys.detail(id), detail);
      void queryClient.invalidateQueries({ queryKey: [...runKeys.all, 'list'] });
      setOperation(null);
      setReason('');
    },
  });

  if (run.isError) {
    return (
      <section className={styles.page}>
        <h1>{title}</h1>
        <p role="alert">{errorText(run.error)}</p>
      </section>
    );
  }
  if (!run.data) {
    return (
      <section className={styles.page}>
        <h1>{title}</h1>
        <p className={styles.muted}>{t('page.loading')}</p>
      </section>
    );
  }
  const r = run.data;
  const definition = diagramDefinition(r);
  const passed = new Set(r.steps.filter((s) => s.status === 'completed').map((s) => s.step_id));
  const ops = (['retry', 'skip', 'cancel'] as const).filter((op) => r.operations[op]);

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <div className={styles.toolbar}>
        <Link to="/app/workflow-runs">{t('workflow.runDetail.back')}</Link>
        <span className={styles.spacer} />
        {ops.map((op) => (
          <button
            key={op}
            type="button"
            onClick={() => {
              setOperation(op);
              operate.reset();
            }}
          >
            {op === 'skip' && r.operations.skip_step ? t('workflow.runDetail.skipStep', { step: r.operations.skip_step }) : t(OPERATIONS[op])}
          </button>
        ))}
      </div>
      {operation && (
        <OperationForm
          operation={operation}
          reason={reason}
          pending={operate.isPending}
          error={operate.isError ? errorText(operate.error) : null}
          onReason={setReason}
          onSubmit={() => operate.mutate(operation)}
          onCancel={() => setOperation(null)}
        />
      )}
      <Summary run={r} dates={dates} />
      {definition && <FlowDiagram definition={definition} passed={passed} />}
      <h2>{t('workflow.runDetail.steps')}</h2>
      {r.truncated && <p className={styles.muted}>{t('workflow.runDetail.truncated', { n: r.steps.length })}</p>}
      <table className={styles.table}>
        <thead>
          <tr>
            <th>{t('workflow.runDetail.started')}</th>
            <th>{t('workflow.field.id')}</th>
            <th>{t('workflow.field.status')}</th>
            <th>{t('workflow.runDetail.user')}</th>
            <th>{t('workflow.runDetail.duration')}</th>
            <th>{t('workflow.runDetail.values')}</th>
          </tr>
        </thead>
        <tbody>
          {r.steps.map((s) => (
            <tr key={s.sys_id}>
              <td>{formatDateTime(s.started_on, dates)}</td>
              <td>
                {s.step_id}
                <div className={styles.muted}>
                  {s.step_type === 'operation' ? t('workflow.runDetail.operation') : s.step_type}
                  {s.action ? ` · ${s.action}` : ''}
                </div>
              </td>
              <td className={s.status === 'error' ? styles.error : undefined}>
                {runStateLabel(s.status)}
                {s.error && <pre>{s.error}</pre>}
              </td>
              <td>{s.run_user ?? ''}</td>
              <td>{duration(s.started_on, s.ended_on)}</td>
              <td>
                {(s.inputs !== undefined || s.outputs !== undefined) && (
                  <details>
                    <summary>{t('workflow.runDetail.show')}</summary>
                    {s.inputs !== undefined && (
                      <>
                        <strong>{t('workflow.sim.stepInputs')}</strong>
                        <pre>{json(s.inputs)}</pre>
                      </>
                    )}
                    {s.outputs !== undefined && (
                      <>
                        <strong>{t('workflow.sim.stepOutputs')}</strong>
                        <pre>{json(s.outputs)}</pre>
                      </>
                    )}
                  </details>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {r.children.length > 0 && (
        <>
          <h2>{t('workflow.runDetail.children')}</h2>
          <ul>
            {r.children.map((c) => (
              <li key={c.sys_id}>
                <Link to={`/app/workflow-run/${c.sys_id}`}>{formatDateTime(c.started_on, dates)}</Link> · {runStateLabel(c.status)}
                {c.error && <span className={styles.error}> {c.error}</span>}
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}

function Summary({ run: r, dates }: { run: RunDetail; dates: DateSettings }) {
  return (
    <dl className={styles.summary} aria-label={t('workflow.runDetail.summary')}>
      <dt>{r.action ? t('workflow.runDetail.action') : t('workflow.runs.workflow')}</dt>
      <dd>
        {r.action ? r.action : <Link to={`/app/workflow-designer/${r.workflow}`}>{r.workflow_name ?? r.workflow}</Link>}
        {r.version ? ` v${r.version}` : ''}
        {r.live_test_by && ` ${t('workflow.liveTest.draft')}`}
      </dd>
      {r.live_test_by && (
        <>
          <dt>{t('workflow.liveTest.badge')}</dt>
          <dd>{t('workflow.liveTest.by', { name: r.live_test_by })}</dd>
        </>
      )}
      <dt>{t('workflow.field.status')}</dt>
      <dd className={r.status === 'error' || r.status === 'needs_check' ? styles.error : undefined}>
        {runStateLabel(r.status)}
        {r.status === 'needs_check' && <div className={styles.muted}>{t('workflow.runDetail.needsCheck')}</div>}
      </dd>
      {r.error && (
        <>
          <dt>{t('workflow.runDetail.error')}</dt>
          <dd>
            <pre className={styles.error}>{r.error}</pre>
          </dd>
        </>
      )}
      {r.stage && (
        <>
          <dt>{t('workflow.runs.stage')}</dt>
          <dd>{r.stage}</dd>
        </>
      )}
      {r.table_name && r.document && (
        <>
          <dt>{t('workflow.runs.record')}</dt>
          <dd>
            <Link to={`/app/${r.table_name}/${r.document}`}>
              {r.table_name} · {r.document}
            </Link>
          </dd>
        </>
      )}
      {r.parent_run && (
        <>
          <dt>{t('workflow.runDetail.parent')}</dt>
          <dd>
            <Link to={`/app/workflow-run/${r.parent_run}`}>{r.parent_run}</Link>
          </dd>
        </>
      )}
      {r.trigger_type && (
        <>
          <dt>{t('workflow.designer.trigger')}</dt>
          <dd>{triggerLabel(r.trigger_type as Parameters<typeof triggerLabel>[0])}</dd>
        </>
      )}
      <dt>{t('workflow.runDetail.startedBy')}</dt>
      <dd>{r.started_by ?? ''}</dd>
      <dt>{t('workflow.runDetail.runAs')}</dt>
      <dd>{r.run_as ?? ''}</dd>
      <dt>{t('workflow.runs.started')}</dt>
      <dd>{formatDateTime(r.started_on, dates)}</dd>
      <dt>{t('workflow.runs.ended')}</dt>
      <dd>{formatDateTime(r.ended_on, dates)}</dd>
    </dl>
  );
}

function OperationForm(p: {
  operation: RunOperation;
  reason: string;
  pending: boolean;
  error: string | null;
  onReason: (v: string) => void;
  onSubmit: () => void;
  onCancel: () => void;
}) {
  const hintId = useId();
  const HINTS: Record<RunOperation, MessageKey> = {
    retry: 'workflow.runDetail.retryHint',
    skip: 'workflow.runDetail.skipHint',
    cancel: 'workflow.runDetail.cancelHint',
  };
  return (
    <form
      className={styles.inlineForm}
      aria-label={t(OPERATIONS[p.operation])}
      onSubmit={(e) => {
        e.preventDefault();
        p.onSubmit();
      }}
    >
      <p id={hintId} className={styles.muted}>
        {t(HINTS[p.operation])}
      </p>
      <label>
        {t('workflow.runDetail.reason')}
        <input value={p.reason} maxLength={1000} aria-describedby={hintId} onChange={(e) => p.onReason(e.target.value)} required />
      </label>
      <button type="submit" className={styles.primary} disabled={!p.reason.trim() || p.pending}>
        {t(OPERATIONS[p.operation])}
      </button>
      <button type="button" onClick={p.onCancel}>
        {t('common.cancel')}
      </button>
      {p.error && <p role="alert">{p.error}</p>}
    </form>
  );
}
