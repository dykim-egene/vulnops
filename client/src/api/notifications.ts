import { apiFetch } from './http';

/** 알림 플랫폼 API (P-12 §B.6·B.8) */

export interface NotificationVariable {
  /** 넣을 글자 (`${…}`) */
  variable: string;
  label: string;
  group: string;
}

export interface NotificationVariables {
  table: string | null;
  /** 미리보기에서 레코드를 검색할 필드 */
  displayField: string | null;
  variables: NotificationVariable[];
}

export interface VariablesInput {
  table?: string;
  sendWhen?: string;
  variables?: string[];
  layout?: boolean;
}

export const getNotificationVariables = (input: VariablesInput): Promise<NotificationVariables> => {
  const params = new URLSearchParams();
  if (input.table) params.set('table', input.table);
  if (input.sendWhen) params.set('send_when', input.sendWhen);
  for (const v of input.variables ?? []) params.append('variables', v);
  if (input.layout) params.set('layout', 'true');
  return apiFetch<NotificationVariables>(`/api/v1/notifications/variables?${params.toString()}`);
};

export interface PreviewInput {
  notification?: string;
  template?: string;
  document?: string;
  recipient: string;
}

export interface NotificationPreview {
  subject: string | null;
  /** 서버가 만든 HTML. 화면에서는 다시 정제해서 보여 준다 */
  html: string | null;
  text: string | null;
  /** 받는 사람이 레코드를 읽을 수 없으면 `no_access` */
  skipped: string | null;
}

export const previewNotification = (input: PreviewInput): Promise<NotificationPreview> =>
  apiFetch<NotificationPreview>('/api/v1/notifications/preview', {
    method: 'POST',
    body: JSON.stringify(input),
  });

export interface NotificationPreference {
  sysId: string;
  name: string;
  description: string | null;
  mandatory: boolean;
  enabled: boolean;
}

export const getNotificationPreferences = (): Promise<NotificationPreference[]> =>
  apiFetch<NotificationPreference[]>('/api/v1/notifications/preferences');

export const setNotificationPreference = async (sysId: string, enabled: boolean): Promise<void> => {
  await apiFetch<unknown>(`/api/v1/notifications/preferences/${encodeURIComponent(sysId)}`, {
    method: 'PUT',
    body: JSON.stringify({ enabled }),
  });
};
