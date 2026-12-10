import type { Step, WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { stepLabel, triggerLabel } from './labels';
import styles from './workflow.module.css';

/** 자동으로 그리는 읽기 전용 흐름 그림 (P-13 §12). 단계 → 스텝 → if 가지를 위에서 아래로. 모의 실행에서 지나간 스텝을 굵게 표시한다 */
export function FlowDiagram({ definition, passed }: { definition: WorkflowDefinition; passed: Set<string> }) {
  return (
    <figure className={styles.flow} aria-label={t('workflow.designer.flow')}>
      <figcaption className={styles.muted}>{t('workflow.designer.flow')}</figcaption>
      <div className={styles.flowColumn}>
        <div className={styles.flowNode}>{triggerLabel(definition.trigger.type)}</div>
        {definition.stages.map((stage, i) => (
          <div key={i} className={styles.flowColumn}>
            <span className={styles.flowArrow} />
            <div className={styles.flowStage}>{stage.label || stage.id}</div>
            <Steps steps={stage.steps} passed={passed} />
          </div>
        ))}
        <span className={styles.flowArrow} />
        <div className={styles.flowNode}>{t('workflow.step.end')}</div>
      </div>
    </figure>
  );
}

function Steps({ steps, passed }: { steps: Step[]; passed: Set<string> }) {
  return (
    <>
      {steps.map((s) => (
        <div key={s.id} className={styles.flowColumn}>
          <span className={styles.flowArrow} />
          <div className={passed.has(s.id) ? styles.flowNodePassed : styles.flowNode}>
            {stepLabel(s)} · {s.id}
          </div>
          {s.type === 'if' && (
            <div className={styles.flowBranches}>
              {s.branches.map((b, i) => (
                <div key={i} className={styles.flowColumn}>
                  <span className={styles.muted}>{t('workflow.if.branch', { n: i + 1 })}</span>
                  <Steps steps={b.steps} passed={passed} />
                </div>
              ))}
              <div className={styles.flowColumn}>
                <span className={styles.muted}>{t('workflow.if.else')}</span>
                <Steps steps={s.else ?? []} passed={passed} />
              </div>
            </div>
          )}
        </div>
      ))}
    </>
  );
}
