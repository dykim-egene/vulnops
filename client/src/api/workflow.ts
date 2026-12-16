import { apiFetch } from './http';

/** 워크플로우 API (P-13 §14.1·§14.2) */

export type TriggerType = 'record_created' | 'record_updated' | 'record_created_or_updated' | 'manual' | 'api' | 'subflow' | 'scheduled' | 'event' | 'sla';
export const TRIGGER_TYPES: TriggerType[] = [
  'record_created',
  'record_updated',
  'record_created_or_updated',
  'manual',
  'api',
  'scheduled',
  'event',
  'sla',
  'subflow',
];
export const SCHEDULE_TYPES = ['daily', 'weekly', 'monthly', 'interval', 'once'] as const;

/** 예약 트리거 일정 (P-12 예약 작업과 같은 값). 시간대가 비면 테넌트 시간대 */
export interface TriggerSchedule {
  type: (typeof SCHEDULE_TYPES)[number];
  /** HH:mm (매일·매주·매월) */
  run_time?: string;
  /** 1(월)~7(일), 쉼표로 구분 (매주) */
  days_of_week?: string;
  day_of_month?: number;
  interval_minutes?: number;
  /** ISO-8601 (한 번) */
  run_at?: string;
  time_zone?: string;
}
export const FREQUENCIES = ['on_match', 'on_change', 'first_only', 'every'] as const;
export const IF_RUNNING = ['skip', 'restart', 'parallel'] as const;
export const SOURCES = ['all', 'ui', 'api'] as const;
export const VARIABLE_TYPES = ['string', 'integer', 'boolean', 'reference'] as const;
export const OPERATORS = ['=', '!=', '>', '>=', '<', '<=', 'empty', 'not_empty', 'contains'] as const;
export type ActionName =
  | 'lookup_record'
  | 'lookup_records'
  | 'create_record'
  | 'update_record'
  | 'delete_record'
  | 'script'
  | 'rest'
  | 'send_notification'
  | 'fire_event'
  | 'set_variable'
  | 'log'
  | 'assign';
export const ACTIONS: ActionName[] = [
  'lookup_record',
  'lookup_records',
  'create_record',
  'update_record',
  'delete_record',
  'assign',
  'set_variable',
  'send_notification',
  'fire_event',
  'rest',
  'script',
  'log',
];
export const LOG_LEVELS = ['info', 'warn', 'error'] as const;
export const ERROR_MODES = ['stop', 'continue', 'retry'] as const;

export interface WorkflowTrigger {
  type: TriggerType;
  table?: string;
  condition?: string;
  include_children?: boolean;
  frequency?: (typeof FREQUENCIES)[number];
  change_fields?: string[];
  if_running?: (typeof IF_RUNNING)[number];
  source?: (typeof SOURCES)[number];
  roles?: string[];
  /** subflow: 끝날 때 부른 쪽에 돌려줄 변수 이름 */
  outputs?: string[];
  /** scheduled: 일정 */
  schedule?: TriggerSchedule;
  /** event: 이벤트 이름 */
  event?: string;
  /** sla: SLA 정의 이름과 기준점(%) */
  sla?: string;
  at?: number;
}

export interface WorkflowVariable {
  name: string;
  type: (typeof VARIABLE_TYPES)[number];
  mandatory?: boolean;
}

export interface Comparison {
  value?: string;
  operator: (typeof OPERATORS)[number];
  compare?: string;
}

export interface Branch {
  match?: 'all' | 'any';
  conditions?: Comparison[];
  record_condition?: string;
  steps: Step[];
}

export interface ActionInputs {
  table?: string;
  /** 레코드 조회는 Encoded Query, REST는 쿼리 변수 */
  query?: string | Record<string, string>;
  limit?: number;
  sys_id?: string;
  values?: Record<string, string>;
  /** 스크립트: 입력 값, 출력 이름, 시간 상한(초) */
  script?: string;
  inputs?: Record<string, string>;
  outputs?: string[];
  timeout?: number;
  /** REST: `scope.메시지` + 함수, 경로·쿼리·헤더 변수, 본문, 응답 값 추출(JSON pointer) */
  api?: string;
  function?: string;
  params?: Record<string, string>;
  headers?: Record<string, string>;
  body?: string;
  extract?: Record<string, string>;
  retry_safe?: boolean;
  /** 알림 */
  notification?: string;
  users?: string[];
  groups?: string[];
  variables?: Record<string, string>;
  /** 이벤트 */
  event?: string;
  parm1?: string;
  parm2?: string;
  /** 로그 */
  level?: (typeof LOG_LEVELS)[number];
  message?: string;
  /** 담당자 지정 */
  assignee?: Assignee;
  user_field?: string;
  group_field?: string;
}

