import { useMutation } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { ApiError } from '../../api/http';
import { testAction, type WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { workflowToAction } from './model';
import { SimulationReport } from './SimulateDialog';
import styles from './workflow.module.css';

/** 액션 시험 (P-13 §14.10): 입력을 넣어 지금 편집 중인 정의를 끝까지 실행하고 출력과 결과를 보여 준다. 항상 롤백한다 */
export function ActionTestDialog({ actionId, definition, onClose }: { actionId: string; definition: WorkflowDefinition; onClose: () => void }) {
  const titleId = useId();
  const inputs = definition.action?.inputs ?? [];
  const [values, setValues] = useState<Record<string, string>>(() =>
    Object.fromEntries(inputs.filter((i) => i.default !== undefined).map((i) => [i.name, i.default ?? ''])),
  );
  const run = useMutation({
    mutationFn: () => testAction(actionId, workflowToAction(definition), Object.fromEntries(Object.entries(values).filter(([, v]) => v !== ''))),
  });
  const r = run.data;
  return (
    <div className={styles.backdrop}>
      <div role="dialog" aria-modal="true" aria-labelledby={titleId} className={styles.dialog}>
        <h2 id={titleId}>{t('workflow.actionTest.title')}</h2>
        <p className={styles.muted}>{t('workflow.actionTest.hint')}</p>
        {inputs.map((i) => (
          <label key={i.name}>
            {i.label ? `${i.label} (${i.name})` : i.name}
            {i.mandatory && ' *'}
            {i.choices && i.choices.length > 0 ? (
              <select value={values[i.name] ?? ''} onChange={(e) => setValues({ ...values, [i.name]: e.target.value })}>
                <option value="" />
                {i.choices.map((c) => (
                  <option key={c} value={c}>
                    {c}
                  </option>
                ))}
              </select>
            ) : (
              <input value={values[i.name] ?? ''} onChange={(e) => setValues({ ...values, [i.name]: e.target.value })} />
            )}
          </label>
        ))}
        <div className={styles.buttons}>
          <button type="button" className={styles.primary} disabled={run.isPending} onClick={() => run.mutate()}>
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
        {r && (
          <>
            <h3>{t('workflow.actionTest.outputs')}</h3>
            <pre aria-label={t('workflow.actionTest.outputs')}>{JSON.stringify(r.outputs ?? {}, null, 2)}</pre>
            <SimulationReport result={r} />
          </>
        )}
      </div>
    </div>
  );
}
