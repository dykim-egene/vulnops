import { useState } from 'react';
import {
  ACTIONS,
  FREQUENCIES,
  IF_RUNNING,
  OPERATORS,
  SOURCES,
  TRIGGER_TYPES,
  VARIABLE_TYPES,
  type ActionName,
  type ActionStep,
  type Branch,
  type Comparison,
  type EndStep,
  type IfStep,
  type Problem,
  type Step,
  type TriggerType,
  type WorkflowDefinition,
  type WorkflowTrigger,
  type WorkflowVariable,
} from '../../api/workflow';
import { t } from '../../shared/i18n';
import { actionLabel, triggerLabel } from './labels';
import { appendPlaceholder, findStep, stepIds, uniqueId, updateStage, updateStep } from './model';
import { ValuePicker } from './ValuePicker';
import styles from './workflow.module.css';

export type Selection = { kind: 'trigger' } | { kind: 'stage'; index: number } | { kind: 'step'; id: string };

interface PanelProps {
  workflowId: string;
  definition: WorkflowDefinition;
  selection: Selection;
  problems: Problem[];
  onChange: (definition: WorkflowDefinition) => void;
  onSelect: (selection: Selection) => void;
}

const list = (v: string): string[] =>
  v
    .split(',')
    .map((x) => x.trim())
    .filter(Boolean);

const ON_UPDATE: TriggerType[] = ['record_updated', 'record_created_or_updated'];
const STARTED: TriggerType[] = ['manual', 'api'];

/** 오른쪽 설정 패널: 고른 트리거·단계·스텝의 설정 (P-13 §12) */
export function SettingsPanel(p: PanelProps) {
  const { selection } = p;
  return (
    <aside className={styles.panel} aria-label={t('workflow.designer.settings')}>
      {selection.kind === 'trigger' && <TriggerSettings {...p} />}
      {selection.kind === 'stage' && <StageSettings {...p} index={selection.index} />}
      {selection.kind === 'step' && <StepSettings {...p} id={selection.id} />}
      {p.problems.length > 0 && (
        <ul className={styles.error} aria-label={t('workflow.designer.problems')}>
          {p.problems.map((x) => (
            <li key={`${x.path}:${x.code}`}>
              <code>{x.path}</code> {x.message}
            </li>
          ))}
        </ul>
      )}
    </aside>
  );
}

// ---------------------------------------------------------------- 트리거