/** 오류 처리 (P-13 §7.3) */
export interface ErrorPolicy {
  action: (typeof ERROR_MODES)[number];
  attempts?: number;
  /** 초 */
  interval?: number;
}

export interface ActionStep {
  id: string;
  type: 'action';
  action: ActionName;
  inputs: ActionInputs;
  run_as_system?: boolean;
  on_error?: ErrorPolicy;
}

/** 오류를 받는 묶음: steps에서 처리하지 못한 오류가 나면 catch로 */
export interface TryStep {
  id: string;
  type: 'try';
  steps: Step[];
  catch?: Step[];
}

export interface IfStep {
  id: string;
  type: 'if';
  branches: Branch[];
  else?: Step[];
}

export interface EndStep {
  id: string;
  type: 'end';
  state?: 'completed' | 'cancelled';
}

export const ASSIGNEE_TYPES = ['user', 'group', 'field', 'role', 'rule', 'value', 'manual'] as const;
export type AssigneeType = (typeof ASSIGNEE_TYPES)[number];
export const PICKS = ['group', 'least_busy'] as const;

/** 담당자 지정 (P-13 §6.3). 사용자는 user_name, 그룹은 이름 */
export interface Assignee {
  type: AssigneeType;
  value?: string;
  pick?: (typeof PICKS)[number];
  fallback_group?: string;
}

export interface TaskOutcome {
  id: string;
  label: string;
  mandatory_fields?: string[];
  comment_required?: boolean;
  values?: Record<string, string>;
  go_to_stage?: string;
  assign_to_me?: boolean;
  /** 다음 담당자를 고른다. groups가 비면 아무 그룹·사용자 */
  choose_next?: { groups?: string[] };
}

export interface UserTaskStep {
  id: string;
  type: 'user_task';
  label: string;
  assignee: Assignee;
  outcomes: TaskOutcome[];
  complete_when?: string;
  due?: TaskDue;
}

export const DUE_ACTIONS = ['notify', 'reassign', 'go_to_stage'] as const;

/** 작업 기한: 만든 뒤 N시간 또는 날짜 필드. 지나면 알림·담당자 다시 지정·단계 이동 */
export interface TaskDue {
  after_hours?: number;
  /** after_hours를 셀 업무 시간표 이름. 없으면 24시간 기준 */
  calendar?: string;
  field?: string;
  action: (typeof DUE_ACTIONS)[number];
  notification?: string;
  assignee?: Assignee;
  stage?: string;
}

/** 다른 테이블에 레코드를 만들고 완료 조건을 모두(all) 또는 하나(any)가 맞을 때까지 기다린다. 출력 sys_ids·completed */
export interface SubTasksStep {
  id: string;
  type: 'sub_tasks';
  table: string;
  records: { values: Record<string, string> }[];
  parent_field?: string;
  complete_when: string;
  mode?: 'all' | 'any';
}

export const APPROVAL_RESULTS = ['approved', 'rejected', 'withdrawn'] as const;
export type ApprovalResultName = (typeof APPROVAL_RESULTS)[number];

export interface ApprovalResultStep {
  values?: Record<string, string>;
  go_to_stage?: string;
}

export interface ApprovalStep {
  id: string;
  type: 'approval';
  /** 결재 양식 이름 */
  template: string;
  /** 차수 → 결재자 */
  chosen?: Record<string, Assignee>;
  on_approved?: ApprovalResultStep;
  on_rejected?: ApprovalResultStep;
  on_withdrawn?: ApprovalResultStep;
}

export interface GoToStageStep {
  id: string;
  type: 'go_to_stage';
  stage: string;
}

/** 값이 같은 첫 case로, 없으면 default로 (출력 branch) */
export interface SwitchCase {
  equals: string;
  steps: Step[];
}

