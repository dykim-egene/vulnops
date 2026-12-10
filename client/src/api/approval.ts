import { apiFetch } from './http';

/** 결재 API (P-23 §15) */

export type ApprovalBox = 'todo' | 'requested' | 'done' | 'cc';
export const APPROVAL_BOXES: ApprovalBox[] = ['todo', 'requested', 'done', 'cc'];

/** 결재함 한 줄. `approval`은 내 결재 요청 (요청한 문서함은 null) */
export interface ApprovalItem {
  request: string;
  approval: string | null;
  number: string;
  subject: string;
  state: string;
  approvalState: string | null;
  requestedBy: string | null;
  requestedOn: string | null;
  tableName: string;
  document: string;
  /** 기한이 지나 다시 알렸다 */
  overdue: boolean;
  /** 위임받은 요청이면 원결재자 이름 */
  onBehalfOf: string | null;
}

export interface ApprovalApprover {
  approval: string;
  approver: string;
  approverName: string | null;
  state: string;
  comments: string | null;
  decidedOn: string | null;
  /** 대결이면 결정한 대결자 이름 */
  decidedByName: string | null;
}

export interface ApprovalLine {
  sysId: string;
  order: number;
  kind: 'approve' | 'agree' | 'cc';
  rule: string;
  ruleValue: number | null;
  state: string;
  dueOn: string | null;
  overdueOn: string | null;
  allowFinal: boolean;
  agreeContinue: boolean;
  approvers: ApprovalApprover[];
}

export interface FieldPair {
  value: string | null;
  display_value: string | null;
}

export interface ApprovalDocument {
  sysId: string;
  number: string;
  subject: string;
  state: string;
  source: string;
  template: string | null;
  tableName: string;
  document: string;
  requestedBy: string;
  requestedByName: string | null;
  requestedOn: string | null;
  decidedOn: string | null;
  /** 요청 시점의 값 */
  snapshot: Record<string, FieldPair>;
  lines: ApprovalLine[];
  /** 내가 지금 결정할 요청 */
  myApproval: string | null;
  /** 위임받은 요청이면 원결재자 이름 */
  onBehalfOf: string | null;
  /** 내 요청의 칸이 전결을 허용한다 */
  canFinal: boolean;
  canWithdraw: boolean;
  /** 지금 값 (내가 읽을 수 있는 필드만) */
  current: Record<string, FieldPair>;
  recordReadable: boolean;
}

/** 요청할 수 있는 양식. `choose`는 요청자가 결재자를 골라야 하는 차수 */
export interface ApprovalTemplateOption {
  sysId: string;
  name: string;
  description: string | null;
  choose: number[];
}

export interface RecordApprovals {
  templates: ApprovalTemplateOption[];
  documents: ApprovalItem[];
}

export const fetchInbox = (box: ApprovalBox): Promise<ApprovalItem[]> =>
  apiFetch<{ items: ApprovalItem[] }>(`/api/v1/approval/inbox?box=${box}`).then((r) => r.items);

export const fetchTodoCount = (): Promise<number> =>
  apiFetch<{ todo: number }>('/api/v1/approval/inbox/count').then((r) => r.todo);

export const fetchApprovalDocument = (id: string): Promise<ApprovalDocument> =>
  apiFetch<ApprovalDocument>(`/api/v1/approval/${encodeURIComponent(id)}`);

export const fetchRecordApprovals = (table: string, sysId: string): Promise<RecordApprovals> =>
  apiFetch<RecordApprovals>(`/api/v1/approval/record/${encodeURIComponent(table)}/${encodeURIComponent(sysId)}`);

export interface NewApprovalRequest {
  template: string;
  table: string;
  document: string;
  /** 요청할 때 고른 결재자 {차수: 사용자} */
  approvers?: Record<number, string[]>;
}

export const requestApproval = (input: NewApprovalRequest): Promise<ApprovalDocument> =>
  apiFetch<ApprovalDocument>('/api/v1/approval', { method: 'POST', body: JSON.stringify(input) });

export const decideApproval = (approval: string, approve: boolean, comments: string): Promise<undefined> =>
  apiFetch<undefined>(`/api/v1/approval/${encodeURIComponent(approval)}/${approve ? 'approve' : 'reject'}`, {
    method: 'POST',
    body: JSON.stringify({ comments: comments.trim() === '' ? null : comments }),
  });

/** 전결 승인 (§9) */
export const finalApproveApproval = (approval: string, comments: string): Promise<undefined> =>
  apiFetch<undefined>(`/api/v1/approval/${encodeURIComponent(approval)}/final_approve`, {
    method: 'POST',
    body: JSON.stringify({ comments: comments.trim() === '' ? null : comments }),
  });

export interface BulkApprovalResult {
  approval: string;
  ok: boolean;
  code: string | null;
  message: string | null;
}

/** 일괄 승인 (§14): 건마다 따로 저장하고 건별 결과를 돌려준다 */
export const BULK_APPROVE_MAX = 100;

export const bulkApprove = (approvals: string[]): Promise<BulkApprovalResult[]> =>
  apiFetch<{ results: BulkApprovalResult[] }>('/api/v1/approval/bulk_approve', {
    method: 'POST',
    body: JSON.stringify({ approvals }),
  }).then((r) => r.results);

export const withdrawApproval = (request: string): Promise<undefined> =>
  apiFetch<undefined>(`/api/v1/approval/${encodeURIComponent(request)}/withdraw`, { method: 'POST' });

/** 결재 화면이 공유하는 쿼리 키 */
export const approvalKeys = {
  all: ['approval'] as const,
  count: ['approval', 'count'] as const,
  inbox: (box: ApprovalBox) => ['approval', 'inbox', box] as const,
  document: (id: string) => ['approval', 'document', id] as const,
  record: (table: string, sysId: string) => ['approval', 'record', table, sysId] as const,
};
