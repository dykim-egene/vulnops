import { apiFetch } from './http';

/** 범용 렌더러 번들 API 타입 (P-08 §5.2, P-09 §7.3). snake_case는 서버 응답 그대로. */

export interface Choice {
  value: string;
  label: string;
  inactive: boolean;
}

export interface FieldInfo {
  label: string;
  /** 딕셔너리 internal_type */
  type: string;
  mandatory: boolean;
  read_only: boolean;
  max_length: number | null;
  choices: Choice[] | null;
  reference: string | null;
  /** 참조 대상 테이블의 표시 필드 (자동완성 검색 대상) */
  reference_display: string | null;
  attributes: Record<string, string>;
  default_value: string | null;
  auto_number: boolean;
  can_read: boolean;
  can_write: boolean;
}

export type LayoutElement =
  | { field: string; span?: 'full' }
  | { type: 'spacer'; span?: 'full' }
  | { type: 'annotation'; text: string; span?: 'full' };

export interface LayoutSection {
  id: string;
  title: string | null;
  columns: 1 | 2;
  elements: LayoutElement[];
}

export interface RelatedListRef {
  table: string;
  field: string;
  label: string;
  view: string;
}

export interface FormLayout {
  version: 1;
  sections: LayoutSection[];
  related_lists?: RelatedListRef[];
}

export interface FormBundle {
  table: string;
  label: string;
  view: string;
  resolved_from: string;
  display_field: string | null;
  layout: FormLayout;
  fields: Record<string, FieldInfo>;
  permissions: { create: boolean; write: boolean; delete: boolean };
  related_lists: RelatedListRef[];
  tabs: { history: boolean; versions: boolean };
}

export interface ListColumn {
  field: string;
  label: string;
  type: string;
  reference: string | null;
  sortable: boolean;
}

export interface FilterField {
  field: string;
  label: string;
  type: string;
  choices: Choice[] | null;
  reference: string | null;
  reference_display: string | null;
}

export interface ListBundle {
  table: string;
  label: string;
  view: string;
  view_sys_id: string | null;
  display_field: string | null;
  columns: ListColumn[];
  available_fields: ListColumn[];
  default_order: string;
  page_size: number;
  personalized: boolean;
  permissions: { create: boolean; delete: boolean };
  filter_fields: FilterField[];
}

export interface AuditChange {
  field: string;
  label: string;
  old: string | null;
  new: string | null;
  old_display: string | null;
  new_display: string | null;
}

export interface AuditEntry {
  checkpoint: number;
  operation: string;
  user: string;
  reason: string | null;
  sys_created_on: string;
  changes: AuditChange[];
}

function withQuery(path: string, params: Record<string, string | number | undefined>): string {
  const s = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== '') s.set(k, String(v));
  const q = s.toString();
  return q ? `${path}?${q}` : path;
}

export function fetchFormBundle(table: string, view: string, sysId?: string): Promise<FormBundle> {
  return apiFetch<FormBundle>(withQuery(`/api/v1/ui/form/${encodeURIComponent(table)}`, { view, sys_id: sysId }));
}

export function fetchListBundle(table: string, view: string): Promise<ListBundle> {
  return apiFetch<ListBundle>(withQuery(`/api/v1/ui/list/${encodeURIComponent(table)}`, { view }));
}

export function fetchAudit(table: string, sysId: string, limit: number, offset: number): Promise<AuditEntry[]> {
  return apiFetch<AuditEntry[]>(
    withQuery(`/api/v1/audit/${encodeURIComponent(table)}/${encodeURIComponent(sysId)}`, { limit, offset }),
  );
}