export interface SwitchStep {
  id: string;
  type: 'switch';
  value: string;
  cases: SwitchCase[];
  default?: Step[];
}

/** 목록을 하나씩 (최대 500건). 본문에서 steps.{id}.item·index, 끝나면 count */
export interface ForEachStep {
  id: string;
  type: 'for_each';
  items: string;
  steps: Step[];
}

/** 본문을 실행한 뒤 조건에 맞을 때까지 (최대 100회). 출력 count */
export interface UntilStep {
  id: string;
  type: 'until';
  match?: 'all' | 'any';
  conditions?: Comparison[];
  record_condition?: string;
  steps: Step[];
}

export const WAIT_MODES = ['duration', 'field', 'condition', 'event'] as const;
export type WaitMode = (typeof WAIT_MODES)[number];

/** 기다리기. 조건·이벤트는 최대 시간(timeout, 초) 필수. 출력 timed_out */
export interface WaitStep {
  id: string;
  type: 'wait';
  mode: WaitMode;
  seconds?: number;
  /** seconds를 셀 업무 시간표 이름. 없으면 24시간 기준 */
  calendar?: string;
  field?: string;
  condition?: string;
  event?: string;
  timeout?: number;
}

/** 갈래마다 따로 실행하고 모두(all) 또는 하나(any)가 끝나면 이어 간다 (2~10갈래). 출력 first·completed */
export interface ParallelStep {
  id: string;
  type: 'parallel';
  mode?: 'all' | 'any';
  branches: { steps: Step[] }[];
}

/** 트리거가 subflow인 게시 워크플로우를 실행하고 끝나면 그 출력 변수를 받는다 */
export interface SubflowStep {
  id: string;
  type: 'subflow';
  workflow: string;
  inputs?: Record<string, string>;
}

/** 게시한 사용자 정의 액션 부르기. 워크플로우를 게시할 때 서버가 version을 넣는다 (M8.4d-4) */
export interface CustomActionStep {
  id: string;
  type: 'custom_action';
  action: string;
  inputs?: Record<string, string>;
  version?: number;
}

export type Step =
  | CustomActionStep
  | ActionStep
  | IfStep
  | EndStep
  | UserTaskStep
  | ApprovalStep
  | GoToStageStep
  | TryStep
  | SwitchStep
  | ForEachStep
  | UntilStep
  | WaitStep
  | ParallelStep
  | SubflowStep
  | SubTasksStep;

export interface Stage {
  id: string;
  label?: string;
  /** 들어갈 때 대상 레코드에 저장할 값 */
  enter_values?: Record<string, string>;
  steps: Step[];
}

export interface WorkflowDefinition {
  trigger: WorkflowTrigger;
  variables?: WorkflowVariable[];
  /** 진행 중에는 워크플로우만 바꾸는 필드 */
  protected_fields?: string[];
  stages: Stage[];
  /** 액션 편집 화면에서만: 단계 하나로 바꿔 편집하는 액션의 입력·출력 (서버에 보내지 않는다) */
  action?: { inputs: ActionInput[]; outputs: ActionOutput[] };
}

// ---------------------------------------------------------------- 사용자 정의 액션 (M8.4d-4)

export interface ActionInput {
  name: string;
  label?: string;
  type?: (typeof VARIABLE_TYPES)[number];
  mandatory?: boolean;
  default?: string;
  choices?: string[];
}

export interface ActionOutput {
  name: string;
  label?: string;
  type?: (typeof VARIABLE_TYPES)[number];
  value: string;
}

export interface ActionDefinition {
  inputs: ActionInput[];
  steps: Step[];
  outputs: ActionOutput[];
}

export interface ActionSummary {
  sys_id: string;
  name: string;
  label?: string | null;
  description?: string | null;
  active: boolean;
  /** 게시한 버전 (없으면 초안만) */
  version?: number | null;
  inputs: { name: string; type: string; mandatory: boolean }[];
  outputs: WorkflowValue[];
  used_by: number;
}

export interface ActionDraft {
  definition: ActionDefinition;
  mod_count: number;
}

export interface ActionTestResult extends SimulationResult {
  outputs?: Record<string, unknown>;
}

export interface Draft {
  definition: WorkflowDefinition;
  /** 초안이 없으면 0 */
  mod_count: number;
}

export interface Problem {
  path: string;
  code: string;
  message: string;
}

