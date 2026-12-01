import { apiFetch } from './http';

/** `GET/PUT /api/v1/updateset/current`의 `result` (P-07 §6) */
export interface CurrentUpdateSet {
  sysId: string | null;
  name: string | null;
  state: string | null;
  application: string | null;
}

/** 선택 가능한 Update Set (Table API `sys_update_set`, 진행 중만) */
export interface UpdateSetOption {
  sys_id: string;
  name: string;
}

export function fetchCurrentUpdateSet(): Promise<CurrentUpdateSet> {
  return apiFetch<CurrentUpdateSet>('/api/v1/updateset/current');
}

export function fetchInProgressUpdateSets(): Promise<UpdateSetOption[]> {
  const params = new URLSearchParams({
    query: 'state=in_progress^ORDERBYname',
    fields: 'sys_id,name',
    limit: '100',
  });
  return apiFetch<UpdateSetOption[]>(`/api/v1/table/sys_update_set?${params.toString()}`);
}

export function setCurrentUpdateSet(sysId: string): Promise<CurrentUpdateSet> {
  return apiFetch<CurrentUpdateSet>('/api/v1/updateset/current', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ sysId }),
  });
}
