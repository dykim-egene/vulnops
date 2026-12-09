import { apiFetch } from './http';

/** 메일 플랫폼 API (P-12 §B.8, admin) */

export interface MailStatus {
  /** 환경과 고객 설정 중 더 제한적인 방식 */
  mode: 'off' | 'test' | 'on';
  limitedByEnvironment: boolean;
  serverReady: boolean;
  testAddress: string | null;
}

export const getMailStatus = (): Promise<MailStatus> => apiFetch<MailStatus>('/api/v1/email/status');

/** 로그인한 본인에게 시험 메일을 보낸다. 등록한 메일의 sys_id를 돌려준다 */
export const sendTestEmail = async (): Promise<string> =>
  (await apiFetch<{ sysId: string }>('/api/v1/email/test', { method: 'POST' })).sysId;

/** 실패했거나 확인이 필요한 메일을 다시 보낸다 */
export const resendEmail = async (sysId: string): Promise<void> => {
  await apiFetch<unknown>(`/api/v1/email/${encodeURIComponent(sysId)}/resend`, { method: 'POST' });
};