export interface VersionInfo {
  sys_id: string;
  version: number;
  notes: string | null;
  published_by: string | null;
  published_on: string | null;
  definition?: WorkflowDefinition;
}

export type WorkflowStatus = 'draft' | 'published' | 'inactive';

export interface WorkflowSummary {
  sys_id: string;
  name: string;
  table_name: string | null;
  description?: string | null;
  trigger?: TriggerType | null;
  status: WorkflowStatus;
  version?: number | null;
  has_draft: boolean;
  running: number;
  errors: number;
}

/** 값 선택기 한 줄 (`{{path}}`로 넣는다) */
export interface WorkflowValue {
  path: string;
  type: string;
  label?: string;
  reference?: string;
}

export interface SimulationRequest {
  definition?: WorkflowDefinition;
  sys_id?: string;
  values?: Record<string, unknown>;
  inputs?: Record<string, unknown>;
  /** 작업 스텝 id → 결과 id (없으면 첫 결과) */
  outcomes?: Record<string, string>;
  /** 결재 스텝 id → 결과 (없으면 approved) */
  approvals?: Record<string, ApprovalResultName>;
  /** 조건·이벤트 wait 스텝 id → 충족(met, 기본) 또는 최대 시간 지남(timed_out) */
  waits?: Record<string, 'met' | 'timed_out'>;
  /** 이벤트 트리거의 시험 값 */
  event?: { parm1?: string; parm2?: string };
}

export interface SimulatedStep {
  step_id: string;
  step_type: string | null;
  action: string | null;
  status: string;
  inputs: unknown;
  outputs: unknown;
  error: string | null;
}

export interface SimulatedChange {
  table: string;
  sys_id: string;
  operation: 'insert' | 'update' | 'delete';
  fields?: Record<string, unknown>;
}

export interface SimulatedEffect {
  kind: 'outbound' | 'email' | 'job';
  target: string | null;
  summary: string | null;
}

export interface SimulationResult {
  started: boolean;
  status?: string;
  error?: string;
  timed_out: boolean;
  run_as?: string;
  system_steps?: string[];
  steps: SimulatedStep[];
  changes?: SimulatedChange[];
  effects?: SimulatedEffect[];
}

const base = (id: string) => `/api/v1/workflow/${encodeURIComponent(id)}`;
const post = (body: unknown): RequestInit => ({
  method: 'POST',
  body: JSON.stringify(body),
});

export const workflowKeys = {
  all: ['workflow'] as const,
  list: ['workflow', 'list'] as const,
  draft: (id: string) => ['workflow', id, 'draft'] as const,
  versions: (id: string) => ['workflow', id, 'versions'] as const,
  values: (id: string, step: string | null, definition: string) => ['workflow', id, 'values', step, definition] as const,
};

export const fetchWorkflows = (): Promise<WorkflowSummary[]> =>
  apiFetch<{ workflows: WorkflowSummary[] }>('/api/v1/workflow').then((r) => r.workflows);

export const copyWorkflow = (id: string, name: string): Promise<string> =>
  apiFetch<{ sys_id: string }>(`${base(id)}/copy`, post({ name })).then((r) => r.sys_id);

export const fetchDraft = (id: string): Promise<Draft> => apiFetch<Draft>(`${base(id)}/draft`);

export const saveDraft = (id: string, definition: WorkflowDefinition, modCount: number): Promise<Draft> =>
  apiFetch<Draft>(`${base(id)}/draft`, {
    method: 'PUT',
    body: JSON.stringify({ definition, mod_count: modCount }),
  });

export const validateWorkflow = (id: string, definition: WorkflowDefinition): Promise<Problem[]> =>
  apiFetch<{ errors: Problem[] }>(`${base(id)}/validate`, post({ definition })).then((r) => r.errors);

export const publishWorkflow = (id: string, notes: string, fromVersion?: number): Promise<VersionInfo> =>
  apiFetch<VersionInfo>(`${base(id)}/publish`, post(fromVersion === undefined ? { notes } : { notes, from_version: fromVersion }));

export const fetchVersions = (id: string): Promise<VersionInfo[]> =>
  apiFetch<{ versions: VersionInfo[] }>(`${base(id)}/versions`).then((r) => r.versions);

