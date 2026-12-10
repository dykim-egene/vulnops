import type { ActionName, Stage, Step, WorkflowDefinition } from '../../api/workflow';

/**
 * 설계 화면의 정의 편집 (P-13 §12). 모두 새 정의를 돌려주는 순수 함수다.
 *
 * 스텝 목록(컨테이너)은 키로 가리킨다: 단계 `s:{단계 순서}`, if 가지 `b:{if 스텝 id}:{가지 순서}`, else `e:{if 스텝 id}`.
 */

export type ContainerKey = string;

export const stageKey = (index: number): ContainerKey => `s:${index}`;
export const branchKey = (ifId: string, index: number): ContainerKey => `b:${ifId}:${index}`;
export const elseKey = (ifId: string): ContainerKey => `e:${ifId}`;

const clone = (def: WorkflowDefinition): WorkflowDefinition => structuredClone(def);

/** 컨테이너 키 → 스텝 목록 (정의 안의 배열 그대로) */
/** create면 없는 else 목록을 만든다 (복사본에만) */
function containers(def: WorkflowDefinition, create = false): Map<ContainerKey, Step[]> {
  const out = new Map<ContainerKey, Step[]>();
  const walk = (steps: Step[]) => {
    for (const s of steps) {
      if (s.type === 'if') {
        s.branches.forEach((b, i) => {
          out.set(branchKey(s.id, i), b.steps);
          walk(b.steps);
        });
        if (create) s.else ??= [];
        out.set(elseKey(s.id), s.else ?? []);
        walk(s.else ?? []);
      }
    }
  };
  def.stages.forEach((stage, i) => {
    out.set(stageKey(i), stage.steps);
    walk(stage.steps);
  });
  return out;
}

export function locate(def: WorkflowDefinition, stepId: string): { key: ContainerKey; index: number } | null {
  for (const [key, steps] of containers(def)) {
    const index = steps.findIndex((s) => s.id === stepId);
    if (index >= 0) return { key, index };
  }
  return null;
}

export function findStep(def: WorkflowDefinition, stepId: string): Step | null {
  const at = locate(def, stepId);
  return at ? (containers(def).get(at.key)?.[at.index] ?? null) : null;
}

/** 정의에 있는 스텝 id (위에서 아래로) */
export function stepIds(def: WorkflowDefinition): string[] {
  const out: string[] = [];
  const walk = (steps: Step[]) => {
    for (const s of steps) {
      out.push(s.id);
      if (s.type === 'if') {
        s.branches.forEach((b) => walk(b.steps));
        walk(s.else ?? []);
      }
    }
  };
  def.stages.forEach((st) => walk(st.steps));
  return out;
}

/** 정의에 있는 모든 스텝 (위에서 아래로) */
export function allSteps(def: WorkflowDefinition): Step[] {
  const out: Step[] = [];
  const walk = (steps: Step[]) => {
    for (const s of steps) {
      out.push(s);
      if (s.type === 'if') {
        s.branches.forEach((b) => walk(b.steps));
        walk(s.else ?? []);
      }
    }
  };
  def.stages.forEach((st) => walk(st.steps));
  return out;
}

/** 겹치지 않는 id: base, base_2, base_3 … */
export function uniqueId(taken: Iterable<string>, base: string): string {
  const used = new Set(taken);
  if (!used.has(base)) return base;
  for (let i = 2; ; i++) {
    if (!used.has(`${base}_${i}`)) return `${base}_${i}`;
  }
}

export type NewStepKind = ActionName | 'if' | 'end' | 'user_task' | 'approval' | 'go_to_stage';

export function newStep(def: WorkflowDefinition, kind: NewStepKind): Step {
  const ids = stepIds(def);
  if (kind === 'if')
    return {
      id: uniqueId(ids, 'check'),
      type: 'if',
      branches: [
        {
          match: 'all',
          conditions: [{ value: '', operator: '=', compare: '' }],
          steps: [],
        },
      ],
      else: [],
    };
  if (kind === 'end') return { id: uniqueId(ids, 'end'), type: 'end', state: 'completed' };
  if (kind === 'user_task')
    return {
      id: uniqueId(ids, 'task'),
      type: 'user_task',
      label: '',
      assignee: { type: 'group', value: '', fallback_group: '' },
      outcomes: [{ id: 'done', label: '' }],
    };
  if (kind === 'approval') return { id: uniqueId(ids, 'approval'), type: 'approval', template: '' };
  if (kind === 'go_to_stage') return { id: uniqueId(ids, 'back'), type: 'go_to_stage', stage: def.stages[0]?.id ?? '' };
  const base = kind === 'lookup_records' ? 'lookups' : kind.replace('_record', '');
  const inputs = kind === 'update_record' ? { values: {} } : kind === 'delete_record' ? {} : { table: '' };
  return { id: uniqueId(ids, base), type: 'action', action: kind, inputs };
}

export function insertStep(def: WorkflowDefinition, key: ContainerKey, step: Step, index?: number): WorkflowDefinition {
  const next = clone(def);
  const list = containers(next, true).get(key);
  if (!list) return def;
  list.splice(index ?? list.length, 0, step);
  return next;
}

