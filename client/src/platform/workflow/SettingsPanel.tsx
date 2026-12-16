import { useQuery } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { queryValues } from '../../api/table';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { CodeEditorField } from '../fields/CodeEditorField';
import type { FieldInfo } from '../../api/ui';
import {
  ACTIONS,
  FREQUENCIES,
  IF_RUNNING,
  OPERATORS,
  SOURCES,
  TRIGGER_TYPES,
  VARIABLE_TYPES,
  APPROVAL_RESULTS,
  ASSIGNEE_TYPES,
  ERROR_MODES,
  LOG_LEVELS,
  PICKS,
  type ErrorPolicy,
  type ForEachStep,
  SCHEDULE_TYPES,
  type TriggerSchedule,
  type ParallelStep,
  type SubTasksStep,
  type TaskDue,
  DUE_ACTIONS,
  type SubflowStep,
  type SwitchStep,
  type UntilStep,
  type WaitMode,
  type WaitStep,
  WAIT_MODES,
  type ActionName,
  type ActionStep,
  type ApprovalResultName,
  type ApprovalResultStep,
  type ApprovalStep,
  type Assignee,
  type AssigneeType,
  type GoToStageStep,
  type TaskOutcome,
  type UserTaskStep,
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
  actionKeys,
  fetchActions,
  type ActionInput,
  type ActionOutput,
  type CustomActionStep,
} from '../../api/workflow';
import { t, type MessageKey } from '../../shared/i18n';
import { actionLabel, triggerLabel } from './labels';
import { appendPlaceholder, findStep, stepIds, uniqueId, updateStage, updateStep } from './model';
import { ValuePicker } from './ValuePicker';
import { useDesignerTarget } from './designerTarget';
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
/** 사용자의 저장·시작이 아닌 트리거: 저장 경로·Role로 좁히지 않는다 */
const NOT_BY_USER: TriggerType[] = ['scheduled', 'event', 'subflow', 'sla'];