export const fetchVersion = (id: string, version: number): Promise<VersionInfo> => apiFetch<VersionInfo>(`${base(id)}/versions/${version}`);

export const fetchValues = (id: string, definition: WorkflowDefinition, step: string | null): Promise<WorkflowValue[]> =>
  apiFetch<{ values: WorkflowValue[] }>(`${base(id)}/values`, post({ definition, step })).then((r) => r.values);

export const simulateWorkflow = (id: string, request: SimulationRequest): Promise<SimulationResult> =>
  apiFetch<SimulationResult>(`${base(id)}/simulate`, post(request));

const actionBase = (id: string) => `/api/v1/workflow/action/${encodeURIComponent(id)}`;

export const actionKeys = {
  all: ['workflow-action'] as const,
  list: ['workflow-action', 'list'] as const,
  draft: (id: string) => ['workflow-action', id, 'draft'] as const,
  versions: (id: string) => ['workflow-action', id, 'versions'] as const,
  usage: (id: string) => ['workflow-action', id, 'usage'] as const,
  values: (id: string, step: string | null, definition: string) => ['workflow-action', id, 'values', step, definition] as const,
};

export const fetchActions = (): Promise<ActionSummary[]> =>
  apiFetch<{ actions: ActionSummary[] }>('/api/v1/workflow/action').then((r) => r.actions);

export const fetchActionDraft = (id: string): Promise<ActionDraft> => apiFetch<ActionDraft>(`${actionBase(id)}/draft`);

export const saveActionDraft = (id: string, definition: ActionDefinition, modCount: number): Promise<ActionDraft> =>
  apiFetch<ActionDraft>(`${actionBase(id)}/draft`, {
    method: 'PUT',
    body: JSON.stringify({ definition, mod_count: modCount }),
  });

export const validateAction = (id: string, definition: ActionDefinition): Promise<Problem[]> =>
  apiFetch<{ errors: Problem[] }>(`${actionBase(id)}/validate`, post({ definition })).then((r) => r.errors);

export const publishAction = (id: string, notes: string): Promise<VersionInfo> => apiFetch<VersionInfo>(`${actionBase(id)}/publish`, post({ notes }));

export const fetchActionVersions = (id: string): Promise<VersionInfo[]> =>
  apiFetch<{ versions: VersionInfo[] }>(`${actionBase(id)}/versions`).then((r) => r.versions);

export const fetchActionUsage = (id: string): Promise<{ sys_id: string; name: string }[]> =>
  apiFetch<{ workflows: { sys_id: string; name: string }[] }>(`${actionBase(id)}/usage`).then((r) => r.workflows);

export const fetchActionValues = (id: string, definition: ActionDefinition, step: string | null): Promise<WorkflowValue[]> =>
  apiFetch<{ values: WorkflowValue[] }>(`${actionBase(id)}/values`, post({ definition, step })).then((r) => r.values);

export const testAction = (id: string, definition: ActionDefinition, inputs: Record<string, unknown>): Promise<ActionTestResult> =>
  apiFetch<ActionTestResult>(`${actionBase(id)}/simulate`, post({ definition, inputs }));

// ---------------------------------------------------------------- 저장한 시험 (M8.4e-2a)

/** 저장한 시험의 조건: 모의 실행 요청에서 정의를 뺀 것 */
export type SavedTestRequest = Omit<SimulationRequest, 'definition'>;

/** 기대 결과: 적은 항목만 비교한다 */
export interface SavedTestExpected {
  /** 끝 상태 (시작하지 않았으면 not_started) */
  status?: string;
  /** 지나간 단계 (순서대로) */
  stages?: string[];
  /** 지나야 하는 스텝 */
  steps?: string[];
  /** 대상 레코드의 마지막 필드 값 */
  values?: Record<string, string>;
}

export interface SavedTest {
  sys_id: string;
  name: string;
  active: boolean;
  request: SavedTestRequest | null;
  expected: SavedTestExpected | null;
  last_result: 'passed' | 'failed' | null;
  last_message: string | null;
  last_run_on: string | null;
}

export interface TestMismatch {
  path: string;
  expected?: unknown;
  actual?: unknown;
}

export interface TestResult {
  sys_id: string;
  name: string;
  passed: boolean;
  error?: string;
  mismatches: TestMismatch[];
}

