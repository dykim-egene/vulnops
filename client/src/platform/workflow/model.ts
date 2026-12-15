import type { ActionDefinition, ActionInputs, ActionName, Stage, Step, WorkflowDefinition } from '../../api/workflow';

/**
 * 설계 화면의 정의 편집 (P-13 §12). 모두 새 정의를 돌려주는 순수 함수다.
 *
 * 스텝 목록(컨테이너)은 키로 가리킨다: 단계 `s:{단계 순서}`, if 가지 `b:{if 스텝 id}:{가지 순서}`, else `e:{if 스텝 id}`,
 * try 본문 `t:{try 스텝 id}`, catch `c:{try 스텝 id}`, switch case `w:{스텝 id}:{case 순서}`, default `d:{스텝 id}`, 반복 본문 `l:{스텝 id}`, parallel 갈래 `p:{스텝 id}:{갈래 순서}`.
 */

export type ContainerKey = string;

export const stageKey = (index: number): ContainerKey => `s:${index}`;
export const branchKey = (ifId: string, index: number): ContainerKey => `b:${ifId}:${index}`;
export const elseKey = (ifId: string): ContainerKey => `e:${ifId}`;
export const tryKey = (tryId: string): ContainerKey => `t:${tryId}`;
export const catchKey = (tryId: string): ContainerKey => `c:${tryId}`;
export const caseKey = (switchId: string, index: number): ContainerKey => `w:${switchId}:${index}`;
export const defaultKey = (switchId: string): ContainerKey => `d:${switchId}`;
export const loopKey = (loopId: string): ContainerKey => `l:${loopId}`;
export const parallelKey = (parallelId: string, index: number): ContainerKey => `p:${parallelId}:${index}`;

