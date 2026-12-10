import { apiFetch } from './http';

/** 워크플로우 API (P-13 §14.1·§14.2) */

export type TriggerType = 'record_created' | 'record_updated' | 'record_created_or_updated' | 'manual' | 'api';
export const TRIGGER_TYPES: TriggerType[] = ['record_created', 'record_updated', 'record_created_or_updated', 'manual', 'api'];
export const FREQUENCIES = ['on_match', 'on_change', 'first_only', 'every'] as const;
export const IF_RUNNING = ['skip', 'restart', 'parallel'] as const;
export const SOURCES = ['all', 'ui', 'api'] as const;
export const VARIABLE_TYPES = ['string', 'integer', 'boolean', 'reference'] as const;
export const OPERATORS = ['=', '!=', '>', '>=', '<', '<=', 'empty', 'not_empty', 'contains'] as const;
export type ActionName = 'lookup_record' | 'lookup_records' | 'create_record' | 'update_record' | 'delete_record';
export const ACTIONS: ActionName[] = ['lookup_record', 'lookup_records', 'create_record', 'update_record', 'delete_record'];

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
  query?: string;
  limit?: number;
  sys_id?: string;
  values?: Record<string, string>;
}

export interface ActionStep {
  id: string;
  type: 'action';
  action: ActionName;
  inputs: ActionInputs;
  run_as_system?: boolean;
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

export const ASSIGNEE_TYPES = ['user', 'group', 'field', 'role', 'rule', 'manual'] as const;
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

export type Step = ActionStep | IfStep | EndStep | UserTaskStep | ApprovalStep | GoToStageStep;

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