export function removeStep(def: WorkflowDefinition, stepId: string): WorkflowDefinition {
  const next = clone(def);
  const at = locate(next, stepId);
  if (!at) return def;
  containers(next).get(at.key)?.splice(at.index, 1);
  return next;
}

export function updateStep(def: WorkflowDefinition, stepId: string, change: (step: Step) => Step): WorkflowDefinition {
  const next = clone(def);
  const at = locate(next, stepId);
  if (!at) return def;
  const list = containers(next).get(at.key);
  if (!list) return def;
  list[at.index] = change(structuredClone(list[at.index] as Step));
  return next;
}

/** 스텝을 다른 위치로. 자기 자신이나 자기 안의 가지로는 옮기지 않는다 */
export function moveStep(def: WorkflowDefinition, stepId: string, toKey: ContainerKey, toIndex: number): WorkflowDefinition {
  const step = findStep(def, stepId);
  if (!step) return def;
  if (step.type === 'if' && insideStep(step, toKey)) return def;
  const from = locate(def, stepId);
  let next = removeStep(def, stepId);
  let index = toIndex;
  if (from && from.key === toKey && from.index < toIndex) index -= 1;
  if (!containers(next).has(toKey)) return def;
  next = insertStep(next, toKey, step, Math.max(0, index));
  return next;
}

function insideStep(step: Step, key: ContainerKey): boolean {
  if (step.type !== 'if') return false;
  if (key === elseKey(step.id) || step.branches.some((_, i) => key === branchKey(step.id, i))) return true;
  return [...step.branches.flatMap((b) => b.steps), ...(step.else ?? [])].some((s) => insideStep(s, key));
}

/** 키보드: 같은 목록 안에서 한 칸 위·아래로 */
export function shiftStep(def: WorkflowDefinition, stepId: string, delta: -1 | 1): WorkflowDefinition {
  const at = locate(def, stepId);
  if (!at) return def;
  const target = at.index + delta;
  const list = containers(def).get(at.key) ?? [];
  if (target < 0 || target >= list.length) return def;
  return moveStep(def, stepId, at.key, delta > 0 ? target + 1 : target);
}

export function addStage(def: WorkflowDefinition): WorkflowDefinition {
  const id = uniqueId(
    def.stages.map((s) => s.id),
    'stage',
  );
  return { ...def, stages: [...def.stages, { id, label: '', steps: [] }] };
}

export function updateStage(def: WorkflowDefinition, index: number, change: Partial<Stage>): WorkflowDefinition {
  return {
    ...def,
    stages: def.stages.map((s, i) => (i === index ? { ...s, ...change } : s)),
  };
}

export function removeStage(def: WorkflowDefinition, index: number): WorkflowDefinition {
  return { ...def, stages: def.stages.filter((_, i) => i !== index) };
}

export function shiftStage(def: WorkflowDefinition, index: number, delta: -1 | 1): WorkflowDefinition {
  const target = index + delta;
  if (target < 0 || target >= def.stages.length) return def;
  const stages = [...def.stages];
  const [moved] = stages.splice(index, 1);
  stages.splice(target, 0, moved as Stage);
  return { ...def, stages };
}

/** 검사 문제의 경로(`stages[0].steps[1].inputs.table`)가 가리키는 곳: 트리거, 단계 순서, 스텝 id */
export type ProblemTarget = { kind: 'trigger' } | { kind: 'stage'; index: number } | { kind: 'step'; id: string } | { kind: 'definition' };

export function problemTarget(def: WorkflowDefinition, path: string): ProblemTarget {
  if (path.startsWith('trigger') || path.startsWith('variables')) return { kind: 'trigger' };
  if (!path.startsWith('stages[')) return { kind: 'definition' };
  let stageIndex = -1;
  let list: Step[] | undefined;
  let current = null as Step | null;
  for (const m of path.matchAll(/(stages|steps|branches|else)\[(\d+)]/g)) {
    const n = Number(m[2]);
    if (m[1] === 'stages') {
      stageIndex = n;
      list = def.stages[n]?.steps;
    } else if (m[1] === 'branches') {
      list = current?.type === 'if' ? current.branches[n]?.steps : undefined;
    } else {
      const from: Step[] | undefined = m[1] === 'else' ? (current?.type === 'if' ? current.else : undefined) : list;
      const step: Step | undefined = from?.[n];
      if (!step) break;
      current = step;
      list = undefined;
    }
  }
  return current ? { kind: 'step', id: current.id } : { kind: 'stage', index: stageIndex };
}

/** 게시 전 차이 표시용: 정의를 경로 → 값으로 편다 */
export function flatten(value: unknown, prefix = '', out: Record<string, unknown> = {}): Record<string, unknown> {
  if (Array.isArray(value)) {
    if (value.length === 0 && prefix) out[prefix] = [];
    value.forEach((v, i) => flatten(v, `${prefix}[${i}]`, out));
  } else if (value && typeof value === 'object') {
    const entries = Object.entries(value);
    if (entries.length === 0 && prefix) out[prefix] = {};
    for (const [k, v] of entries) flatten(v, prefix ? `${prefix}.${k}` : k, out);
  } else if (prefix) {
    out[prefix] = value;
  }
  return out;
}

/** 값 하나를 `{{path}}`로 덧붙인다 */
export const appendPlaceholder = (text: string | undefined, path: string): string => `${text ?? ''}{{${path}}}`;