/** 스텝 안의 스텝 목록 (if 가지·else, try 본문·catch) */
function children(s: Step): Step[][] {
  if (s.type === 'if') return [...s.branches.map((b) => b.steps), s.else ?? []];
  if (s.type === 'try') return [s.steps, s.catch ?? []];
  if (s.type === 'switch') return [...s.cases.map((c) => c.steps), s.default ?? []];
  if (s.type === 'for_each' || s.type === 'until') return [s.steps];
  if (s.type === 'parallel') return s.branches.map((b) => b.steps);
  return [];
}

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
      } else if (s.type === 'try') {
        out.set(tryKey(s.id), s.steps);
        walk(s.steps);
        if (create) s.catch ??= [];
        out.set(catchKey(s.id), s.catch ?? []);
        walk(s.catch ?? []);
      } else if (s.type === 'switch') {
        s.cases.forEach((c, i) => {
          out.set(caseKey(s.id, i), c.steps);
          walk(c.steps);
        });
        if (create) s.default ??= [];
        out.set(defaultKey(s.id), s.default ?? []);
        walk(s.default ?? []);
      } else if (s.type === 'for_each' || s.type === 'until') {
        out.set(loopKey(s.id), s.steps);
        walk(s.steps);
      } else if (s.type === 'parallel') {
        s.branches.forEach((b, i) => {
          out.set(parallelKey(s.id, i), b.steps);
          walk(b.steps);
        });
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
      children(s).forEach(walk);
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
      children(s).forEach(walk);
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

export type NewStepKind = ActionName | 'if' | 'end' | 'user_task' | 'approval' | 'go_to_stage' | 'try' | 'switch' | 'for_each' | 'until' | 'wait' | 'parallel' | 'subflow' | 'sub_tasks' | 'custom_action';

/** 새 액션 스텝의 기본 입력 */
const ACTION_DEFAULTS: Partial<Record<ActionName, () => ActionInputs>> = {
  update_record: () => ({ values: {} }),
  delete_record: () => ({}),
  script: () => ({ script: '', inputs: {}, outputs: [] }),
  rest: () => ({ api: '', function: '' }),
  send_notification: () => ({ notification: '', users: [], groups: [], variables: {} }),
  fire_event: () => ({ event: '' }),
  set_variable: () => ({ values: {} }),
  log: () => ({ level: 'info', message: '' }),
  assign: () => ({ assignee: { type: 'group', value: '', fallback_group: '' } }),
};

const ACTION_IDS: Partial<Record<ActionName, string>> = {
  lookup_records: 'lookups',
  send_notification: 'notify',
  fire_event: 'event',
  set_variable: 'set',
};

export function newStep(def: WorkflowDefinition, kind: NewStepKind): Step {
  const ids = stepIds(def);
  if (kind === 'custom_action') return { id: uniqueId(ids, 'call'), type: 'custom_action', action: '', inputs: {} };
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
  if (kind === 'try') return { id: uniqueId(ids, 'try'), type: 'try', steps: [], catch: [] };
  if (kind === 'switch') return { id: uniqueId(ids, 'switch'), type: 'switch', value: '', cases: [{ equals: '', steps: [] }], default: [] };
  if (kind === 'for_each') return { id: uniqueId(ids, 'each'), type: 'for_each', items: '', steps: [] };
  if (kind === 'until')
    return { id: uniqueId(ids, 'repeat'), type: 'until', match: 'all', conditions: [{ value: '', operator: '=', compare: '' }], steps: [] };
  if (kind === 'wait') return { id: uniqueId(ids, 'wait'), type: 'wait', mode: 'duration', seconds: 3600 };
  if (kind === 'parallel') return { id: uniqueId(ids, 'parallel'), type: 'parallel', mode: 'all', branches: [{ steps: [] }, { steps: [] }] };
  if (kind === 'subflow') return { id: uniqueId(ids, 'subflow'), type: 'subflow', workflow: '', inputs: {} };
  if (kind === 'sub_tasks')
    return { id: uniqueId(ids, 'subtasks'), type: 'sub_tasks', table: '', records: [{ values: {} }], complete_when: '', mode: 'all' };
  const base = ACTION_IDS[kind] ?? kind.replace('_record', '');
  const inputs = ACTION_DEFAULTS[kind]?.() ?? { table: '' };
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
  if (children(step).length > 0 && insideStep(step, toKey)) return def;
  const from = locate(def, stepId);
  let next = removeStep(def, stepId);
  let index = toIndex;
  if (from && from.key === toKey && from.index < toIndex) index -= 1;
  if (!containers(next).has(toKey)) return def;
  next = insertStep(next, toKey, step, Math.max(0, index));
  return next;
}

function insideStep(step: Step, key: ContainerKey): boolean {
  if (step.type === 'if' && (key === elseKey(step.id) || step.branches.some((_, i) => key === branchKey(step.id, i)))) return true;
  if (step.type === 'try' && (key === tryKey(step.id) || key === catchKey(step.id))) return true;
  if (step.type === 'switch' && (key === defaultKey(step.id) || step.cases.some((_, i) => key === caseKey(step.id, i)))) return true;
  if ((step.type === 'for_each' || step.type === 'until') && key === loopKey(step.id)) return true;
  if (step.type === 'parallel' && step.branches.some((_, i) => key === parallelKey(step.id, i))) return true;
  return children(step)
    .flat()
    .some((s) => insideStep(s, key));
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
  for (const m of path.matchAll(/(stages|steps|branches|else|catch|cases|default)\[(\d+)]/g)) {
    const n = Number(m[2]);
    if (m[1] === 'stages') {
      stageIndex = n;
      list = def.stages[n]?.steps;
    } else if (m[1] === 'branches') {
      list = current?.type === 'if' || current?.type === 'parallel' ? current.branches[n]?.steps : undefined;
    } else if (m[1] === 'cases') {
      list = current?.type === 'switch' ? current.cases[n]?.steps : undefined;
    } else {
      const nested =
        m[1] === 'steps' && list === undefined && (current?.type === 'try' || current?.type === 'for_each' || current?.type === 'until')
          ? current.steps
          : undefined;
      const from: Step[] | undefined =
        m[1] === 'else'
          ? current?.type === 'if'
            ? current.else
            : undefined
          : m[1] === 'catch'
            ? current?.type === 'try'
              ? current.catch
              : undefined
            : m[1] === 'default'
              ? current?.type === 'switch'
                ? current.default
                : undefined
              : (nested ?? list);
      const step: Step | undefined = from?.[n];
      if (!step) break;
      current = step;
      list = undefined;
    }
  }
  return current ? { kind: 'step', id: current.id } : { kind: 'stage', index: stageIndex };
}

// ---------------------------------------------------------------- 사용자 정의 액션 (M8.4d-4)

/** 액션 안에서 쓸 수 있는 스텝 (서버 ACTION_FORBIDDEN_STEPS의 나머지) */
export const ACTION_STEP_KINDS: ReadonlySet<string> = new Set(['if', 'switch', 'for_each', 'until', 'try']);

/** 액션 단계 id (편집 화면 안에서만 쓴다) */
const ACTION_STAGE = 'action';

/** 액션 정의 → 설계 화면이 편집하는 정의 (단계 하나, 입력·출력은 action에) */
export function actionToWorkflow(def: ActionDefinition): WorkflowDefinition {
  return {
    trigger: { type: 'api' },
    stages: [{ id: ACTION_STAGE, steps: def.steps ?? [] }],
    action: { inputs: def.inputs ?? [], outputs: def.outputs ?? [] },
  };
}

/** 설계 화면의 정의 → 서버에 보낼 액션 정의 */
export function workflowToAction(def: WorkflowDefinition): ActionDefinition {
  return {
    inputs: def.action?.inputs ?? [],
    steps: def.stages[0]?.steps ?? [],
    outputs: def.action?.outputs ?? [],
  };
}

/** 액션 검사 결과의 경로를 설계 화면 정의의 경로로 (입력·출력은 위 카드, 스텝은 단계 0) */
export const actionProblemPath = (path: string): string =>
  path.startsWith('inputs') || path.startsWith('outputs') ? `trigger.${path}` : path.startsWith('steps[') ? `stages[0].${path}` : path;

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
