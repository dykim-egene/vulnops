import { apiFetch, apiFetchText } from "./http";

/** `GET/PUT /api/v1/updateset/current`의 `result` (P-07 §6) */
export interface CurrentUpdateSet {
  sysId: string | null;
  name: string | null;
  state: string | null;
  application: string | null;
  /** 세트의 스코프 이름 (Default는 스코프마다 하나씩 있다) */
  scope: string | null;
}

/** 선택기의 세트 (`GET /api/v1/updateset/in-progress`): 현재 스코프의 진행 중인 세트 */
export interface UpdateSetOption {
  sysId: string;
  name: string;
}

/** 현재 스코프 (P-07 §2). 기본은 global */
export interface CurrentScope {
  sysId: string;
  scope: string;
  name: string | null;
}

export function fetchCurrentUpdateSet(): Promise<CurrentUpdateSet> {
  return apiFetch<CurrentUpdateSet>("/api/v1/updateset/current");
}

export function fetchInProgressUpdateSets(): Promise<UpdateSetOption[]> {
  return apiFetch<UpdateSetOption[]>("/api/v1/updateset/in-progress");
}

export function fetchCurrentScope(): Promise<CurrentScope> {
  return apiFetch<CurrentScope>("/api/v1/updateset/scope");
}

/** 고를 수 있는 스코프. 테이블 권한이 없는 fulfiller도 쓸 수 있는 선택기 전용 API */
export function fetchScopes(): Promise<CurrentScope[]> {
  return apiFetch<CurrentScope[]>("/api/v1/updateset/scopes");
}

export function setCurrentScope(sysId: string): Promise<CurrentScope> {
  return apiFetch<CurrentScope>("/api/v1/updateset/scope", {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ sysId }),
  });
}

export function setCurrentUpdateSet(sysId: string): Promise<CurrentUpdateSet> {
  return apiFetch<CurrentUpdateSet>("/api/v1/updateset/current", {
    method: "PUT",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ sysId }),
  });
}

// ---------------------------------------------------------------- 이관·버전 (P-07 §6, P-08 §9.2)

/** `POST /remote/{id}/preview` 등의 `result`: 원격 세트 요약 + 문제 목록 */
export interface RemoteSummary {
  sysId: string;
  name: string;
  originEnv: string | null;
  scope: string | null;
  /** loaded / previewed / committed / backed_out */
  state: string;
  checksum: string | null;
  entryCount: number;
  problems: PreviewProblem[];
}

export type Resolution = "accept" | "skip";

export interface PreviewProblem {
  sysId: string;
  /** error / warning */
  type: string;
  code: string;
  description: string;
  table: string | null;
  targetSysId: string | null;
  /** 비어 있으면 해결할 수 없는 문제 */
  allowedResolutions: Resolution[];
  resolution: Resolution | null;
}

export interface RecordVersion {
  sysId: string;
  action: string;
  createdOn: string;
  createdBy: string;
  updateSet: string | null;
  remoteUpdateSet: string | null;
}

export interface VersionDiff {
  from: string;
  /** 버전 sys_id 또는 `current` */
  to: string;
  changes: { field: string; from: unknown; to: unknown }[];
}

const json = { "Content-Type": "application/json" };
const enc = encodeURIComponent;

export function completeUpdateSet(id: string): Promise<unknown> {
  return apiFetch(`/api/v1/updateset/${enc(id)}/complete`, { method: "POST" });
}

/** 패키지 JSON 본문 (다운로드용 문자열). 체크섬이 유지되도록 서버가 보낸 문자열을 그대로 쓴다 */
export function exportUpdateSet(id: string): Promise<string> {
  return apiFetchText(`/api/v1/updateset/${enc(id)}/export`);
}

/** Import는 서버가 `{result:{sysId,…}}`로 돌려준다 */
export function importUpdateSet(documentText: string): Promise<RemoteSummary> {
  return apiFetch<RemoteSummary>("/api/v1/updateset/import", {
    method: "POST",
    headers: json,
    body: documentText,
  });
}

export function previewRemote(id: string): Promise<RemoteSummary> {
  return apiFetch<RemoteSummary>(
    `/api/v1/updateset/remote/${enc(id)}/preview`,
    { method: "POST" },
  );
}

export function resolveProblem(
  id: string,
  problemId: string,
  resolution: Resolution,
): Promise<unknown> {
  return apiFetch(
    `/api/v1/updateset/remote/${enc(id)}/problems/${enc(problemId)}`,
    {
      method: "PATCH",
      headers: json,
      body: JSON.stringify({ resolution }),
    },
  );
}

export function commitRemote(id: string): Promise<RemoteSummary> {
  return apiFetch<RemoteSummary>(`/api/v1/updateset/remote/${enc(id)}/commit`, {
    method: "POST",
  });
}

export function backoutRemote(id: string): Promise<RemoteSummary> {
  return apiFetch<RemoteSummary>(
    `/api/v1/updateset/remote/${enc(id)}/backout`,
    { method: "POST" },
  );
}

export function fetchVersions(
  table: string,
  sysId: string,
): Promise<RecordVersion[]> {
  return apiFetch<RecordVersion[]>(
    `/api/v1/updateset/versions/${enc(table)}/${enc(sysId)}`,
  );
}

/** `to` 생략 = 현재 레코드와 비교 */
export function fetchVersionDiff(
  table: string,
  sysId: string,
  from: string,
  to?: string,
): Promise<VersionDiff> {
  const q = new URLSearchParams({ from });
  if (to) q.set("to", to);
  return apiFetch<VersionDiff>(
    `/api/v1/updateset/versions/${enc(table)}/${enc(sysId)}/diff?${q.toString()}`,
  );
}

export function restoreVersion(
  table: string,
  sysId: string,
  versionId: string,
): Promise<{ sysId: string; modCount: number }> {
  return apiFetch(
    `/api/v1/updateset/versions/${enc(table)}/${enc(sysId)}/restore`,
    {
      method: "POST",
      headers: json,
      body: JSON.stringify({ versionId }),
    },
  );
}

/** 원격 인스턴스의 완료된 Update Set (P-10 §6.7) */
export interface RemoteSourceSet {
  sys_id: string;
  name: string;
  scope: string | null;
  description: string | null;
  completed_on: string | null;
  entries: number;
}

export function testRemoteInstance(
  id: string,
): Promise<{ ok: boolean; sets: number }> {
  return apiFetch(`/api/v1/updateset/remote-instances/${enc(id)}/test`, {
    method: "POST",
  });
}

export function fetchRemoteSourceSets(id: string): Promise<RemoteSourceSet[]> {
  return apiFetch(`/api/v1/updateset/remote-instances/${enc(id)}/sets`);
}

export function retrieveRemoteSet(
  id: string,
  setId: string,
): Promise<RemoteSummary> {
  return apiFetch<RemoteSummary>(
    `/api/v1/updateset/remote-instances/${enc(id)}/retrieve`,
    {
      method: "POST",
      headers: json,
      body: JSON.stringify({ setId }),
    },
  );
}
