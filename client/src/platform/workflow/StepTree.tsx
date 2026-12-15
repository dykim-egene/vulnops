import { closestCenter, DndContext, KeyboardSensor, PointerSensor, useDroppable, useSensor, useSensors, type DragEndEvent } from '@dnd-kit/core';
import { SortableContext, sortableKeyboardCoordinates, useSortable, verticalListSortingStrategy } from '@dnd-kit/sortable';
import { CSS } from '@dnd-kit/utilities';
import { ACTIONS, type Step, type WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { useDesignerTarget } from './designerTarget';
import { actionLabel, stepLabel, triggerLabel } from './labels';
import {
  addStage,
  branchKey,
  caseKey,
  catchKey,
  defaultKey,
  elseKey,
  insertStep,
  locate,
  loopKey,
  parallelKey,
  moveStep,
  newStep,
  removeStage,
  removeStep,
  shiftStage,
  shiftStep,
  stageKey,
  tryKey,
  type ContainerKey,
  type NewStepKind,
} from './model';
import type { Selection } from './SettingsPanel';
import styles from './workflow.module.css';

const DROP = 'drop:';

interface TreeProps {
  definition: WorkflowDefinition;
  selection: Selection;
  /** 검사 문제가 있는 곳 */
  flagged: { trigger: boolean; stages: Set<number>; steps: Set<string> };
  /** 모의 실행에서 지나간 스텝 */
  passed: Set<string>;
  onChange: (definition: WorkflowDefinition) => void;
  onSelect: (selection: Selection) => void;
}

/** 왼쪽: 트리거와 단계별 스텝 카드. 끌어서 옮기고 키보드(손잡이에서 Space·화살표, 또는 ↑↓ 버튼)로도 옮긴다 (P-13 §12) */
export function StepTree(p: TreeProps) {
  const { definition, onChange } = p;
  const target = useDesignerTarget();
  const sensors = useSensors(
    useSensor(PointerSensor, { activationConstraint: { distance: 4 } }),
    useSensor(KeyboardSensor, {
      coordinateGetter: sortableKeyboardCoordinates,
    }),
  );

  function onDragEnd({ active, over }: DragEndEvent) {
    if (!over || active.id === over.id) return;
    const id = String(active.id);
    const overId = String(over.id);
    const from = locate(definition, id);
    if (overId.startsWith(DROP)) {
      const key = overId.slice(DROP.length);
      onChange(moveStep(definition, id, key, Number.MAX_SAFE_INTEGER));
      return;
    }
    const to = locate(definition, overId);
    if (!to) return;
    const index = from && from.key === to.key && from.index < to.index ? to.index + 1 : to.index;
    onChange(moveStep(definition, id, to.key, index));
  }

  const triggerSelected = p.selection.kind === 'trigger';
  const action = target === 'action';
  return (
    <div className={styles.tree}>
      <div className={p.flagged.trigger ? styles.cardError : triggerSelected ? styles.cardSelected : styles.card}>
        <button type="button" className={styles.select} aria-pressed={triggerSelected} onClick={() => p.onSelect({ kind: 'trigger' })}>
          {action ? (
            <strong>{t('workflow.actionDesigner.io')}</strong>
          ) : (
            <>
              <strong>{t('workflow.designer.trigger')}</strong> {triggerLabel(definition.trigger.type)}
              {definition.trigger.table && <span className={styles.muted}> · {definition.trigger.table}</span>}
            </>
          )}
        </button>
      </div>
      <DndContext sensors={sensors} collisionDetection={closestCenter} onDragEnd={onDragEnd}>
        {action && definition.stages[0] && <StepList {...p} containerKey={stageKey(0)} steps={definition.stages[0].steps} />}
        {!action &&
          definition.stages.map((stage, i) => {
          const selected = p.selection.kind === 'stage' && p.selection.index === i;
          return (
            <section
              key={i}
              className={styles.stage}
              aria-label={t('workflow.designer.stageNamed', {
                name: stage.label || stage.id,
              })}
            >
              <div className={styles.stageHeader}>
                <button
                  type="button"
                  className={p.flagged.stages.has(i) ? styles.error : undefined}
                  aria-pressed={selected}
                  onClick={() => p.onSelect({ kind: 'stage', index: i })}
                >
                  <strong>{stage.label || stage.id}</strong>
                </button>
                <span className={styles.spacer} />
                <button type="button" aria-label={t('workflow.moveUp')} disabled={i === 0} onClick={() => onChange(shiftStage(definition, i, -1))}>
                  ↑
                </button>
                <button
                  type="button"
                  aria-label={t('workflow.moveDown')}
                  disabled={i === definition.stages.length - 1}
                  onClick={() => onChange(shiftStage(definition, i, 1))}
                >
                  ↓
                </button>
                <button
                  type="button"
                  aria-label={t('workflow.designer.removeStage')}
                  onClick={() => {
                    onChange(removeStage(definition, i));
                    p.onSelect({ kind: 'trigger' });
                  }}
                >
                  ×
                </button>
              </div>
              <StepList {...p} containerKey={stageKey(i)} steps={stage.steps} />
            </section>
          );
        })}
      </DndContext>
      {!action && (
        <button type="button" onClick={() => onChange(addStage(definition))}>
          {t('workflow.designer.addStage')}
        </button>
      )}
    </div>
  );
}

function StepList(p: TreeProps & { containerKey: ContainerKey; steps: Step[] }) {
  const { setNodeRef } = useDroppable({ id: DROP + p.containerKey });
  return (
    <div ref={setNodeRef} className={styles.steps}>
      <SortableContext items={p.steps.map((s) => s.id)} strategy={verticalListSortingStrategy}>
        {p.steps.map((s) => (
          <StepCard key={s.id} {...p} step={s} />
        ))}
      </SortableContext>
      <AddStep
        onAdd={(kind) => {
          const step = newStep(p.definition, kind);
          p.onChange(insertStep(p.definition, p.containerKey, step));
          p.onSelect({ kind: 'step', id: step.id });
        }}
      />
    </div>
  );
}

function AddStep({ onAdd }: { onAdd: (kind: NewStepKind) => void }) {
  // 액션 안에서는 기본 액션과 흐름 제어만 (P-13 §14.10)
  if (useDesignerTarget() === 'action') {
    return (
      <select
        aria-label={t('workflow.designer.addStep')}
        value=""
        onChange={(e) => {
          if (e.target.value) onAdd(e.target.value as NewStepKind);
        }}
      >
        <option value="">{t('workflow.designer.addStep')}</option>
        {ACTIONS.map((a) => (
          <option key={a} value={a}>
            {actionLabel(a)}
          </option>
        ))}
        <option value="if">{t('workflow.step.if')}</option>
        <option value="switch">{t('workflow.step.switch')}</option>
        <option value="for_each">{t('workflow.step.for_each')}</option>
        <option value="until">{t('workflow.step.until')}</option>
        <option value="try">{t('workflow.step.try')}</option>
      </select>
    );
  }
  return (
    <select
      aria-label={t('workflow.designer.addStep')}
      value=""
      onChange={(e) => {
        if (e.target.value) onAdd(e.target.value as NewStepKind);
      }}
    >
      <option value="">{t('workflow.designer.addStep')}</option>
      {ACTIONS.map((a) => (
        <option key={a} value={a}>
          {actionLabel(a)}
        </option>
      ))}
      <option value="user_task">{t('workflow.step.user_task')}</option>
      <option value="approval">{t('workflow.step.approval')}</option>
      <option value="if">{t('workflow.step.if')}</option>
      <option value="switch">{t('workflow.step.switch')}</option>
      <option value="for_each">{t('workflow.step.for_each')}</option>
      <option value="until">{t('workflow.step.until')}</option>
      <option value="wait">{t('workflow.step.wait')}</option>
      <option value="parallel">{t('workflow.step.parallel')}</option>
      <option value="subflow">{t('workflow.step.subflow')}</option>
      <option value="custom_action">{t('workflow.step.custom_action')}</option>
      <option value="sub_tasks">{t('workflow.step.sub_tasks')}</option>
      <option value="try">{t('workflow.step.try')}</option>
      <option value="go_to_stage">{t('workflow.step.go_to_stage')}</option>
      <option value="end">{t('workflow.step.end')}</option>
    </select>
  );
}

function StepCard(p: TreeProps & { step: Step }) {
  const { step } = p;
  const { attributes, listeners, setNodeRef, transform, transition } = useSortable({ id: step.id });
  const selected = p.selection.kind === 'step' && p.selection.id === step.id;
  const cls = p.flagged.steps.has(step.id)
    ? styles.cardError
    : selected
      ? styles.cardSelected
      : p.passed.has(step.id)
        ? styles.cardPassed
        : styles.card;
  return (
    <div ref={setNodeRef} style={{ transform: CSS.Transform.toString(transform), transition }}>
      <div className={cls} data-step={step.id}>
        <button type="button" className={styles.handle} aria-label={t('workflow.designer.drag', { id: step.id })} {...attributes} {...listeners}>
          ⠿
        </button>
        <button type="button" className={styles.select} aria-pressed={selected} onClick={() => p.onSelect({ kind: 'step', id: step.id })}>
          {stepLabel(step)} <span className={styles.muted}>{step.id}</span>
          {p.passed.has(step.id) && <span className={styles.muted}> ✓</span>}
        </button>
        <button type="button" aria-label={t('workflow.moveUp')} onClick={() => p.onChange(shiftStep(p.definition, step.id, -1))}>
          ↑
        </button>
        <button type="button" aria-label={t('workflow.moveDown')} onClick={() => p.onChange(shiftStep(p.definition, step.id, 1))}>
          ↓
        </button>
        <button
          type="button"
          aria-label={t('workflow.designer.removeStep', { id: step.id })}
          onClick={() => {
            p.onChange(removeStep(p.definition, step.id));
            if (selected) p.onSelect({ kind: 'trigger' });
          }}
        >
          ×
        </button>
      </div>
      {step.type === 'if' && (
        <div className={styles.nested}>
          {step.branches.map((b, i) => (
            <div key={i}>
              <div className={styles.branchLabel}>{t('workflow.if.branch', { n: i + 1 })}</div>
              <StepList {...p} containerKey={branchKey(step.id, i)} steps={b.steps} />
            </div>
          ))}
          <div className={styles.branchLabel}>{t('workflow.if.else')}</div>
          <StepList {...p} containerKey={elseKey(step.id)} steps={step.else ?? []} />
        </div>
      )}
      {step.type === 'switch' && (
        <div className={styles.nested}>
          {step.cases.map((c, i) => (
            <div key={i}>
              <div className={styles.branchLabel}>{t('workflow.switch.case', { value: c.equals })}</div>
              <StepList {...p} containerKey={caseKey(step.id, i)} steps={c.steps} />
            </div>
          ))}
          <div className={styles.branchLabel}>{t('workflow.switch.default')}</div>
          <StepList {...p} containerKey={defaultKey(step.id)} steps={step.default ?? []} />
        </div>
      )}
      {(step.type === 'for_each' || step.type === 'until') && (
        <div className={styles.nested}>
          <div className={styles.branchLabel}>{t(step.type === 'for_each' ? 'workflow.loop.eachBody' : 'workflow.loop.untilBody')}</div>
          <StepList {...p} containerKey={loopKey(step.id)} steps={step.steps} />
        </div>
      )}
      {step.type === 'parallel' && (
        <div className={styles.nested}>
          {step.branches.map((b, i) => (
            <div key={i}>
              <div className={styles.branchLabel}>{t('workflow.parallel.branch', { n: i + 1 })}</div>
              <StepList {...p} containerKey={parallelKey(step.id, i)} steps={b.steps} />
            </div>
          ))}
        </div>
      )}
      {step.type === 'try' && (
        <div className={styles.nested}>
          <div className={styles.branchLabel}>{t('workflow.try.steps')}</div>
          <StepList {...p} containerKey={tryKey(step.id)} steps={step.steps} />
          <div className={styles.branchLabel}>{t('workflow.try.catch')}</div>
          <StepList {...p} containerKey={catchKey(step.id)} steps={step.catch ?? []} />
        </div>
      )}
    </div>
  );
}
