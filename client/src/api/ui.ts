import { apiFetch, publicFetch } from './http';

/** 범용 렌더러 번들 API 타입 (P-08 §5.2, P-09 §7.3). snake_case는 서버 응답 그대로. */

export interface Choice {
  value: string;
  label: string;
  inactive: boolean;
}

export interface FieldInfo {
  /** 필드를 정의한 테이블 (상속받은 필드면 부모). 화면에서 만든 가짜 필드에는 없다 */
  table?: string;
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
  /** approval: 결재 탭, approvalLines: 결재 양식의 결재선 편집 패널 (P-23 §7), workflow: 진행 표시줄·작업 버튼·진행 기록 탭 (P-13), sla: SLA 영역 (P-16) */
  tabs: { history: boolean; versions: boolean; approval?: boolean; approvalLines?: boolean; workflow?: boolean; sla?: boolean };
  /** P-08 §7: order 오름차순 (뒤의 정책이 이긴다) */
  ui_policies: UiPolicy[];
  /** P-08 §8: order 오름차순 */
  client_scripts: ClientScriptDef[];
  /** 전역(`global=true`) UI Script, 이름순 (P-08 §8.4) */
  ui_scripts: UiScriptDef[];
}

/** UI Policy 액션 값 (`leave` = 바꾸지 않음) */
export type PolicyFlag = 'true' | 'false' | 'leave';

export interface UiPolicyAction {
  field: string;
  visible: PolicyFlag;
  mandatory: PolicyFlag;
  read_only: PolicyFlag;
}

export interface UiPolicy {
  sys_id: string;
  table: string;
  short_description: string;
  conditions: string | null;
  on_load: boolean;
  reverse_if_false: boolean;
  order: number;
  actions: UiPolicyAction[];
}

export type ClientScriptType = 'onLoad' | 'onChange' | 'onSubmit';

export interface ClientScriptDef {
  sys_id: string;
  name: string;
  type: ClientScriptType;
  field: string | null;
  order: number;
  script: string | null;
  /** Messages 필드에 적힌 키 → 사용자 언어 문구 (P-19 §4) */
  messages?: Record<string, string>;
}

export interface UiScriptDef {
  sys_id: string;
  name: string;
  script: string | null;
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

/** 폼 디자이너용: 레이아웃 문구를 번역하지 않은 원문으로 받는다 (번역문을 원문으로 저장하지 않도록, P-19) */
export function fetchDesignerBundle(table: string, view: string): Promise<FormBundle> {
  return apiFetch<FormBundle>(withQuery(`/api/v1/ui/form/${encodeURIComponent(table)}`, { view, source_layout: 'true' }));
}

export function fetchListBundle(table: string, view: string): Promise<ListBundle> {
  return apiFetch<ListBundle>(withQuery(`/api/v1/ui/list/${encodeURIComponent(table)}`, { view }));
}

export function fetchAudit(table: string, sysId: string, limit: number, offset: number): Promise<AuditEntry[]> {
  return apiFetch<AuditEntry[]>(
    withQuery(`/api/v1/audit/${encodeURIComponent(table)}/${encodeURIComponent(sysId)}`, { limit, offset }),
  );
}

/** client_callable Script Include 호출 (P-06 `/ajax`, 사용자 권한·execute ACL). Client Script `form.callInclude`용 */
export function callAjax(apiName: string, method: string, params: unknown): Promise<unknown> {
  return apiFetch<unknown>(`/api/v1/ajax/${encodeURIComponent(apiName)}/${encodeURIComponent(method)}`, {
    method: 'POST',
    body: JSON.stringify(params ?? {}),
  });
}

/** UI 페이지 내용 (P-20 §7) */
export interface UiPage {
  page_id: string;
  title: string;
  access: 'authenticated' | 'public';
  show_shell: boolean;
  html: string | null;
  css: string | null;
  script: string | null;
  /** 사용자 언어로 바꾼 `getMessage` 문구 */
  messages: Record<string, string>;
}

/** 로그인하지 않고 보는 공개 페이지. 그 밖의 페이지는 있는지도 알 수 없게 모두 같은 404 */
export function fetchPublicPage(pageId: string): Promise<UiPage> {
  return publicFetch<UiPage>(`/api/v1/public/page/${encodeURIComponent(pageId)}`);
}

/** 없는 페이지·비활성·권한 없음은 모두 404 `PAGE_NOT_FOUND` */
export function fetchUiPage(pageId: string): Promise<UiPage> {
  return apiFetch<UiPage>(`/api/v1/ui/page/${encodeURIComponent(pageId)}`);
}
