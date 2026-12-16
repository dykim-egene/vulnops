import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { ApiError } from '../../api/http';
import { createRecord } from '../../api/table';
import {
  APPROVAL_RESULTS,
  expectedFrom,
  simulateWorkflow,
  testKeys,
  type ApprovalResultName,
  type SavedTestRequest,
  type SimulationResult,
  type WorkflowDefinition,
} from '../../api/workflow';
import { t, type MessageKey } from '../../shared/i18n';
import { runStateLabel } from './labels';
import { allSteps } from './model';
import styles from './workflow.module.css';

const EFFECTS: Record<string, MessageKey> = {
  outbound: 'workflow.sim.effect.outbound',
  email: 'workflow.sim.effect.email',
  job: 'workflow.sim.effect.job',
};

const RESULTS: Record<ApprovalResultName, MessageKey> = {
  approved: 'workflow.approval.result.approved',
  rejected: 'workflow.approval.result.rejected',
  withdrawn: 'workflow.approval.result.withdrawn',
};

const json = (v: unknown): string => (v === null || v === undefined ? '' : JSON.stringify(v, null, 2));

function parseObject(text: string): Record<string, unknown> | null {
  if (!text.trim()) return {};
  try {
    const v: unknown = JSON.parse(text);
    return v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

/**
 * 모의 실행 (P-13 §10): 지금 편집 중인 정의를 기존 레코드나 넣은 값으로 끝까지 실행하고 모두 롤백한다. 외부 호출·메일·작업은 보내지 않고
 * 목록으로만 보여 준다. 시험하는 사람의 권한으로 실행한다.
 */
export function SimulateDialog({
  workflowId,
  definition,
  onResult,
  onClose,
}: {
  workflowId: string;
  definition: WorkflowDefinition;
  onResult: (r: SimulationResult) => void;
  onClose: () => void;
}) {
  const titleId = useId();
  const [sysId, setSysId] = useState('');
  const [values, setValues] = useState('');
  const [inputs, setInputs] = useState('');
  const [outcomes, setOutcomes] = useState<Record<string, string>>({});
  const [approvals, setApprovals] = useState<Record<string, ApprovalResultName>>({});
  const [waits, setWaits] = useState<Record<string, 'met' | 'timed_out'>>({});
  const [event, setEvent] = useState<{ parm1?: string; parm2?: string }>({});
  const human = allSteps(definition).filter(
    (s) => s.type === 'user_task' || s.type === 'approval' || (s.type === 'wait' && (s.mode === 'condition' || s.mode === 'event')),
  );
  const parsedValues = parseObject(values);
  const parsedInputs = parseObject(inputs);
  const hasTable = !!definition.trigger.table;
  const request: SavedTestRequest = {
    sys_id: sysId.trim() || undefined,
    values: parsedValues ?? {},
    inputs: parsedInputs ?? {},
    outcomes,
    approvals,
    waits,
    ...(definition.trigger.type === 'event' ? { event } : {}),
  };
  const run = useMutation({
    mutationFn: (req: SavedTestRequest) => simulateWorkflow(workflowId, { definition, ...req }),
    onSuccess: onResult,
  });
  const r = run.data;

  return (
    <div className={styles.backdrop}>
      <div role="dialog" aria-modal="true" aria-labelledby={titleId} className={styles.dialog}>
        <h2 id={titleId}>{t('workflow.sim.title')}</h2>
        <p className={styles.muted}>{t('workflow.sim.hint')}</p>
        {hasTable && (
          <>
            <label>
              {t('workflow.sim.sysId')}
              <input value={sysId} onChange={(e) => setSysId(e.target.value)} placeholder={t('workflow.sim.sysIdHint')} />
            </label>
            <label>
              {sysId.trim() ? t('workflow.sim.changes') : t('workflow.sim.newValues')}
              <textarea rows={3} value={values} onChange={(e) => setValues(e.target.value)} placeholder='{"priority": 1}' />
              {parsedValues === null && <span className={styles.error}>{t('workflow.sim.invalidJson')}</span>}
            </label>
          </>
        )}
        {definition.trigger.type === 'event' && (
          <>
            <label>
              {t('workflow.sim.parm1')}
              <input value={event.parm1 ?? ''} onChange={(e) => setEvent({ ...event, parm1: e.target.value || undefined })} />
            </label>
            <label>
              {t('workflow.sim.parm2')}
              <input value={event.parm2 ?? ''} onChange={(e) => setEvent({ ...event, parm2: e.target.value || undefined })} />
            </label>
          </>
        )}
        {definition.trigger.type === 'sla' && <p className={styles.muted}>{t('workflow.sim.slaHint')}</p>}
        {(definition.variables ?? []).length > 0 && (
          <label>
            {t('workflow.sim.inputs')}
            <textarea rows={3} value={inputs} onChange={(e) => setInputs(e.target.value)} placeholder='{"reason": "test"}' />
            {parsedInputs === null && <span className={styles.error}>{t('workflow.sim.invalidJson')}</span>}
          </label>
        )}
        {human.length > 0 && (
          <fieldset>
            <legend>{t('workflow.sim.human')}</legend>
            {human.map((s) =>
              s.type === 'user_task' ? (
                <label key={s.id}>
                  {t('workflow.sim.outcomeOf', { step: s.id })}
                  <select value={outcomes[s.id] ?? ''} onChange={(e) => setOutcomes({ ...outcomes, [s.id]: e.target.value })}>
                    {s.outcomes.map((o) => (
                      <option key={o.id} value={o.id}>
                        {o.label || o.id}
                      </option>
                    ))}
                  </select>
                </label>
              ) : s.type === 'approval' ? (
                <label key={s.id}>
                  {t('workflow.sim.resultOf', { step: s.id })}
                  <select
                    value={approvals[s.id] ?? 'approved'}
                    onChange={(e) => setApprovals({ ...approvals, [s.id]: e.target.value as ApprovalResultName })}
                  >
                    {APPROVAL_RESULTS.map((r) => (
                      <option key={r} value={r}>
                        {t(RESULTS[r])}
                      </option>
                    ))}
                  </select>
                </label>
              ) : s.type === 'wait' ? (
                <label key={s.id}>
                  {t('workflow.sim.waitOf', { step: s.id })}
                  <select value={waits[s.id] ?? 'met'} onChange={(e) => setWaits({ ...waits, [s.id]: e.target.value as 'met' | 'timed_out' })}>
                    <option value="met">{t('workflow.sim.waitMet')}</option>
                    <option value="timed_out">{t('workflow.sim.waitTimedOut')}</option>
                  </select>
                </label>
              ) : null,
            )}
          </fieldset>
        )}
        <div className={styles.buttons}>
          <button
            type="button"
            className={styles.primary}
            disabled={run.isPending || parsedValues === null || parsedInputs === null}
            onClick={() => run.mutate(request)}
          >
            {t('workflow.sim.run')}
          </button>
          <button type="button" onClick={onClose}>
            {t('common.close')}
          </button>
        </div>
        {run.isError && (
          <div role="alert">
            <p>{run.error instanceof ApiError ? run.error.message : String(run.error)}</p>
            {run.error instanceof ApiError && run.error.errors.length > 0 && (
              <ul>
                {run.error.errors.map((e) => (
                  <li key={e.field}>
                    <code>{e.field}</code> {e.message}
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}
        {r && run.variables && <SaveAsTest workflowId={workflowId} definition={definition} request={run.variables} result={r} />}
        {r && <SimulationReport result={r} />}
      </div>
    </div>
  );
}

export function SimulationReport({ result: r }: { result: SimulationResult }) {
  if (!r.started) return <p role="status">{t('workflow.sim.notStarted')}</p>;
  return (
    <div role="status" aria-label={t('workflow.sim.result')}>
      <p>
        <strong>{t('workflow.sim.status', { status: runStateLabel(r.status) })}</strong>
        {r.timed_out && <span className={styles.error}> {t('workflow.sim.timedOut')}</span>}
      </p>
      {r.error && <pre className={styles.error}>{r.error}</pre>}
      {r.run_as && <p className={styles.muted}>{t('workflow.sim.runAs', { user: r.run_as })}</p>}
      {(r.system_steps ?? []).length > 0 && (
        <p className={styles.muted}>
          {t('workflow.sim.systemSteps', {
            steps: (r.system_steps ?? []).join(', '),
          })}
        </p>
      )}
      <h3>{t('workflow.sim.steps')}</h3>
      <table className={styles.table}>
        <thead>
          <tr>
            <th>{t('workflow.field.id')}</th>
            <th>{t('workflow.field.status')}</th>
            <th>{t('workflow.sim.stepInputs')}</th>
            <th>{t('workflow.sim.stepOutputs')}</th>
          </tr>
        </thead>
        <tbody>
          {r.steps.map((s, i) => (
            <tr key={`${s.step_id}:${i}`}>
              <td>
                {s.step_id}
                <div className={styles.muted}>{s.action ?? s.step_type}</div>
              </td>
              <td className={s.status === 'error' ? styles.error : undefined}>
                {runStateLabel(s.status)}
                {s.error && <pre>{s.error}</pre>}
              </td>
              <td>
                <pre>{json(s.inputs)}</pre>
              </td>
              <td>
                <pre>{json(s.outputs)}</pre>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <h3>{t('workflow.sim.recordChanges')}</h3>
      {(r.changes ?? []).length === 0 ? (
        <p className={styles.muted}>{t('workflow.sim.none')}</p>
      ) : (
        <ul>
          {(r.changes ?? []).map((c) => (
            <li key={`${c.table}:${c.sys_id}`}>
              <code>
                {c.operation} {c.table}
              </code>{' '}
              <span className={styles.muted}>{c.sys_id}</span>
              {c.fields && Object.keys(c.fields).length > 0 && <pre>{json(c.fields)}</pre>}
            </li>
          ))}
        </ul>
      )}
      <h3>{t('workflow.sim.effects')}</h3>
      {(r.effects ?? []).length === 0 ? (
        <p className={styles.muted}>{t('workflow.sim.none')}</p>
      ) : (
        <ul>
          {(r.effects ?? []).map((e, i) => (
            <li key={i}>
              {t(EFFECTS[e.kind] ?? 'workflow.sim.effect.job')}: <code>{e.target}</code> {e.summary}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** 이 모의 실행을 시험으로 저장한다: 조건은 그대로, 기대 결과는 이 결과로 채운다 (M8.4e-2a) */
function SaveAsTest({
  workflowId,
  definition,
  request,
  result,
}: {
  workflowId: string;
  definition: WorkflowDefinition;
  request: SavedTestRequest;
  result: SimulationResult;
}) {
  const queryClient = useQueryClient();
  const [name, setName] = useState('');
  const save = useMutation({
    mutationFn: () =>
      createRecord('sys_workflow_test', {
        workflow: workflowId,
        name: name.trim(),
        request: { ...request },
        expected: { ...expectedFrom(definition, request, result) },
      }),
    onSuccess: () => {
      setName('');
      void queryClient.invalidateQueries({ queryKey: testKeys.list(workflowId) });
    },
  });
  return (
    <form
      className={styles.inlineForm}
      aria-label={t('workflow.tests.saveAs')}
      onSubmit={(e) => {
        e.preventDefault();
        save.mutate();
      }}
    >
      <label>
        {t('workflow.tests.name')}
        <input value={name} maxLength={100} onChange={(e) => setName(e.target.value)} required />
      </label>
      <button type="submit" disabled={!name.trim() || save.isPending}>
        {t('workflow.tests.saveAs')}
      </button>
      {save.isSuccess && <span role="status">{t('workflow.tests.saved')}</span>}
      {save.isError && <span role="alert">{save.error instanceof ApiError ? save.error.message : String(save.error)}</span>}
    </form>
  );
}
