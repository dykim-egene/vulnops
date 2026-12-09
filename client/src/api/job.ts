import { apiRequest } from './http';

/** 작업 큐·예약 작업 플랫폼 API (P-12 §A.5·A.8, admin) */

const post = async (path: string): Promise<void> => {
  await apiRequest<unknown>(path, { method: 'POST' });
};

/** 예약 작업을 지금 실행한다. 이미 실행 중이면 409 */
export const runScheduledJob = (sysId: string) => post(`/api/v1/jobs/scheduled/${encodeURIComponent(sysId)}/run`);

/** 실패했거나 확인이 필요한 작업을 다시 실행한다 */
export const retryJob = (sysId: string) => post(`/api/v1/jobs/${encodeURIComponent(sysId)}/retry`);

/** 대기 중인 작업을 취소한다 */
export const cancelJob = (sysId: string) => post(`/api/v1/jobs/${encodeURIComponent(sysId)}/cancel`);