export const testKeys = {
  list: (workflow: string) => ['workflow', workflow, 'tests'] as const,
};

export const runTests = (id: string, definition?: WorkflowDefinition): Promise<TestResult[]> =>
  apiFetch<{ results: TestResult[] }>(`${base(id)}/tests/run`, post(definition ? { definition } : {})).then((r) => r.results);

/** 모의 실행 결과 → 기대 결과 (끝 상태, 지나간 단계·스텝, 대상 레코드에서 바뀐 필드) */
export function expectedFrom(definition: WorkflowDefinition, request: SavedTestRequest, r: SimulationResult): SavedTestExpected {
  const stages = r.steps.filter((s) => s.step_type === 'stage').map((s) => s.step_id);
  const steps = r.steps.filter((s) => s.step_type !== 'stage' && s.status === 'completed').map((s) => s.step_id);
  const table = definition.trigger.table;
  const target = (r.changes ?? []).find(
    (c) => c.table === table && (request.sys_id ? c.sys_id === request.sys_id : c.operation === 'insert'),
  );
  const values: Record<string, string> = {};
  for (const [k, v] of Object.entries(target?.fields ?? {})) {
    if (v !== null && v !== undefined && v !== '') values[k] = typeof v === 'object' ? JSON.stringify(v) : String(v as string | number | boolean);
  }
  return { status: r.started ? r.status : 'not_started', stages, steps, values };
}

// ---------------------------------------------------------------- 실행 관리 (M8.4e-1)

export interface RunStep {
  sys_id: string;
  step_id: string;
  step_type: string;
  action?: string;
  status: string;
  run_user?: string;
  inputs?: unknown;
  outputs?: unknown;
  error?: string;
  started_on?: string;
  ended_on?: string;
}

export interface RunChild {
  sys_id: string;
  status: string;
  error?: string;
  started_on?: string;
  ended_on?: string;
}

export interface RunDetail {
  sys_id: string;
  workflow: string;
  workflow_name?: string;
  version?: number;
  /** 사용자 정의 액션의 실행이면 액션 이름 (정의는 액션 정의) */
  action?: string;
  table_name?: string;
  document?: string;
  status: string;
  stage?: string;
  error?: string;
  trigger_type?: string;
  started_by?: string;
  run_as?: string;
  /** 실제 실행 시험이면 시험한 사람 (버전 없이 시험한 초안을 실행했다, M8.4e-2b) */
  live_test_by?: string;
  parent_run?: string;
  started_on?: string;
  ended_on?: string;
  definition?: WorkflowDefinition | ActionDefinition;
  steps: RunStep[];
  truncated: boolean;
  children: RunChild[];
  operations: { retry: boolean; skip: boolean; skip_step?: string; cancel: boolean };
}

export type RunOperation = 'retry' | 'skip' | 'cancel';

export const runKeys = {
  all: ['workflow-run'] as const,
  detail: (id: string) => ['workflow-run', id] as const,
};

const runBase = (id: string) => `/api/v1/workflow/run/${encodeURIComponent(id)}`;

export const fetchRun = (id: string): Promise<RunDetail> => apiFetch<RunDetail>(runBase(id));

export const operateRun = (id: string, operation: RunOperation, reason: string): Promise<RunDetail> =>
  apiFetch<RunDetail>(`${runBase(id)}/${operation}`, post({ reason }));

// ---------------------------------------------------------------- 실제 실행 시험 (M8.4e-2b)

export const liveTestKeys = { status: ['workflow-live-test'] as const };

/** 실제 실행 시험을 쓸 수 있는지 (속성이 켜 있고 admin) */
export const liveTestStatus = (): Promise<{ enabled: boolean }> => apiFetch<{ enabled: boolean }>('/api/v1/workflow/live-test');

/** 저장한 초안을 실제로 실행한다. 메일은 시험하는 사람에게만 간다 */
export const startLiveTest = (id: string, body: { sys_id?: string; inputs?: Record<string, unknown> }): Promise<{ run: string }> =>
  apiFetch<{ run: string }>(`${base(id)}/live-test`, post(body));

// ---------------------------------------------------------------- 업무 화면 (M8.4c-2)

export interface StageProgress {
  id: string;
  label: string;
  state: 'done' | 'current' | 'pending';
  completed_by?: string;
  completed_on?: string;
  entered_on?: string;
  assignee?: string;
}

