import { useMutation } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { useNavigate } from 'react-router';
import { ApiError } from '../../api/http';
import { startLiveTest, type WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import styles from './workflow.module.css';

const errorText = (e: unknown): string => (e instanceof ApiError ? e.message : String(e));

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
 * 실제 실행 시험 (P-13 §14.14, M8.4e-2b): 초안을 저장한 뒤 게시하지 않고 실제로 실행한다. 데이터 변경·외부 호출은 실제로 일어나고 메일은 시험하는 사람에게만
 * 간다. 시작하면 실행 상세로 이동한다.
 */
export function LiveTestDialog({
  workflowId,
  definition,
  beforeStart,
  onClose,
}: {
  workflowId: string;
  definition: WorkflowDefinition;
  /** 편집 중인 정의를 초안으로 저장한다 (실행은 저장한 초안으로) */
  beforeStart: () => Promise<void>;
  onClose: () => void;
}) {
  const titleId = useId();
  const navigate = useNavigate();
  const table = definition.trigger?.table;
  const [sysId, setSysId] = useState('');
  const [inputs, setInputs] = useState('');
  const parsed = parseObject(inputs);
  const start = useMutation({
    mutationFn: async () => {
      await beforeStart();
      return startLiveTest(workflowId, { sys_id: sysId.trim() || undefined, inputs: parsed ?? {} });
    },
    onSuccess: (r) => void navigate(`/app/workflow-run/${r.run}`),
  });
  const ready = parsed !== null && (!table || sysId.trim() !== '');

  return (
    <div className={styles.backdrop}>
      <div role="dialog" aria-modal="true" aria-labelledby={titleId} className={styles.dialog}>
        <h2 id={titleId}>{t('workflow.liveTest.title')}</h2>
        <p role="note" className={styles.error}>
          {t('workflow.liveTest.warning')}
        </p>
        {table && (
          <label>
            {t('workflow.liveTest.record', { table })}
            <input value={sysId} onChange={(e) => setSysId(e.target.value)} />
          </label>
        )}
        <label>
          {t('workflow.sim.inputs')}
          <textarea rows={3} value={inputs} onChange={(e) => setInputs(e.target.value)} placeholder='{"reason": "test"}' />
        </label>
        {parsed === null && <p role="alert">{t('workflow.tests.badJson')}</p>}
        {start.isError && <p role="alert">{errorText(start.error)}</p>}
        <div className={styles.buttons}>
          <button type="button" className={styles.primary} disabled={!ready || start.isPending} onClick={() => start.mutate()}>
            {t('workflow.liveTest.start')}
          </button>
          <button type="button" onClick={onClose}>
            {t('common.close')}
          </button>
        </div>
      </div>
    </div>
  );
}
