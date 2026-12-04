import { apiFetch, apiFetchText } from "./http";

/** REST API Explorer·테스트 컬렉션·OpenAPI (P-10 §4) */

export type HttpMethod = "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
export const HTTP_METHODS: readonly HttpMethod[] = [
  "GET",
  "POST",
  "PUT",
  "PATCH",
  "DELETE",
];

export interface ExplorerRequest {
  method: HttpMethod;
  path: string;
  query: Record<string, string>;
  headers: Record<string, string>;
  body: string | null;
  /** 빈 값 = 현재 사용자, `oauth_client:{sys_id}` = 그 연계 사용자 */
  runAs: string;
}

export interface ExplorerResult {
  status: number;
  headers: Record<string, string>;
  body: string;
  truncated: boolean;
  durationMs: number;
  runAs: string;
}

const json = { "Content-Type": "application/json" };

export function executeExplorer(req: ExplorerRequest): Promise<ExplorerResult> {
  return apiFetch<ExplorerResult>("/api/v1/rest-explorer/execute", {
    method: "POST",
    headers: json,
    body: JSON.stringify(req),
  });
}

export interface TestRunResult {
  test: string;
  name: string;
  status: number;
  passed: boolean;
  durationMs: number;
  message: string | null;
}

export interface TestRun {
  runId: string;
  runAs: string | null;
  passed: number;
  failed: number;
  results: TestRunResult[];
}

export function runTestCollection(
  collectionId: string,
  runAs: string,
): Promise<TestRun> {
  return apiFetch<TestRun>(
    `/api/v1/rest-explorer/collections/${encodeURIComponent(collectionId)}/run`,
    {
      method: "POST",
      headers: json,
      body: JSON.stringify({ runAs }),
    },
  );
}

/** OpenAPI 문서는 `result` 래퍼 없이 온다 */
export function fetchTableOpenApi(table: string): Promise<string> {
  return apiFetchText(`/api/v1/openapi/table/${encodeURIComponent(table)}`);
}

export function fetchScriptedOpenApi(
  scope: string,
  apiId: string,
): Promise<string> {
  return apiFetchText(
    `/api/v1/openapi/scripted/${encodeURIComponent(scope)}/${encodeURIComponent(apiId)}`,
  );
}

/** Scripted OpenAPI 문서의 operation 목록 (경로·메서드) */
export function operationsOf(
  openApiJson: string,
): { method: HttpMethod; path: string; summary: string }[] {
  const doc = JSON.parse(openApiJson) as {
    paths?: Record<string, Record<string, { summary?: string }>>;
  };
  const out: { method: HttpMethod; path: string; summary: string }[] = [];
  for (const [path, ops] of Object.entries(doc.paths ?? {})) {
    for (const [m, op] of Object.entries(ops)) {
      const method = m.toUpperCase() as HttpMethod;
      if (HTTP_METHODS.includes(method))
        out.push({ method, path, summary: op.summary ?? "" });
    }
  }
  return out;
}
