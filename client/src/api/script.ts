import { apiFetch } from './http';

/** 스크립트 플랫폼 API (P-06 §5, P-08 §9.2·§9.3) */

export interface BackgroundResult {
  /** 마지막 표현식 값 (문자열화) */
  result: string | null;
  error: string | null;
  line: number | null;
  logs: { level: string; message: string }[];
  durationMs: number;
}

export function runBackgroundScript(script: string): Promise<BackgroundResult> {
  return apiFetch<BackgroundResult>('/api/v1/script/background', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ script }),
  });
}

export interface ScriptUsage {
  table: string;
  sys_id: string;
  name: string;
}

export interface ScriptUsages {
  usages: ScriptUsage[];
  truncated: boolean;
}

export function fetchScriptUsages(apiName: string): Promise<ScriptUsages> {
  return apiFetch<ScriptUsages>(`/api/v1/script/usages?${new URLSearchParams({ api_name: apiName }).toString()}`);
}