function TriggerSettings({ definition, onChange }: PanelProps) {
  const tr = definition.trigger;
  const set = (change: Partial<WorkflowTrigger>) => onChange({ ...definition, trigger: { ...tr, ...change } });
  const vars = definition.variables ?? [];
  const setVars = (variables: WorkflowVariable[]) => onChange({ ...definition, variables });
  return (
    <>
      <h2>{t('workflow.designer.trigger')}</h2>
      <label>
        {t('workflow.trigger.type')}
        <select value={tr.type} onChange={(e) => set({ type: e.target.value as TriggerType })}>
          {TRIGGER_TYPES.map((x) => (
            <option key={x} value={x}>
              {triggerLabel(x)}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t('workflow.field.table')}
        <input value={tr.table ?? ''} onChange={(e) => set({ table: e.target.value || undefined })} />
      </label>
      {tr.table && (
        <>
          <label>
            {t('workflow.trigger.condition')}
            <input
              value={tr.condition ?? ''}
              placeholder="active=true^priority=1"
              onChange={(e) => set({ condition: e.target.value || undefined })}
            />
          </label>
          <label className={styles.row}>
            <input type="checkbox" checked={tr.include_children ?? true} onChange={(e) => set({ include_children: e.target.checked })} />
            {t('workflow.trigger.includeChildren')}
          </label>
        </>
      )}
      {ON_UPDATE.includes(tr.type) && (
        <>
          <label>
            {t('workflow.trigger.frequency')}
            <select
              value={tr.frequency ?? 'on_match'}
              onChange={(e) =>
                set({
                  frequency: e.target.value as WorkflowTrigger['frequency'],
                })
              }
            >
              {FREQUENCIES.map((x) => (
                <option key={x} value={x}>
                  {t(`workflow.frequency.${x}`)}
                </option>
              ))}
            </select>
          </label>
          {tr.frequency === 'on_change' && (
            <label>
              {t('workflow.trigger.changeFields')}
              <input value={(tr.change_fields ?? []).join(', ')} onChange={(e) => set({ change_fields: list(e.target.value) })} />
            </label>
          )}
        </>
      )}
      {!STARTED.includes(tr.type) && (
        <label>
          {t('workflow.trigger.ifRunning')}
          <select
            value={tr.if_running ?? 'skip'}
            onChange={(e) =>
              set({
                if_running: e.target.value as WorkflowTrigger['if_running'],
              })
            }
          >
            {IF_RUNNING.map((x) => (
              <option key={x} value={x}>
                {t(`workflow.ifRunning.${x}`)}
              </option>
            ))}
          </select>
        </label>
      )}
      <label>
        {t('workflow.trigger.source')}
        <select value={tr.source ?? 'all'} onChange={(e) => set({ source: e.target.value as WorkflowTrigger['source'] })}>
          {SOURCES.map((x) => (
            <option key={x} value={x}>
              {t(`workflow.source.${x}`)}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t('workflow.trigger.roles')}
        <input value={(tr.roles ?? []).join(', ')} onChange={(e) => set({ roles: list(e.target.value) })} />
        <span className={styles.muted}>{STARTED.includes(tr.type) ? t('workflow.trigger.rolesStartHint') : t('workflow.trigger.rolesHint')}</span>
      </label>
      <h3>{t('workflow.variables')}</h3>
      {vars.map((v, i) => (
        <div key={i} className={styles.row}>
          <input
            aria-label={t('workflow.variable.name')}
            value={v.name}
            onChange={(e) => setVars(vars.map((x, j) => (j === i ? { ...x, name: e.target.value } : x)))}
          />
          <select
            aria-label={t('workflow.variable.type')}
            value={v.type}
            onChange={(e) => setVars(vars.map((x, j) => (j === i ? { ...x, type: e.target.value as WorkflowVariable['type'] } : x)))}
          >
            {VARIABLE_TYPES.map((x) => (
              <option key={x} value={x}>
                {x}
              </option>
            ))}
          </select>
          <label className={styles.row}>
            <input
              type="checkbox"
              checked={v.mandatory ?? false}
              onChange={(e) => setVars(vars.map((x, j) => (j === i ? { ...x, mandatory: e.target.checked } : x)))}
            />
            {t('workflow.variable.mandatory')}
          </label>
          <button type="button" aria-label={t('workflow.remove')} onClick={() => setVars(vars.filter((_, j) => j !== i))}>
            ×
          </button>
        </div>
      ))}
      <button
        type="button"
        onClick={() =>
          setVars([
            ...vars,
            {
              name: uniqueId(
                vars.map((v) => v.name),
                'var',
              ),
              type: 'string',
            },
          ])
        }
      >
        {t('workflow.variable.add')}
      </button>
    </>
  );
}

// ---------------------------------------------------------------- 단계

function StageSettings({ definition, onChange, index }: PanelProps & { index: number }) {
  const stage = definition.stages[index];
  if (!stage) return null;
  return (
    <>
      <h2>{t('workflow.designer.stage')}</h2>
      <label>
        {t('workflow.field.id')}
        <input value={stage.id} onChange={(e) => onChange(updateStage(definition, index, { id: e.target.value }))} />
      </label>
      <label>
        {t('workflow.field.label')}
        <input value={stage.label ?? ''} onChange={(e) => onChange(updateStage(definition, index, { label: e.target.value }))} />
      </label>
    </>
  );
}

// ---------------------------------------------------------------- 스텝

function StepSettings(p: PanelProps & { id: string }) {
  const step = findStep(p.definition, p.id);
  if (!step) return <p className={styles.muted}>{t('workflow.designer.nothingSelected')}</p>;
  const change = (fn: (s: Step) => Step) => p.onChange(updateStep(p.definition, p.id, fn));
  return (
    <>
      <h2>{t('workflow.designer.step')}</h2>
      <StepIdField
        key={step.id}
        id={step.id}
        taken={stepIds(p.definition).filter((x) => x !== step.id)}
        onRename={(id) => {
          p.onChange(updateStep(p.definition, p.id, (s) => ({ ...s, id })));
          p.onSelect({ kind: 'step', id });
        }}
      />
      {step.type === 'action' && <ActionSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'if' && <IfSettings {...p} step={step} change={change} />}
      {step.type === 'end' && (
        <label>
          {t('workflow.end.state')}
          <select
            value={step.state ?? 'completed'}
            onChange={(e) =>
              change((s) => ({
                ...(s as EndStep),
                state: e.target.value as EndStep['state'],
              }))
            }
          >
            <option value="completed">{t('workflow.run.completed')}</option>
            <option value="cancelled">{t('workflow.run.cancelled')}</option>
          </select>
        </label>
      )}
    </>
  );
}

/**
 * 스텝 id. 입력하는 동안에는 정의를 바꾸지 않고 Enter·포커스 이동 때 바꾼다: 입력 중에 다른 스텝과 같은 id를 거쳐 그 스텝이 선택되는 일을 막는다.
 * 비었거나 다른 스텝과 같으면 바꾸지 않는다.
 */
function StepIdField({ id, taken, onRename }: { id: string; taken: string[]; onRename: (id: string) => void }) {
  const [text, setText] = useState(id);
  const next = text.trim();
  const duplicate = next !== id && taken.includes(next);
  const commit = () => {
    if (!next || duplicate) {
      setText(id);
    } else if (next !== id) {
      onRename(next);
    }
  };
  return (
    <label>
      {t('workflow.field.id')}
      <input
        value={text}
        aria-invalid={duplicate || !next}
        onChange={(e) => setText(e.target.value)}
        onBlur={commit}
        onKeyDown={(e) => {
          if (e.key === 'Enter') commit();
          if (e.key === 'Escape') setText(id);
        }}
      />
      {duplicate && <span className={styles.error}>{t('workflow.designer.duplicateId', { id: next })}</span>}
    </label>
  );
}

interface StepProps<S extends Step> extends PanelProps {
  step: S;
  change: (fn: (s: Step) => Step) => void;
}

/** 값을 넣을 수 있는 입력 (값 선택기) */
function ValueInput({
  label,
  value,
  onChange,
  workflowId,
  definition,
  step,
}: {
  label: string;
  value: string | undefined;
  onChange: (v: string) => void;
  workflowId: string;
  definition: WorkflowDefinition;
  step: string;
}) {
  return (
    <div className={styles.row}>
      <input aria-label={label} placeholder={label} value={value ?? ''} onChange={(e) => onChange(e.target.value)} />
      <ValuePicker workflowId={workflowId} definition={definition} step={step} onPick={(path) => onChange(appendPlaceholder(value, path))} />
    </div>
  );
}

function ActionSettings({ step, change, workflowId, definition }: StepProps<ActionStep>) {
  const inputs = step.inputs ?? {};
  const setInputs = (patch: Partial<ActionStep['inputs']>) => change((s) => ({ ...(s as ActionStep), inputs: { ...inputs, ...patch } }));
  // 줄은 이 화면에만 둔다: 정의(객체)로 바로 바꾸면 같은 필드 이름의 줄이 합쳐져 값이 사라진다
  const [values, setRows] = useState<[string, string][]>(() => Object.entries(inputs.values ?? {}));
  const setValues = (rows: [string, string][]) => {
    setRows(rows);
    setInputs({ values: Object.fromEntries(rows.filter(([field]) => field.trim())) });
  };
  const duplicates = new Set(values.map(([f]) => f).filter((f, i, all) => f && all.indexOf(f) !== i));
  const lookup = step.action === 'lookup_record' || step.action === 'lookup_records';
  const target = step.action === 'update_record' || step.action === 'delete_record';
  const picker = { workflowId, definition, step: step.id };
  return (
    <>
      <label>
        {t('workflow.field.action')}
        <select
          value={step.action}
          onChange={(e) =>
            change((s) => ({
              ...(s as ActionStep),
              action: e.target.value as ActionName,
            }))
          }
        >
          {ACTIONS.map((a) => (
            <option key={a} value={a}>
              {actionLabel(a)}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t('workflow.field.table')}
        <input value={inputs.table ?? ''} onChange={(e) => setInputs({ table: e.target.value || undefined })} />
        {target && <span className={styles.muted}>{t('workflow.action.targetHint')}</span>}
      </label>
      {target && (
        <ValueInput label={t('workflow.action.sysId')} value={inputs.sys_id} onChange={(v) => setInputs({ sys_id: v || undefined })} {...picker} />
      )}
      {lookup && (
        <ValueInput label={t('workflow.action.query')} value={inputs.query} onChange={(v) => setInputs({ query: v || undefined })} {...picker} />
      )}
      {step.action === 'lookup_records' && (
        <label>
          {t('workflow.action.limit')}
          <input
            type="number"
            min={1}
            max={500}
            value={inputs.limit ?? ''}
            onChange={(e) =>
              setInputs({
                limit: e.target.value ? Number(e.target.value) : undefined,
              })
            }
          />
        </label>
      )}
      {(step.action === 'create_record' || step.action === 'update_record') && (
        <fieldset>
          <legend>{t('workflow.action.values')}</legend>
          {values.map(([field, value], i) => (
            <div key={i} className={styles.row}>
              <input
                aria-label={t('workflow.action.field')}
                placeholder={t('workflow.action.field')}
                value={field}
                onChange={(e) => setValues(values.map((r, j) => (j === i ? [e.target.value, r[1]] : r)))}
              />
              <ValueInput
                label={t('workflow.action.value')}
                value={value}
                onChange={(v) => setValues(values.map((r, j) => (j === i ? [r[0], v] : r)))}
                {...picker}
              />
              <button type="button" aria-label={t('workflow.remove')} onClick={() => setValues(values.filter((_, j) => j !== i))}>
                ×
              </button>
            </div>
          ))}
          {duplicates.size > 0 && <p className={styles.error}>{t('workflow.action.duplicateField', { fields: [...duplicates].join(', ') })}</p>}
          <button
            type="button"
            onClick={() =>
              setValues([
                ...values,
                [
                  uniqueId(
                    values.map(([f]) => f),
                    'field',
                  ),
                  '',
                ],
              ])
            }
          >
            {t('workflow.action.addValue')}
          </button>
        </fieldset>
      )}
      <label className={styles.row}>
        <input
          type="checkbox"
          checked={step.run_as_system ?? false}
          onChange={(e) =>
            change((s) => ({
              ...(s as ActionStep),
              run_as_system: e.target.checked,
            }))
          }
        />
        {t('workflow.action.runAsSystem')}
      </label>
    </>
  );
}

function IfSettings({ step, change, workflowId, definition }: StepProps<IfStep>) {
  const setBranches = (branches: Branch[]) => change((s) => ({ ...(s as IfStep), branches }));
  const setBranch = (i: number, patch: Partial<Branch>) => setBranches(step.branches.map((b, j) => (j === i ? { ...b, ...patch } : b)));
  const picker = { workflowId, definition, step: step.id };
  return (
    <>
      {step.branches.map((b, i) => {
        const conds = b.conditions ?? [];
        const setConds = (c: Comparison[]) => setBranch(i, { conditions: c });
        const byRecord = b.record_condition !== undefined;
        return (
          <fieldset key={i}>
            <legend>{t('workflow.if.branch', { n: i + 1 })}</legend>
            <label className={styles.row}>
              <input
                type="checkbox"
                checked={byRecord}
                onChange={(e) =>
                  setBranch(
                    i,
                    e.target.checked
                      ? { record_condition: '', conditions: undefined }
                      : {
                          record_condition: undefined,
                          conditions: [{ value: '', operator: '=', compare: '' }],
                        },
                  )
                }
              />
              {t('workflow.if.byRecord')}
            </label>
            {byRecord ? (
              <ValueInput
                label={t('workflow.if.recordCondition')}
                value={b.record_condition}
                onChange={(v) => setBranch(i, { record_condition: v })}
                {...picker}
              />
            ) : (
              <>
                <label>
                  {t('workflow.if.match')}
                  <select value={b.match ?? 'all'} onChange={(e) => setBranch(i, { match: e.target.value as Branch['match'] })}>
                    <option value="all">{t('workflow.if.all')}</option>
                    <option value="any">{t('workflow.if.any')}</option>
                  </select>
                </label>
                {conds.map((c, j) => (
                  <div key={j} className={styles.row}>
                    <ValueInput
                      label={t('workflow.if.value')}
                      value={c.value}
                      onChange={(v) => setConds(conds.map((x, k) => (k === j ? { ...x, value: v } : x)))}
                      {...picker}
                    />
                    <select
                      aria-label={t('workflow.if.operator')}
                      value={c.operator}
                      onChange={(e) =>
                        setConds(
                          conds.map((x, k) =>
                            k === j
                              ? {
                                  ...x,
                                  operator: e.target.value as Comparison['operator'],
                                }
                              : x,
                          ),
                        )
                      }
                    >
                      {OPERATORS.map((o) => (
                        <option key={o} value={o}>
                          {o}
                        </option>
                      ))}
                    </select>
                    {c.operator !== 'empty' && c.operator !== 'not_empty' && (
                      <ValueInput
                        label={t('workflow.if.compare')}
                        value={c.compare}
                        onChange={(v) => setConds(conds.map((x, k) => (k === j ? { ...x, compare: v } : x)))}
                        {...picker}
                      />
                    )}
                    <button type="button" aria-label={t('workflow.remove')} onClick={() => setConds(conds.filter((_, k) => k !== j))}>
                      ×
                    </button>
                  </div>
                ))}
                <button type="button" onClick={() => setConds([...conds, { value: '', operator: '=', compare: '' }])}>
                  {t('workflow.if.addCondition')}
                </button>
              </>
            )}
            {step.branches.length > 1 && (
              <button type="button" onClick={() => setBranches(step.branches.filter((_, j) => j !== i))}>
                {t('workflow.if.removeBranch')}
              </button>
            )}
          </fieldset>
        );
      })}
      <button
        type="button"
        onClick={() =>
          setBranches([
            ...step.branches,
            {
              match: 'all',
              conditions: [{ value: '', operator: '=', compare: '' }],
              steps: [],
            },
          ])
        }
      >
        {t('workflow.if.addBranch')}
      </button>
    </>
  );
}