/** 오른쪽 설정 패널: 고른 트리거·단계·스텝의 설정 (P-13 §12) */
export function SettingsPanel(p: PanelProps) {
  const { selection } = p;
  const target = useDesignerTarget();
  return (
    <aside className={styles.panel} aria-label={t('workflow.designer.settings')}>
      {selection.kind === 'trigger' && (target === 'action' ? <ActionIoSettings {...p} /> : <TriggerSettings {...p} />)}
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
        <select
          value={tr.type}
          onChange={(e) => {
            const type = e.target.value as TriggerType;
            set({
              type,
              schedule: type === 'scheduled' ? (tr.schedule ?? { type: 'daily', run_time: '09:00' }) : undefined,
              event: type === 'event' ? tr.event : undefined,
              sla: type === 'sla' ? tr.sla : undefined,
              at: type === 'sla' ? tr.at : undefined,
            });
          }}
        >
          {TRIGGER_TYPES.map((x) => (
            <option key={x} value={x}>
              {triggerLabel(x)}
            </option>
          ))}
        </select>
      </label>
      {tr.type === 'scheduled' && <ScheduleFields value={tr.schedule ?? { type: 'daily' }} onChange={(schedule) => set({ schedule })} />}
      {tr.type === 'event' && (
        <NameInput label={t('workflow.trigger.eventName')} table="sysevent_register" value={tr.event} onChange={(event) => set({ event: event || undefined })} />
      )}
      {tr.type === 'sla' && <SlaFields value={tr} onChange={set} />}
      <label>
        {t('workflow.field.table')}
        <input value={tr.table ?? ''} readOnly={tr.type === 'sla'} onChange={(e) => set({ table: e.target.value || undefined })} />
        {tr.type === 'scheduled' && <span className={styles.muted}>{t('workflow.trigger.scheduledTableHint')}</span>}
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
      {tr.type === 'subflow' && (
        <label>
          {t('workflow.trigger.outputs')}
          <input value={(tr.outputs ?? []).join(', ')} onChange={(e) => set({ outputs: list(e.target.value) })} />
          <span className={styles.muted}>{t('workflow.trigger.outputsHint')}</span>
        </label>
      )}
      {!STARTED.includes(tr.type) && tr.type !== 'subflow' && (tr.type !== 'scheduled' || !!tr.table) && (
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
      {!NOT_BY_USER.includes(tr.type) && (
        <>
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
        </>
      )}
      {tr.type === 'scheduled' && <span className={styles.muted}>{t('workflow.trigger.runAsHint')}</span>}
      {tr.type === 'sla' && <span className={styles.muted}>{t('workflow.trigger.slaRunAsHint')}</span>}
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
      {tr.table && (
        <>
          <label>
            {t('workflow.trigger.protectedFields')}
            <input
              value={(definition.protected_fields ?? []).join(', ')}
              onChange={(e) => {
                const fields = list(e.target.value);
                onChange({ ...definition, protected_fields: fields.length ? fields : undefined });
              }}
            />
          </label>
          <span className={styles.muted}>{t('workflow.trigger.protectedFieldsHint')}</span>
        </>
      )}
    </>
  );
}

/** SLA 정의와 기준점. 테이블은 정의의 테이블로 정해진다 (P-16 §7) */
function SlaFields({ value, onChange }: { value: WorkflowTrigger; onChange: (change: Partial<WorkflowTrigger>) => void }) {
  const query = useQuery({
    queryKey: ['table', 'sys_sla', 'active=true', ['name', 'table_name', 'thresholds']],
    queryFn: () =>
      queryValues('sys_sla', { query: 'active=true^ORDERBYname', fields: ['name', 'table_name', 'thresholds'], limit: 200 }),
    staleTime: 60_000,
  });
  const definitions = (query.data?.rows ?? []).map((r) => ({
    name: String(r.name),
    table: String(r.table_name),
    points: checkpoints(r.thresholds),
  }));
  const chosen = definitions.find((d) => d.name === value.sla);
  const points = chosen?.points ?? [];
  return (
    <>
      <label>
        {t('workflow.trigger.slaName')}
        <select
          value={value.sla ?? ''}
          onChange={(e) => {
            const d = definitions.find((x) => x.name === e.target.value);
            onChange({ sla: d?.name, table: d?.table, at: d?.points.includes(value.at ?? 0) ? value.at : d ? 100 : undefined });
          }}
        >
          <option value="" />
          {definitions.map((d) => (
            <option key={d.name} value={d.name}>
              {d.name}
            </option>
          ))}
          {value.sla && !chosen && <option value={value.sla}>{query.isPending ? value.sla : t('workflow.trigger.slaMissing', { name: value.sla })}</option>}
        </select>
      </label>
      <label>
        {t('workflow.trigger.slaAt')}
        <select value={value.at ?? ''} onChange={(e) => onChange({ at: e.target.value ? Number(e.target.value) : undefined })}>
          <option value="" />
          {points.map((p) => (
            <option key={p} value={p}>
              {p >= 100 ? t('workflow.trigger.slaBreached', { percent: p }) : `${p}%`}
            </option>
          ))}
          {value.at !== undefined && !points.includes(value.at) && <option value={value.at}>{`${value.at}%`}</option>}
        </select>
        <span className={styles.muted}>{t('workflow.trigger.slaHint')}</span>
      </label>
    </>
  );
}

/** "50, 75" → [50, 75, 100]. 초과(100)는 정의에 없어도 있다 */
function checkpoints(thresholds: unknown): number[] {
  const given = list(typeof thresholds === 'string' ? thresholds : '')
    .map(Number)
    .filter((n) => n > 0);
  return [...new Set([...given, 100])].sort((a, b) => a - b);
}

// ---------------------------------------------------------------- 단계

function StageSettings({ definition, onChange, index, workflowId }: PanelProps & { index: number }) {
  const stage = definition.stages[index];
  if (!stage) return null;
  const first = stage.steps[0]?.id ?? '';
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
      {definition.trigger.table && (
        <ValuesEditor
          key={`stage-${index}`}
          legend={t('workflow.stage.enterValues')}
          values={stage.enter_values}
          onChange={(v) => onChange(updateStage(definition, index, { enter_values: v }))}
          picker={{ workflowId, definition, step: first }}
        />
      )}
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
      {step.type === 'user_task' && <UserTaskSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'approval' && <ApprovalSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'try' && <p className={styles.muted}>{t('workflow.try.hint')}</p>}
      {step.type === 'switch' && <SwitchSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'for_each' && <ForEachSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'until' && <UntilSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'wait' && <WaitSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'parallel' && <ParallelSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'subflow' && <SubflowSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'sub_tasks' && <SubTasksSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'custom_action' && <CustomActionSettings key={step.id} {...p} step={step} change={change} />}
      {step.type === 'go_to_stage' && (
        <StageSelect
          label={t('workflow.goToStage.stage')}
          definition={p.definition}
          value={step.stage}
          required
          onChange={(stage) => change((s) => ({ ...(s as GoToStageStep), stage: stage ?? '' }))}
        />
      )}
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
  step: string | null;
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
  const lookup = step.action === 'lookup_record' || step.action === 'lookup_records';
  const target = step.action === 'update_record' || step.action === 'delete_record';
  const record = lookup || target || step.action === 'create_record';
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
      {record && (
        <label>
          {t('workflow.field.table')}
          <input value={inputs.table ?? ''} onChange={(e) => setInputs({ table: e.target.value || undefined })} />
          {target && <span className={styles.muted}>{t('workflow.action.targetHint')}</span>}
        </label>
      )}
      {target && (
        <ValueInput label={t('workflow.action.sysId')} value={inputs.sys_id} onChange={(v) => setInputs({ sys_id: v || undefined })} {...picker} />
      )}
      {lookup && (
        <ValueInput
          label={t('workflow.action.query')}
          value={typeof inputs.query === 'string' ? inputs.query : undefined}
          onChange={(v) => setInputs({ query: v || undefined })}
          {...picker}
        />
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
        <ValuesEditor legend={t('workflow.action.values')} values={inputs.values} onChange={(v) => setInputs({ values: v ?? {} })} picker={picker} />
      )}
      {step.action === 'script' && <ScriptInputs inputs={inputs} setInputs={setInputs} picker={picker} />}
      {step.action === 'rest' && <RestInputs inputs={inputs} setInputs={setInputs} picker={picker} />}
      {step.action === 'send_notification' && <NotificationInputs inputs={inputs} setInputs={setInputs} picker={picker} />}
      {step.action === 'fire_event' && (
        <>
          <NameInput label={t('workflow.action.event')} table="sysevent_register" value={inputs.event} onChange={(event) => setInputs({ event })} />
          <ValueInput label={t('workflow.action.parm1')} value={inputs.parm1} onChange={(v) => setInputs({ parm1: v || undefined })} {...picker} />
          <ValueInput label={t('workflow.action.parm2')} value={inputs.parm2} onChange={(v) => setInputs({ parm2: v || undefined })} {...picker} />
        </>
      )}
      {step.action === 'set_variable' && (
        <ValuesEditor
          legend={t('workflow.action.variables')}
          keyLabel={t('workflow.action.variable')}
          values={inputs.values}
          onChange={(v) => setInputs({ values: v ?? {} })}
          picker={picker}
        />
      )}
      {step.action === 'log' && (
        <>
          <label>
            {t('workflow.action.level')}
            <select value={inputs.level ?? 'info'} onChange={(e) => setInputs({ level: e.target.value as (typeof LOG_LEVELS)[number] })}>
              {LOG_LEVELS.map((l) => (
                <option key={l} value={l}>
                  {l}
                </option>
              ))}
            </select>
          </label>
          <ValueInput label={t('workflow.action.message')} value={inputs.message} onChange={(v) => setInputs({ message: v })} {...picker} />
        </>
      )}
      {step.action === 'assign' && (
        <>
          <AssigneeEditor
            legend={t('workflow.assignee.legend')}
            value={inputs.assignee}
            onChange={(assignee) => setInputs({ assignee })}
            task
            noManual
            picker={picker}
          />
          <label>
            {t('workflow.action.userField')}
            <input placeholder="assigned_to" value={inputs.user_field ?? ''} onChange={(e) => setInputs({ user_field: e.target.value || undefined })} />
          </label>
          <label>
            {t('workflow.action.groupField')}
            <input
              placeholder="assignment_group"
              value={inputs.group_field ?? ''}
              onChange={(e) => setInputs({ group_field: e.target.value || undefined })}
            />
          </label>
        </>
      )}
      <ErrorPolicyEditor
        value={step.on_error}
        rest={step.action === 'rest'}
        onChange={(on_error) => change((s) => ({ ...(s as ActionStep), on_error }))}
      />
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
      {step.branches.map((b, i) => (
        <fieldset key={i}>
          <legend>{t('workflow.if.branch', { n: i + 1 })}</legend>
          <ConditionFields value={b} onChange={(patch) => setBranch(i, patch)} picker={picker} />
          {step.branches.length > 1 && (
            <button type="button" onClick={() => setBranches(step.branches.filter((_, j) => j !== i))}>
              {t('workflow.if.removeBranch')}
            </button>
          )}
        </fieldset>
      ))}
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

type ConditionValue = Pick<Branch, 'match' | 'conditions' | 'record_condition'>;

/** if 가지·until의 조건: 값 비교 또는 대상 레코드 조건 */
function ConditionFields({ value: b, onChange, picker }: { value: ConditionValue; onChange: (patch: ConditionValue) => void; picker: Picker }) {
  const conds = b.conditions ?? [];
  const setConds = (c: Comparison[]) => onChange({ conditions: c });
  const byRecord = b.record_condition !== undefined;
  return (
    <>
      <label className={styles.row}>
        <input
          type="checkbox"
          checked={byRecord}
          onChange={(e) =>
            onChange(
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
        <ValueInput label={t('workflow.if.recordCondition')} value={b.record_condition} onChange={(v) => onChange({ record_condition: v })} {...picker} />
      ) : (
        <>
          <label>
            {t('workflow.if.match')}
            <select value={b.match ?? 'all'} onChange={(e) => onChange({ match: e.target.value as Branch['match'] })}>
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
                onChange={(e) => setConds(conds.map((x, k) => (k === j ? { ...x, operator: e.target.value as Comparison['operator'] } : x)))}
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
    </>
  );
}

function SwitchSettings({ step, change, workflowId, definition }: StepProps<SwitchStep>) {
  const set = (patch: Partial<SwitchStep>) => change((s) => ({ ...(s as SwitchStep), ...patch }));
  const picker = { workflowId, definition, step: step.id };
  return (
    <>
      <ValueInput label={t('workflow.switch.value')} value={step.value} onChange={(value) => set({ value })} {...picker} />
      <fieldset>
        <legend>{t('workflow.switch.cases')}</legend>
        {step.cases.map((c, i) => (
          <div key={i} className={styles.row}>
            <input
              aria-label={t('workflow.switch.equals', { n: i + 1 })}
              placeholder={t('workflow.switch.equals', { n: i + 1 })}
              value={c.equals}
              onChange={(e) => set({ cases: step.cases.map((x, j) => (j === i ? { ...x, equals: e.target.value } : x)) })}
            />
            {step.cases.length > 1 && (
              <button
                type="button"
                aria-label={t('workflow.switch.removeCase', { n: i + 1 })}
                onClick={() => set({ cases: step.cases.filter((_, j) => j !== i) })}
              >
                ×
              </button>
            )}
          </div>
        ))}
        <button type="button" onClick={() => set({ cases: [...step.cases, { equals: '', steps: [] }] })}>
          {t('workflow.switch.addCase')}
        </button>
      </fieldset>
      <span className={styles.muted}>{t('workflow.switch.hint')}</span>
    </>
  );
}

function ForEachSettings({ step, change, workflowId, definition }: StepProps<ForEachStep>) {
  return (
    <>
      <ValueInput
        label={t('workflow.loop.items')}
        value={step.items}
        onChange={(items) => change((s) => ({ ...(s as ForEachStep), items }))}
        workflowId={workflowId}
        definition={definition}
        step={step.id}
      />
      <span className={styles.muted}>{t('workflow.loop.itemsHint', { id: step.id })}</span>
    </>
  );
}

function UntilSettings({ step, change, workflowId, definition }: StepProps<UntilStep>) {
  return (
    <fieldset>
      <legend>{t('workflow.loop.untilCondition')}</legend>
      {/* 조건은 본문을 마친 뒤 본다: 본문의 값과 이 스텝의 count를 쓸 수 있다 */}
      <ConditionFields
        value={step}
        onChange={(patch) => change((s) => ({ ...(s as UntilStep), ...patch }))}
        picker={{ workflowId, definition, step: null }}
      />
      <span className={styles.muted}>{t('workflow.loop.untilHint', { id: step.id })}</span>
    </fieldset>
  );
}

const SCHEDULE_LABELS: Record<TriggerSchedule['type'], MessageKey> = {
  daily: 'workflow.schedule.daily',
  weekly: 'workflow.schedule.weekly',
  monthly: 'workflow.schedule.monthly',
  interval: 'workflow.schedule.interval',
  once: 'workflow.schedule.once',
};

/** 예약 트리거 일정 (P-12 예약 작업과 같은 값) */
function ScheduleFields({ value, onChange }: { value: TriggerSchedule; onChange: (v: TriggerSchedule) => void }) {
  const set = (patch: Partial<TriggerSchedule>) => onChange({ ...value, ...patch });
  const number = (v: string) => (v ? Number(v) : undefined);
  const timed = value.type === 'daily' || value.type === 'weekly' || value.type === 'monthly';
  return (
    <fieldset>
      <legend>{t('workflow.schedule.title')}</legend>
      <label>
        {t('workflow.schedule.type')}
        <select value={value.type} onChange={(e) => onChange({ type: e.target.value as TriggerSchedule['type'], time_zone: value.time_zone })}>
          {SCHEDULE_TYPES.map((x) => (
            <option key={x} value={x}>
              {t(SCHEDULE_LABELS[x])}
            </option>
          ))}
        </select>
      </label>
      {value.type === 'weekly' && (
        <label>
          {t('workflow.schedule.daysOfWeek')}
          <input value={value.days_of_week ?? ''} placeholder="1,3,5" onChange={(e) => set({ days_of_week: e.target.value || undefined })} />
          <span className={styles.muted}>{t('workflow.schedule.daysOfWeekHint')}</span>
        </label>
      )}
      {value.type === 'monthly' && (
        <label>
          {t('workflow.schedule.dayOfMonth')}
          <input type="number" min={1} max={31} value={value.day_of_month ?? ''} onChange={(e) => set({ day_of_month: number(e.target.value) })} />
        </label>
      )}
      {timed && (
        <label>
          {t('workflow.schedule.runTime')}
          <input value={value.run_time ?? ''} placeholder="09:00" onChange={(e) => set({ run_time: e.target.value || undefined })} />
        </label>
      )}
      {value.type === 'interval' && (
        <label>
          {t('workflow.schedule.intervalMinutes')}
          <input type="number" min={5} value={value.interval_minutes ?? ''} onChange={(e) => set({ interval_minutes: number(e.target.value) })} />
        </label>
      )}
      {value.type === 'once' && (
        <label>
          {t('workflow.schedule.runAt')}
          <input value={value.run_at ?? ''} placeholder="2027-01-01T09:00:00+09:00" onChange={(e) => set({ run_at: e.target.value || undefined })} />
        </label>
      )}
      <label>
        {t('workflow.schedule.timeZone')}
        <input value={value.time_zone ?? ''} placeholder="Asia/Seoul" onChange={(e) => set({ time_zone: e.target.value || undefined })} />
        <span className={styles.muted}>{t('workflow.schedule.timeZoneHint')}</span>
      </label>
    </fieldset>
  );
}

const DUE_LABELS: Record<TaskDue['action'], MessageKey> = {
  notify: 'workflow.due.notify',
  reassign: 'workflow.due.reassign',
  go_to_stage: 'workflow.due.goToStage',
};

/** 작업 기한 (없으면 기한 없음) */
function DueFields({
  value,
  definition,
  onChange,
}: {
  value: TaskDue | undefined;
  definition: WorkflowDefinition;
  onChange: (v: TaskDue | undefined) => void;
}) {
  const set = (patch: Partial<TaskDue>) => onChange({ action: 'notify', ...value, ...patch });
  const byField = value?.field !== undefined;
  return (
    <fieldset>
      <legend>{t('workflow.due.title')}</legend>
      <label className={styles.row}>
        <input type="checkbox" checked={!!value} onChange={(e) => onChange(e.target.checked ? { after_hours: 24, action: 'notify' } : undefined)} />
        {t('workflow.due.enabled')}
      </label>
      {value && (
        <>
          <label>
            {t('workflow.due.from')}
            <select
              value={byField ? 'field' : 'hours'}
              onChange={(e) =>
                onChange({ ...value, after_hours: e.target.value === 'hours' ? 24 : undefined, calendar: undefined, field: e.target.value === 'field' ? '' : undefined })
              }
            >
              <option value="hours">{t('workflow.due.afterHours')}</option>
              <option value="field">{t('workflow.due.field')}</option>
            </select>
          </label>
          {byField ? (
            <label>
              {t('workflow.wait.dateField')}
              <input value={value.field ?? ''} onChange={(e) => set({ field: e.target.value })} />
            </label>
          ) : (
            <label>
              {t('workflow.due.hours')}
              <input
                type="number"
                min={1}
                value={value.after_hours ?? ''}
                onChange={(e) => set({ after_hours: e.target.value ? Number(e.target.value) : undefined })}
              />
            </label>
          )}
          {!byField && <CalendarSelect value={value.calendar} onChange={(calendar) => set({ calendar })} />}
          <label>
            {t('workflow.due.action')}
            <select
              value={value.action}
              onChange={(e) =>
                onChange({ after_hours: value.after_hours, calendar: value.calendar, field: value.field, action: e.target.value as TaskDue['action'] })
              }
            >
              {DUE_ACTIONS.map((a) => (
                <option key={a} value={a}>
                  {t(DUE_LABELS[a])}
                </option>
              ))}
            </select>
          </label>
          {value.action === 'notify' && (
            <NameInput
              label={t('workflow.notify.notification')}
              table="sysevent_email_action"
              query="send_when=called"
              value={value.notification}
              onChange={(notification) => set({ notification: notification || undefined })}
            />
          )}
          {value.action === 'reassign' && (
            <AssigneeEditor
              legend={t('workflow.due.newAssignee')}
              value={value.assignee ?? { type: 'group', value: '', fallback_group: '' }}
              onChange={(assignee) => set({ assignee })}
              task
            />
          )}
          {value.action === 'go_to_stage' && (
            <StageSelect
              label={t('workflow.goToStage.stage')}
              definition={definition}
              value={value.stage}
              required
              onChange={(stage) => set({ stage })}
            />
          )}
          <span className={styles.muted}>{t('workflow.due.hint')}</span>
        </>
      )}
    </fieldset>
  );
}

function SubTasksSettings({ step, change, workflowId, definition }: StepProps<SubTasksStep>) {
  const set = (patch: Partial<SubTasksStep>) => change((s) => ({ ...(s as SubTasksStep), ...patch }));
  const picker = { workflowId, definition, step: step.id };
  return (
    <>
      <label>
        {t('workflow.field.table')}
        <input value={step.table} onChange={(e) => set({ table: e.target.value })} />
      </label>
      <label>
        {t('workflow.subTasks.parentField')}
        <input value={step.parent_field ?? ''} onChange={(e) => set({ parent_field: e.target.value || undefined })} />
      </label>
      {step.records.map((r, i) => (
        <div key={i}>
          <ValuesEditor
            legend={t('workflow.subTasks.record', { n: i + 1 })}
            values={r.values}
            onChange={(values) => set({ records: step.records.map((x, j) => (j === i ? { values: values ?? {} } : x)) })}
            picker={picker}
          />
          <button
            type="button"
            disabled={step.records.length <= 1}
            aria-label={t('workflow.subTasks.removeRecord', { n: i + 1 })}
            onClick={() => set({ records: step.records.filter((_, j) => j !== i) })}
          >
            ×
          </button>
        </div>
      ))}
      <button type="button" disabled={step.records.length >= 50} onClick={() => set({ records: [...step.records, { values: {} }] })}>
        {t('workflow.subTasks.addRecord')}
      </button>
      <label>
        {t('workflow.subTasks.completeWhen')}
        <input placeholder="state=closed" value={step.complete_when} onChange={(e) => set({ complete_when: e.target.value })} />
      </label>
      <label>
        {t('workflow.parallel.mode')}
        <select value={step.mode ?? 'all'} onChange={(e) => set({ mode: e.target.value as 'all' | 'any' })}>
          <option value="all">{t('workflow.subTasks.all')}</option>
          <option value="any">{t('workflow.subTasks.any')}</option>
        </select>
      </label>
      <span className={styles.muted}>{t('workflow.subTasks.hint', { id: step.id })}</span>
    </>
  );
}

function ParallelSettings({ step, change }: StepProps<ParallelStep>) {
  const set = (patch: Partial<ParallelStep>) => change((s) => ({ ...(s as ParallelStep), ...patch }));
  return (
    <>
      <label>
        {t('workflow.parallel.mode')}
        <select value={step.mode ?? 'all'} onChange={(e) => set({ mode: e.target.value as 'all' | 'any' })}>
          <option value="all">{t('workflow.parallel.all')}</option>
          <option value="any">{t('workflow.parallel.any')}</option>
        </select>
      </label>
      <fieldset>
        <legend>{t('workflow.parallel.branches')}</legend>
        {step.branches.map((_, i) => (
          <div key={i} className={styles.row}>
            <span>{t('workflow.parallel.branch', { n: i + 1 })}</span>
            <button
              type="button"
              disabled={step.branches.length <= 2}
              aria-label={t('workflow.parallel.removeBranch', { n: i + 1 })}
              onClick={() => set({ branches: step.branches.filter((_, j) => j !== i) })}
            >
              ×
            </button>
          </div>
        ))}
        <button type="button" disabled={step.branches.length >= 10} onClick={() => set({ branches: [...step.branches, { steps: [] }] })}>
          {t('workflow.parallel.addBranch')}
        </button>
      </fieldset>
      <span className={styles.muted}>{t('workflow.parallel.hint', { id: step.id })}</span>
    </>
  );
}

function SubflowSettings({ step, change, workflowId, definition }: StepProps<SubflowStep>) {
  const set = (patch: Partial<SubflowStep>) => change((s) => ({ ...(s as SubflowStep), ...patch }));
  return (
    <>
      <NameInput label={t('workflow.subflow.workflow')} table="sys_workflow" value={step.workflow} onChange={(workflow) => set({ workflow })} />
      <ValuesEditor
        legend={t('workflow.subflow.inputs')}
        keyLabel={t('workflow.action.variable')}
        values={step.inputs}
        onChange={(v) => set({ inputs: v ?? {} })}
        picker={{ workflowId, definition, step: step.id }}
      />
      <span className={styles.muted}>{t('workflow.subflow.hint', { id: step.id })}</span>
    </>
  );
}

// ---------------------------------------------------------------- 사용자 정의 액션 (M8.4d-4)

/** 워크플로우의 custom_action 스텝: 게시한 액션을 고르면 그 입력 칸이 생긴다. 출력은 값 선택기에 나온다 */
function CustomActionSettings({ step, change, workflowId, definition }: StepProps<CustomActionStep>) {
  const set = (patch: Partial<CustomActionStep>) => change((s) => ({ ...(s as CustomActionStep), ...patch }));
  const actions = useQuery({ queryKey: actionKeys.list, queryFn: fetchActions, staleTime: 30_000 });
  const published = (actions.data ?? []).filter((a) => a.active && a.version);
  const chosen = published.find((a) => a.name === step.action);
  const inputs = step.inputs ?? {};
  const setInput = (name: string, v: string) => set({ inputs: Object.fromEntries(Object.entries({ ...inputs, [name]: v }).filter(([, x]) => x)) });
  return (
    <>
      <label>
        {t('workflow.customAction.action')}
        <select value={step.action} onChange={(e) => set({ action: e.target.value, inputs: {} })}>
          <option value="">{t('workflow.customAction.choose')}</option>
          {step.action && !chosen && <option value={step.action}>{step.action}</option>}
          {published.map((a) => (
            <option key={a.sys_id} value={a.name}>
              {a.label ? `${a.label} (${a.name})` : a.name}
            </option>
          ))}
        </select>
      </label>
      {actions.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {chosen && (
        <fieldset>
          <legend>{t('workflow.customAction.inputs')}</legend>
          {chosen.inputs.length === 0 && <p className={styles.muted}>{t('workflow.customAction.noInputs')}</p>}
          {chosen.inputs.map((i) => (
            <ValueInput
              key={i.name}
              label={i.mandatory ? `${i.name} *` : i.name}
              value={inputs[i.name]}
              onChange={(v) => setInput(i.name, v)}
              workflowId={workflowId}
              definition={definition}
              step={step.id}
            />
          ))}
          <span className={styles.muted}>
            {t('workflow.customAction.hint', { id: step.id, version: chosen.version ?? 0, outputs: chosen.outputs.map((o) => o.path).join(', ') || '-' })}
          </span>
        </fieldset>
      )}
    </>
  );
}

/** 액션 편집 화면의 위 카드: 입력(이름·라벨·타입·필수·기본값·선택값)과 출력(이름·라벨·타입·값) */
function ActionIoSettings({ definition, onChange, workflowId }: PanelProps) {
  const io = definition.action ?? { inputs: [], outputs: [] };
  const setIo = (patch: Partial<typeof io>) => onChange({ ...definition, action: { ...io, ...patch } });
  const setInput = (i: number, patch: Partial<ActionInput>) => setIo({ inputs: io.inputs.map((x, j) => (j === i ? { ...x, ...patch } : x)) });
  const setOutput = (i: number, patch: Partial<ActionOutput>) => setIo({ outputs: io.outputs.map((x, j) => (j === i ? { ...x, ...patch } : x)) });
  return (
    <>
      <h2>{t('workflow.actionDesigner.io')}</h2>
      {io.inputs.map((input, i) => (
        <fieldset key={i} aria-label={t('workflow.actionDesigner.input', { n: i + 1 })}>
          <legend>{t('workflow.actionDesigner.input', { n: i + 1 })}</legend>
          <div className={styles.row}>
            <label>
              {t('workflow.variable.name')}
              <input value={input.name} onChange={(e) => setInput(i, { name: e.target.value })} />
            </label>
            <label>
              {t('workflow.actionDesigner.label')}
              <input value={input.label ?? ''} onChange={(e) => setInput(i, { label: e.target.value || undefined })} />
            </label>
          </div>
          <div className={styles.row}>
            <label>
              {t('workflow.variable.type')}
              <select value={input.type ?? 'string'} onChange={(e) => setInput(i, { type: e.target.value as ActionInput['type'] })}>
                {VARIABLE_TYPES.map((x) => (
                  <option key={x} value={x}>
                    {x}
                  </option>
                ))}
              </select>
            </label>
            <label>
              <input type="checkbox" checked={!!input.mandatory} onChange={(e) => setInput(i, { mandatory: e.target.checked || undefined })} />
              {t('workflow.variable.mandatory')}
            </label>
          </div>
          <label>
            {t('workflow.actionDesigner.default')}
            <input value={input.default ?? ''} onChange={(e) => setInput(i, { default: e.target.value || undefined })} />
          </label>
          <label>
            {t('workflow.actionDesigner.choices')}
            <input
              placeholder="a, b, c"
              value={(input.choices ?? []).join(', ')}
              onChange={(e) => setInput(i, { choices: list(e.target.value).length ? list(e.target.value) : undefined })}
            />
          </label>
          <button
            type="button"
            aria-label={t('workflow.actionDesigner.removeInput', { n: i + 1 })}
            onClick={() => setIo({ inputs: io.inputs.filter((_, j) => j !== i) })}
          >
            ×
          </button>
        </fieldset>
      ))}
      <button
        type="button"
        onClick={() =>
          setIo({
            inputs: [
              ...io.inputs,
              {
                name: uniqueId(
                  io.inputs.map((x) => x.name),
                  'input',
                ),
                type: 'string',
              },
            ],
          })
        }
      >
        {t('workflow.actionDesigner.addInput')}
      </button>
      {io.outputs.map((output, i) => (
        <fieldset key={i} aria-label={t('workflow.actionDesigner.output', { n: i + 1 })}>
          <legend>{t('workflow.actionDesigner.output', { n: i + 1 })}</legend>
          <div className={styles.row}>
            <label>
              {t('workflow.actionDesigner.outputName')}
              <input value={output.name} onChange={(e) => setOutput(i, { name: e.target.value })} />
            </label>
            <label>
              {t('workflow.actionDesigner.label')}
              <input value={output.label ?? ''} onChange={(e) => setOutput(i, { label: e.target.value || undefined })} />
            </label>
            <label>
              {t('workflow.actionDesigner.outputType')}
              <select value={output.type ?? 'string'} onChange={(e) => setOutput(i, { type: e.target.value as ActionOutput['type'] })}>
                {VARIABLE_TYPES.map((x) => (
                  <option key={x} value={x}>
                    {x}
                  </option>
                ))}
              </select>
            </label>
          </div>
          <ValueInput
            label={t('workflow.action.value')}
            value={output.value}
            onChange={(value) => setOutput(i, { value })}
            workflowId={workflowId}
            definition={definition}
            step={null}
          />
          <button
            type="button"
            aria-label={t('workflow.actionDesigner.removeOutput', { n: i + 1 })}
            onClick={() => setIo({ outputs: io.outputs.filter((_, j) => j !== i) })}
          >
            ×
          </button>
        </fieldset>
      ))}
      <button
        type="button"
        onClick={() =>
          setIo({
            outputs: [
              ...io.outputs,
              {
                name: uniqueId(
                  io.outputs.map((x) => x.name),
                  'output',
                ),
                type: 'string',
                value: '',
              },
            ],
          })
        }
      >
        {t('workflow.actionDesigner.addOutput')}
      </button>
      <span className={styles.muted}>{t('workflow.actionDesigner.ioHint')}</span>
    </>
  );
}

const WAIT_LABELS: Record<WaitMode, MessageKey> = {
  duration: 'workflow.wait.duration',
  field: 'workflow.wait.field',
  condition: 'workflow.wait.condition',
  event: 'workflow.wait.event',
};

/** 시간을 셀 업무 시간표 (이름으로 저장). 비우면 24시간 기준 (P-16 §8) */
function CalendarSelect({ value, onChange }: { value: string | undefined; onChange: (v: string | undefined) => void }) {
  const query = useQuery({
    queryKey: ['table', 'sys_work_calendar', '', ['name']],
    queryFn: () => queryValues('sys_work_calendar', { query: 'ORDERBYname', fields: ['name'], limit: 200 }),
    staleTime: 60_000,
  });
  const names = (query.data?.rows ?? []).map((r) => String(r.name));
  return (
    <label>
      {t('workflow.calendar')}
      <select value={value ?? ''} onChange={(e) => onChange(e.target.value || undefined)}>
        <option value="">{t('workflow.calendar.none')}</option>
        {names.map((n) => (
          <option key={n} value={n}>
            {n}
          </option>
        ))}
        {value && !names.includes(value) && <option value={value}>{value}</option>}
      </select>
      <span className={styles.muted}>{t('workflow.calendar.hint')}</span>
    </label>
  );
}

function WaitSettings({ step, change }: StepProps<WaitStep>) {
  const set = (patch: Partial<WaitStep>) => change((s) => ({ ...(s as WaitStep), ...patch }));
  const number = (v: string) => (v ? Number(v) : undefined);
  const timeout = step.mode === 'condition' || step.mode === 'event';
  return (
    <>
      <label>
        {t('workflow.wait.mode')}
        <select
          value={step.mode}
          onChange={(e) => {
            const mode = e.target.value as WaitMode;
            const defaults = mode === 'duration' ? { seconds: 3600 } : mode === 'condition' || mode === 'event' ? { timeout: 86400 } : {};
            change((s) => ({ id: s.id, type: 'wait', mode, ...defaults }));
          }}
        >
          {WAIT_MODES.map((m) => (
            <option key={m} value={m}>
              {t(WAIT_LABELS[m])}
            </option>
          ))}
        </select>
      </label>
      {step.mode === 'duration' && (
        <label>
          {t('workflow.wait.seconds')}
          <input type="number" min={1} value={step.seconds ?? ''} onChange={(e) => set({ seconds: number(e.target.value) })} />
        </label>
      )}
      {step.mode === 'duration' && <CalendarSelect value={step.calendar} onChange={(calendar) => set({ calendar })} />}
      {step.mode === 'field' && (
        <label>
          {t('workflow.wait.dateField')}
          <input value={step.field ?? ''} onChange={(e) => set({ field: e.target.value || undefined })} />
          <span className={styles.muted}>{t('workflow.wait.fieldHint')}</span>
        </label>
      )}
      {step.mode === 'condition' && (
        <label>
          {t('workflow.wait.recordCondition')}
          <input placeholder="state=resolved" value={step.condition ?? ''} onChange={(e) => set({ condition: e.target.value || undefined })} />
        </label>
      )}
      {step.mode === 'event' && (
        <NameInput label={t('workflow.action.event')} table="sysevent_register" value={step.event} onChange={(event) => set({ event: event || undefined })} />
      )}
      {timeout && (
        <label>
          {t('workflow.wait.timeout')}
          <input type="number" min={1} value={step.timeout ?? ''} onChange={(e) => set({ timeout: number(e.target.value) })} />
          <span className={styles.muted}>{t('workflow.wait.timeoutHint', { id: step.id })}</span>
        </label>
      )}
    </>
  );
}

// ---------------------------------------------------------------- 값 목록·단계·담당자 (M8.4c)

interface Picker {
  workflowId: string;
  definition: WorkflowDefinition;
  /** 이 스텝 앞에서 쓸 수 있는 값 (null이면 정의 전체) */
  step: string | null;
}

/**
 * 필드 → 값 목록. 줄은 이 화면에만 둔다: 정의(객체)로 바로 바꾸면 같은 필드 이름의 줄이 합쳐져 값이 사라진다.
 * 대상이 바뀌면 부르는 쪽이 key로 다시 만든다.
 */
function ValuesEditor({
  legend,
  keyLabel,
  values: initial,
  onChange,
  picker,
}: {
  legend: string;
  /** 왼쪽 칸 이름 (기본: 필드) */
  keyLabel?: string;
  values: Record<string, string> | undefined;
  onChange: (values: Record<string, string> | undefined) => void;
  picker: Picker;
}) {
  const [values, setRows] = useState<[string, string][]>(() => Object.entries(initial ?? {}));
  const setValues = (rows: [string, string][]) => {
    setRows(rows);
    const kept = rows.filter(([field]) => field.trim());
    onChange(kept.length ? Object.fromEntries(kept) : undefined);
  };
  const duplicates = new Set(values.map(([f]) => f).filter((f, i, all) => f && all.indexOf(f) !== i));
  return (
    <fieldset>
      <legend>{legend}</legend>
      {values.map(([field, value], i) => (
        <div key={i} className={styles.row}>
          <input
            aria-label={keyLabel ?? t('workflow.action.field')}
            placeholder={keyLabel ?? t('workflow.action.field')}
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
  );
}

/** 단계 고르기. 되돌아갈 수 있는 단계는 서버 검사가 확인한다 (지금 단계나 앞 단계) */
function StageSelect({
  label,
  definition,
  value,
  required,
  onChange,
}: {
  label: string;
  definition: WorkflowDefinition;
  value: string | undefined;
  required?: boolean;
  onChange: (stage: string | undefined) => void;
}) {
  return (
    <label>
      {label}
      <select value={value ?? ''} onChange={(e) => onChange(e.target.value || undefined)}>
        {!required && <option value="">{t('workflow.goToStage.none')}</option>}
        {definition.stages.map((s) => (
          <option key={s.id} value={s.id}>
            {s.label || s.id}
          </option>
        ))}
      </select>
    </label>
  );
}

function AssigneeEditor({
  legend,
  value,
  onChange,
  task,
  noManual,
  picker,
}: {
  legend: string;
  value: Assignee | undefined;
  onChange: (a: Assignee) => void;
  task: boolean;
  /** 담당자 지정 액션: 사람이 고르는 방식은 없다 */
  noManual?: boolean;
  /** 있으면 '앞 스텝의 값' 방식에서 값 선택기를 쓴다 */
  picker?: Picker;
}) {
  const a: Assignee = value ?? { type: task ? 'group' : 'user' };
  const set = (patch: Partial<Assignee>) => onChange({ ...a, ...patch });
  const types = (task ? ASSIGNEE_TYPES : ASSIGNEE_TYPES.filter((x) => x !== 'rule' && x !== 'manual')).filter(
    (x) => !(noManual && x === 'manual') && (x !== 'value' || picker),
  );
  const needsValue = a.type !== 'rule' && a.type !== 'manual';
  return (
    <fieldset>
      <legend>{legend}</legend>
      <label>
        {t('workflow.assignee.type')}
        <select value={a.type} onChange={(e) => set({ type: e.target.value as AssigneeType, value: undefined })}>
          {types.map((x) => (
            <option key={x} value={x}>
              {t(ASSIGNEE_LABELS[x])}
            </option>
          ))}
        </select>
      </label>
      {needsValue && (
        <>
          {a.type === 'value' && picker ? (
            <ValueInput label={t('workflow.assignee.value')} value={a.value} onChange={(v) => set({ value: v || undefined })} {...picker} />
          ) : (
            <label>
              {t('workflow.assignee.value')}
              <input value={a.value ?? ''} onChange={(e) => set({ value: e.target.value || undefined })} />
            </label>
          )}
          <span className={styles.muted}>{t(ASSIGNEE_HINTS[a.type])}</span>
        </>
      )}
      {task && (
        <>
          <label>
            {t('workflow.assignee.pick')}
            <select value={a.pick ?? 'group'} onChange={(e) => set({ pick: e.target.value as Assignee['pick'] })}>
              {PICKS.map((x) => (
                <option key={x} value={x}>
                  {t(x === 'group' ? 'workflow.assignee.pick.group' : 'workflow.assignee.pick.least_busy')}
                </option>
              ))}
            </select>
          </label>
          <label>
            {t('workflow.assignee.fallback')}
            <input value={a.fallback_group ?? ''} onChange={(e) => set({ fallback_group: e.target.value || undefined })} />
          </label>
        </>
      )}
    </fieldset>
  );
}

const ASSIGNEE_LABELS: Record<AssigneeType, MessageKey> = {
  user: 'workflow.assignee.type.user',
  group: 'workflow.assignee.type.group',
  field: 'workflow.assignee.type.field',
  role: 'workflow.assignee.type.role',
  rule: 'workflow.assignee.type.rule',
  value: 'workflow.assignee.type.value',
  manual: 'workflow.assignee.type.manual',
};

const ASSIGNEE_HINTS: Record<AssigneeType, MessageKey> = {
  user: 'workflow.assignee.hint.user',
  group: 'workflow.assignee.hint.group',
  field: 'workflow.assignee.hint.field',
  role: 'workflow.assignee.hint.role',
  rule: 'workflow.assignee.hint.group',
  value: 'workflow.assignee.hint.value',
  manual: 'workflow.assignee.hint.group',
};

function UserTaskSettings({ step, change, workflowId, definition }: StepProps<UserTaskStep>) {
  const set = (patch: Partial<UserTaskStep>) => change((s) => ({ ...(s as UserTaskStep), ...patch }));
  const outcomes = step.outcomes ?? [];
  const setOutcome = (i: number, patch: Partial<TaskOutcome>) => set({ outcomes: outcomes.map((o, j) => (j === i ? { ...o, ...patch } : o)) });
  const picker = { workflowId, definition, step: step.id };
  return (
    <>
      <label>
        {t('workflow.task.label')}
        <input value={step.label ?? ''} onChange={(e) => set({ label: e.target.value })} />
      </label>
      <AssigneeEditor legend={t('workflow.assignee.legend')} value={step.assignee} onChange={(assignee) => set({ assignee })} task />
      <label>
        {t('workflow.task.completeWhen')}
        <input value={step.complete_when ?? ''} onChange={(e) => set({ complete_when: e.target.value || undefined })} />
      </label>
      <DueFields value={step.due} definition={definition} onChange={(due) => set({ due })} />
      {outcomes.map((o, i) => (
        <fieldset key={i} aria-label={t('workflow.task.outcome', { n: i + 1 })}>
          <legend>{t('workflow.task.outcome', { n: i + 1 })}</legend>
          <div className={styles.row}>
            <label>
              {t('workflow.field.id')}
              <input value={o.id} onChange={(e) => setOutcome(i, { id: e.target.value })} />
            </label>
            <label>
              {t('workflow.field.label')}
              <input value={o.label} onChange={(e) => setOutcome(i, { label: e.target.value })} />
            </label>
            <button
              type="button"
              aria-label={t('workflow.remove')}
              disabled={outcomes.length === 1}
              onClick={() => set({ outcomes: outcomes.filter((_, j) => j !== i) })}
            >
              ×
            </button>
          </div>
          <label className={styles.row}>
            <input
              type="checkbox"
              checked={o.comment_required ?? false}
              onChange={(e) => setOutcome(i, { comment_required: e.target.checked || undefined })}
            />
            {t('workflow.task.commentRequired')}
          </label>
          {definition.trigger.table && (
            <label className={styles.row}>
              <input
                type="checkbox"
                checked={o.assign_to_me ?? false}
                onChange={(e) => setOutcome(i, { assign_to_me: e.target.checked || undefined })}
              />
              {t('workflow.task.assignToMe')}
            </label>
          )}
          <label>
            {t('workflow.task.mandatoryFields')}
            <input
              value={(o.mandatory_fields ?? []).join(', ')}
              onChange={(e) => {
                const fields = list(e.target.value);
                setOutcome(i, { mandatory_fields: fields.length ? fields : undefined });
              }}
            />
          </label>
          <label className={styles.row}>
            <input
              type="checkbox"
              checked={o.choose_next !== undefined}
              onChange={(e) => setOutcome(i, { choose_next: e.target.checked ? {} : undefined })}
            />
            {t('workflow.task.chooseNext')}
          </label>
          {o.choose_next && (
            <label>
              {t('workflow.task.chooseGroups')}
              <input
                value={(o.choose_next.groups ?? []).join(', ')}
                onChange={(e) => {
                  const groups = list(e.target.value);
                  setOutcome(i, { choose_next: groups.length ? { groups } : {} });
                }}
              />
            </label>
          )}
          <StageSelect
            label={t('workflow.goToStage.stage')}
            definition={definition}
            value={o.go_to_stage}
            onChange={(go_to_stage) => setOutcome(i, { go_to_stage })}
          />
          {definition.trigger.table && (
            <ValuesEditor
              key={`${step.id}-${i}`}
              legend={t('workflow.task.values')}
              values={o.values}
              onChange={(values) => setOutcome(i, { values })}
              picker={picker}
            />
          )}
        </fieldset>
      ))}
      <button
        type="button"
        onClick={() =>
          set({
            outcomes: [
              ...outcomes,
              {
                id: uniqueId(
                  outcomes.map((o) => o.id),
                  'outcome',
                ),
                label: '',
              },
            ],
          })
        }
      >
        {t('workflow.task.addOutcome')}
      </button>
    </>
  );
}

const RESULT_LABELS: Record<ApprovalResultName, MessageKey> = {
  approved: 'workflow.approval.on.approved',
  rejected: 'workflow.approval.on.rejected',
  withdrawn: 'workflow.approval.on.withdrawn',
};

function ApprovalSettings({ step, change, workflowId, definition }: StepProps<ApprovalStep>) {
  const set = (patch: Partial<ApprovalStep>) => change((s) => ({ ...(s as ApprovalStep), ...patch }));
  const chosen = Object.entries(step.chosen ?? {});
  const setChosen = (rows: [string, Assignee][]) => set({ chosen: rows.length ? Object.fromEntries(rows) : undefined });
  const picker = { workflowId, definition, step: step.id };
  return (
    <>
      <label>
        {t('workflow.approval.template')}
        <input value={step.template ?? ''} onChange={(e) => set({ template: e.target.value })} />
      </label>
      <fieldset>
        <legend>{t('workflow.approval.chosen')}</legend>
        {chosen.map(([order, a], i) => (
          <div key={i}>
            <div className={styles.row}>
              <label>
                {t('workflow.approval.order')}
                <input
                  type="number"
                  min={1}
                  value={order}
                  onChange={(e) => setChosen(chosen.map((r, j) => (j === i ? [e.target.value, r[1]] : r)))}
                />
              </label>
              <button type="button" aria-label={t('workflow.remove')} onClick={() => setChosen(chosen.filter((_, j) => j !== i))}>
                ×
              </button>
            </div>
            <AssigneeEditor
              legend={t('workflow.approval.approver')}
              value={a}
              task={false}
              onChange={(next) => setChosen(chosen.map((r, j) => (j === i ? [r[0], next] : r)))}
            />
          </div>
        ))}
        <button type="button" onClick={() => setChosen([...chosen, [String(chosen.length + 1), { type: 'user' }]])}>
          {t('workflow.approval.addChosen')}
        </button>
      </fieldset>
      {APPROVAL_RESULTS.map((r) => {
        const key = `on_${r}` as const;
        const result = step[key] ?? {};
        const setResult = (patch: Partial<ApprovalResultStep>) => {
          const next = { ...result, ...patch };
          set({ [key]: next.values || next.go_to_stage ? next : undefined });
        };
        return (
          <fieldset key={r}>
            <legend>{t(RESULT_LABELS[r])}</legend>
            <StageSelect
              label={t('workflow.goToStage.stage')}
              definition={definition}
              value={result.go_to_stage}
              onChange={(go_to_stage) => setResult({ go_to_stage })}
            />
            {definition.trigger.table && (
              <ValuesEditor
                key={`${step.id}-${r}`}
                legend={t('workflow.task.values')}
                values={result.values}
                onChange={(values) => setResult({ values })}
                picker={picker}
              />
            )}
          </fieldset>
        );
      })}
    </>
  );
}

type Inputs = ActionStep['inputs'];
interface InputsProps {
  inputs: Inputs;
  setInputs: (patch: Partial<Inputs>) => void;
  picker: Picker;
}

const SCRIPT_FIELD: FieldInfo = {
  label: 'Script',
  type: 'script',
  mandatory: true,
  read_only: false,
  max_length: null,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: { script_api: 'workflow' },
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
};

/** 스크립트 스텝 (P-13 §7.1): 입력 값은 값 선택기로, 스크립트 안에서는 {{…}} 대신 inputs를 쓴다 */
function ScriptInputs({ inputs, setInputs, picker }: InputsProps) {
  const id = useId();
  return (
    <>
      <ValuesEditor
        legend={t('workflow.script.inputs')}
        keyLabel={t('workflow.script.inputName')}
        values={inputs.inputs}
        onChange={(v) => setInputs({ inputs: v ?? {} })}
        picker={picker}
      />
      <label>
        {t('workflow.script.outputs')}
        <input value={(inputs.outputs ?? []).join(', ')} onChange={(e) => setInputs({ outputs: list(e.target.value) })} />
        <span className={styles.muted}>{t('workflow.script.outputsHint')}</span>
      </label>
      <label htmlFor={id}>{t('workflow.script.script')}</label>
      <div className={styles.editor}>
        <CodeEditorField
          id={id}
          name="script"
          info={{ ...SCRIPT_FIELD, label: t('workflow.script.script') }}
          value={inputs.script ?? ''}
          display=""
          readOnly={false}
          mandatory
          invalid={false}
          values={{}}
          dates={DEFAULT_DATE_SETTINGS}
          onChange={(v) => setInputs({ script: typeof v === 'string' ? v : '' })}
        />
      </div>
      <span className={styles.muted}>{t('workflow.script.hint')}</span>
      <label>
        {t('workflow.script.timeout')}
        <input
          type="number"
          min={1}
          max={60}
          placeholder="10"
          value={inputs.timeout ?? ''}
          onChange={(e) => setInputs({ timeout: e.target.value ? Number(e.target.value) : undefined })}
        />
      </label>
    </>
  );
}

/** REST 스텝: 등록한 REST 메시지의 함수를 부른다 (허용 호스트·자격증명은 REST 메시지 설정) */
function RestInputs({ inputs, setInputs, picker }: InputsProps) {
  const query = typeof inputs.query === 'object' ? inputs.query : undefined;
  return (
    <>
      <label>
        {t('workflow.rest.api')}
        <input placeholder="global.TicketApi" value={inputs.api ?? ''} onChange={(e) => setInputs({ api: e.target.value })} />
      </label>
      <label>
        {t('workflow.rest.function')}
        <input value={inputs.function ?? ''} onChange={(e) => setInputs({ function: e.target.value })} />
      </label>
      <ValuesEditor
        legend={t('workflow.rest.params')}
        keyLabel={t('workflow.rest.name')}
        values={inputs.params}
        onChange={(v) => setInputs({ params: v })}
        picker={picker}
      />
      <ValuesEditor
        legend={t('workflow.rest.query')}
        keyLabel={t('workflow.rest.name')}
        values={query}
        onChange={(v) => setInputs({ query: v })}
        picker={picker}
      />
      <ValuesEditor
        legend={t('workflow.rest.headers')}
        keyLabel={t('workflow.rest.name')}
        values={inputs.headers}
        onChange={(v) => setInputs({ headers: v })}
        picker={picker}
      />
      <ValueInput label={t('workflow.rest.body')} value={inputs.body} onChange={(v) => setInputs({ body: v || undefined })} {...picker} />
      <KeyTextEditor
        legend={t('workflow.rest.extract')}
        keyLabel={t('workflow.rest.valueName')}
        valueLabel={t('workflow.rest.pointer')}
        values={inputs.extract}
        onChange={(extract) => setInputs({ extract })}
      />
      <label className={styles.row}>
        <input type="checkbox" checked={inputs.retry_safe ?? false} onChange={(e) => setInputs({ retry_safe: e.target.checked || undefined })} />
        {t('workflow.rest.retrySafe')}
      </label>
      <span className={styles.muted}>{t('workflow.rest.retrySafeHint')}</span>
    </>
  );
}

function NotificationInputs({ inputs, setInputs, picker }: InputsProps) {
  return (
    <>
      <NameInput
        label={t('workflow.notify.notification')}
        table="sysevent_email_action"
        query="send_when=called^active=true"
        value={inputs.notification}
        onChange={(notification) => setInputs({ notification })}
      />
      <ValueInput
        label={t('workflow.notify.users')}
        value={(inputs.users ?? []).join(', ')}
        onChange={(v) => setInputs({ users: list(v) })}
        {...picker}
      />
      <ValueInput
        label={t('workflow.notify.groups')}
        value={(inputs.groups ?? []).join(', ')}
        onChange={(v) => setInputs({ groups: list(v) })}
        {...picker}
      />
      <span className={styles.muted}>{t('workflow.notify.hint')}</span>
      <ValuesEditor
        legend={t('workflow.notify.variables')}
        keyLabel={t('workflow.notify.variable')}
        values={inputs.variables}
        onChange={(v) => setInputs({ variables: v })}
        picker={picker}
      />
    </>
  );
}

/** 이름 입력 + 그 테이블의 이름 목록 (알림·이벤트) */
function NameInput({
  label,
  table,
  query,
  value,
  onChange,
}: {
  label: string;
  table: string;
  query?: string;
  value: string | undefined;
  onChange: (v: string) => void;
}) {
  const listId = useId();
  const names = useQuery({
    queryKey: ['table', table, query ?? '', ['name']],
    queryFn: () => queryValues(table, { query: `${query ? `${query}^` : ''}ORDERBYname`, fields: ['name'], limit: 200 }),
    staleTime: 60_000,
  });
  return (
    <label>
      {label}
      <input list={listId} value={value ?? ''} onChange={(e) => onChange(e.target.value)} />
      <datalist id={listId}>
        {(names.data?.rows ?? []).map((r) => (
          <option key={String(r.name)} value={String(r.name)} />
        ))}
      </datalist>
    </label>
  );
}

/** 이름 → 글자 (값 선택기 없음) */
function KeyTextEditor({
  legend,
  keyLabel,
  valueLabel,
  values,
  onChange,
}: {
  legend: string;
  keyLabel: string;
  valueLabel: string;
  values: Record<string, string> | undefined;
  onChange: (v: Record<string, string> | undefined) => void;
}) {
  const [rows, setRows] = useState<[string, string][]>(() => Object.entries(values ?? {}));
  const set = (next: [string, string][]) => {
    setRows(next);
    const kept = next.filter(([k]) => k.trim());
    onChange(kept.length ? Object.fromEntries(kept) : undefined);
  };
  return (
    <fieldset>
      <legend>{legend}</legend>
      {rows.map(([k, v], i) => (
        <div key={i} className={styles.row}>
          <input aria-label={keyLabel} placeholder={keyLabel} value={k} onChange={(e) => set(rows.map((r, j) => (j === i ? [e.target.value, r[1]] : r)))} />
          <input aria-label={valueLabel} placeholder="/id" value={v} onChange={(e) => set(rows.map((r, j) => (j === i ? [r[0], e.target.value] : r)))} />
          <button type="button" aria-label={t('workflow.remove')} onClick={() => set(rows.filter((_, j) => j !== i))}>
            ×
          </button>
        </div>
      ))}
      <button type="button" onClick={() => set([...rows, ['', '']])}>
        {t('workflow.action.addValue')}
      </button>
    </fieldset>
  );
}

const ERROR_LABELS: Record<ErrorPolicy['action'], MessageKey> = {
  stop: 'workflow.onError.stop',
  continue: 'workflow.onError.continue',
  retry: 'workflow.onError.retry',
};

/** 오류 처리 (P-13 §7.3): 멈춤(try가 있으면 catch로), 계속(출력 error), 재시도 */
function ErrorPolicyEditor({ value, rest, onChange }: { value: ErrorPolicy | undefined; rest: boolean; onChange: (v: ErrorPolicy | undefined) => void }) {
  const mode = value?.action ?? 'stop';
  return (
    <fieldset>
      <legend>{t('workflow.onError.legend')}</legend>
      <label>
        {t('workflow.onError.action')}
        <select
          value={mode}
          onChange={(e) => {
            const action = e.target.value as ErrorPolicy['action'];
            onChange(action === 'stop' ? undefined : action === 'retry' ? { action, attempts: 3, interval: 60 } : { action });
          }}
        >
          {ERROR_MODES.map((m) => (
            <option key={m} value={m}>
              {t(ERROR_LABELS[m])}
            </option>
          ))}
        </select>
      </label>
      {mode === 'retry' && value && (
        <>
          <label>
            {t('workflow.onError.attempts')}
            <input
              type="number"
              min={2}
              max={5}
              value={value.attempts ?? 3}
              onChange={(e) => onChange({ ...value, attempts: Number(e.target.value) })}
            />
          </label>
          <label>
            {t('workflow.onError.interval')}
            <input
              type="number"
              min={10}
              max={3600}
              value={value.interval ?? 60}
              onChange={(e) => onChange({ ...value, interval: Number(e.target.value) })}
            />
          </label>
          {rest && <span className={styles.muted}>{t('workflow.rest.retrySafeHint')}</span>}
        </>
      )}
      {mode === 'continue' && <span className={styles.muted}>{t('workflow.onError.continueHint')}</span>}
    </fieldset>
  );
}
