import { apiFetch } from './http';
import type { FieldValue, DisplayRecord } from './table';
import type { FormBundle } from './ui';

/** 포털 API (P-15 §B.5). 문구는 서버가 사용자 언어로 바꿔서 준다 */

export interface PortalLink {
  title: string;
  description: string | null;
  /** `/portal/…`·`/p/{id}`만 (서버가 저장할 때 검사) */
  url: string;
}

export interface PortalCategory {
  sys_id: string;
  title: string;
  description: string | null;
  icon: string | null;
  form_count: number;
}

export interface MyRequest {
  table: string;
  sys_id: string;
  number: string | null;
  title: string;
  state: string | null;
  state_display: string | null;
  closed: boolean;
  created_on: string | null;
  updated_on: string | null;
}

export interface PortalHome {
  links: PortalLink[];
  categories: PortalCategory[];
  /** 분류 없는 양식 수 */
  uncategorized: number;
  /** 내 요청 최근 5건 */
  requests: MyRequest[];
}

export interface FormSummary {
  form_id: string;
  title: string;
  description: string | null;
  category: string | null;
}

/** 질문 타입 (`sys_request_question.type` 선택지) */
export type QuestionType = 'string' | 'text' | 'integer' | 'boolean' | 'choice' | 'reference' | 'date' | 'date_time' | 'email' | 'label';

export interface Question {
  name: string;
  label: string;
  help: string | null;
  type: QuestionType | string;
  mandatory: boolean;
  default_value: string | null;
  choices: { value: string; label: string }[] | null;
  reference_table: string | null;
  max_length: number | null;
  /** 참조 대상 테이블의 표시 필드 (자동완성 검색 대상) */
  reference_display: string | null;
  /** 참조 기본값의 표시 값 (제출자가 읽을 수 없으면 null) */
  default_display: string | null;
}

export interface FormDefinition {
  form_id: string;
  title: string;
  description: string | null;
  category: string | null;
  questions: Question[];
}

export interface Submitted {
  table: string;
  sys_id: string;
  number: string | null;
  message: string | null;
}

export interface MyRequestPage {
  rows: MyRequest[];
  total_count: number;
}

/** 한 건 보기: 읽기 전용 폼 번들(스크립트·정책 없음) + 값 */
export interface RequestDetail {
  form: FormBundle;
  record: DisplayRecord;
  summary: MyRequest;
}

export type RequestState = 'open' | 'closed' | '';

export const MY_REQUESTS_PAGE = 20;

export function fetchPortalHome(): Promise<PortalHome> {
  return apiFetch<PortalHome>('/api/v1/portal/home');
}

/** @param category 분류 sys_id, `none`이면 분류 없는 양식, 빈 값이면 전체 */
export function fetchPortalForms(category = ''): Promise<FormSummary[]> {
  const query = category ? `?category=${encodeURIComponent(category)}` : '';
  return apiFetch<FormSummary[]>(`/api/v1/portal/forms${query}`);
}

export function fetchFormDefinition(formId: string): Promise<FormDefinition> {
  return apiFetch<FormDefinition>(`/api/v1/portal/forms/${encodeURIComponent(formId)}`);
}

/** 관리 화면 미리보기 (admin): 저장된 양식을 `lang` 언어로. 비활성 양식도 보인다 (P-15 §C.4) */
export function fetchFormPreview(sysId: string, lang: string): Promise<FormDefinition> {
  return apiFetch<FormDefinition>(`/api/v1/portal/forms/preview/${encodeURIComponent(sysId)}?lang=${encodeURIComponent(lang)}`);
}

export function submitForm(formId: string, answers: Record<string, FieldValue>): Promise<Submitted> {
  return apiFetch<Submitted>(`/api/v1/portal/forms/${encodeURIComponent(formId)}/submit`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ answers }),
  });
}

export function fetchMyRequests(state: RequestState, offset: number, limit = MY_REQUESTS_PAGE): Promise<MyRequestPage> {
  const params = new URLSearchParams({ offset: String(offset), limit: String(limit) });
  if (state) params.set('state', state);
  return apiFetch<MyRequestPage>(`/api/v1/portal/requests?${params.toString()}`);
}

export function fetchRequestDetail(table: string, sysId: string): Promise<RequestDetail> {
  return apiFetch<RequestDetail>(`/api/v1/portal/requests/${encodeURIComponent(table)}/${encodeURIComponent(sysId)}`);
}