export interface RunProgress {
  run: string;
  workflow: string;
  name: string | null;
  status: string;
  /** 결재를 기다리는 중이면 결재 문서 */
  approval?: string;
  stages: StageProgress[];
}

export interface TaskOutcomeView {
  id: string;
  label: string;
  comment_required: boolean;
  mandatory_fields?: string[];
  choose_next: boolean;
  /** 다음 담당자로 고를 수 있는 그룹 이름 (없으면 모든 그룹) */
  groups?: string[];
}

export interface WorkflowTask {
  sys_id: string;
  label: string;
  state: 'open' | 'completed' | 'cancelled';
  step_id: string;
  workflow: string;
  workflow_name?: string;
  table_name?: string;
  document?: string;
  display?: string;
  assigned_to?: string;
  assigned_to_name?: string;
  assignment_group?: string;
  assignment_group_name?: string;
  outcome?: string;
  outcomes?: TaskOutcomeView[];
  created: string;
  completed_on?: string;
  due_on?: string;
  overdue?: boolean;
  can_complete: boolean;
  can_claim: boolean;
  can_assign: boolean;
}

export interface RecordWorkflow {
  runs: { sys_id: string; workflow: string; name: string | null; status: string; stage: string | null; started_on: string }[];
  manual: { sys_id: string; name: string }[];
  tasks: WorkflowTask[];
  progress?: RunProgress | null;
}

export interface HistoryEntry {
  type: 'stage' | 'task' | 'cancelled';
  label: string;
  outcome?: string;
  by?: string;
  on: string;
}

export interface RunHistory {
  run: string;
  name: string | null;
  status: string;
  started_on: string;
  ended_on?: string;
  entries: HistoryEntry[];
}

export type TaskFilter = 'mine' | 'group' | 'done';
export const TASK_FILTERS: TaskFilter[] = ['mine', 'group', 'done'];

export interface TaskList {
  tasks: WorkflowTask[];
  counts: { mine: number; group: number };
}

export interface CompleteTaskInput {
  outcome: string;
  comments?: string;
  fields?: Record<string, unknown>;
  next?: { user?: string; group?: string };
}

export const taskKeys = {
  all: ['workflow', 'task'] as const,
  list: (filter: TaskFilter) => ['workflow', 'task', filter] as const,
  record: (table: string, sysId: string) => ['workflow', 'task', 'record', table, sysId] as const,
  history: (table: string, sysId: string) => ['workflow', 'task', 'history', table, sysId] as const,
  stages: (table: string, ids: string[]) => ['workflow', 'task', 'stages', table, ids] as const,
};

const record = (table: string, sysId: string) => `/api/v1/workflow/record/${encodeURIComponent(table)}/${encodeURIComponent(sysId)}`;
const task = (id: string) => `/api/v1/workflow/task/${encodeURIComponent(id)}`;

export const fetchRecordWorkflow = (table: string, sysId: string): Promise<RecordWorkflow> => apiFetch<RecordWorkflow>(record(table, sysId));

export const fetchRecordHistory = (table: string, sysId: string): Promise<RunHistory[]> =>
  apiFetch<{ runs: RunHistory[] }>(`${record(table, sysId)}/history`).then((r) => r.runs);

export const fetchTasks = (filter: TaskFilter): Promise<TaskList> => apiFetch<TaskList>(`/api/v1/workflow/task?filter=${filter}`);

export const claimTask = (id: string): Promise<unknown> => apiFetch<unknown>(`${task(id)}/claim`, post({}));

export const completeTask = (id: string, input: CompleteTaskInput): Promise<unknown> => apiFetch<unknown>(`${task(id)}/complete`, post(input));

export const startWorkflow = (id: string, table: string, sysId: string): Promise<{ run: string }> =>
  apiFetch<{ run: string }>(`${base(id)}/start`, post({ table, sys_id: sysId, inputs: {} }));

/** 목록의 현재 단계 컬럼: sys_id → 단계 이름 (읽을 수 있고 단계가 있는 레코드만) */
export const fetchStageLabels = (table: string, ids: string[]): Promise<Record<string, string>> =>
  apiFetch<{ stages: Record<string, string> }>('/api/v1/workflow/stages', post({ table, ids })).then((r) => r.stages);
