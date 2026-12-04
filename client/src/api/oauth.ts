import { apiFetch } from './http';

/** `POST /api/v1/oauth/clients/{sys_id}/secret`의 `result` (P-10 §5.2). secret 평문은 이 응답에만 있다 */
export interface IssuedSecret {
  client_id: string;
  client_secret: string;
}

export function issueClientSecret(sysId: string): Promise<IssuedSecret> {
  return apiFetch<IssuedSecret>(`/api/v1/oauth/clients/${encodeURIComponent(sysId)}/secret`, { method: 'POST' });
}
