import { useMutation, useQuery } from "@tanstack/react-query";
import { useMemo, useState } from "react";
import { ApiError } from "../../api/http";
import {
  HTTP_METHODS,
  executeExplorer,
  fetchScriptedOpenApi,
  fetchTableOpenApi,
  operationsOf,
  type HttpMethod,
} from "../../api/restExplorer";
import { createRecord, queryValues } from "../../api/table";
import type { FieldInfo } from "../../api/ui";
import { useCurrentUser } from "../../app/shell/queries";
import { usePage } from "../../app/shell/usePage";
import { DEFAULT_DATE_SETTINGS } from "../../shared/format/datetime";
import { t } from "../../shared/i18n";
import { CodeEditorField } from "../fields/CodeEditorField";
import styles from "./admin.module.css";
import { downloadText, safeFileName } from "./download";
import { KeyValueEditor, toRecord, type Row } from "./KeyValueEditor";
import { SNIPPET_LANGUAGES, snippet, type SnippetLanguage } from "./snippets";

const BODY_FIELD: FieldInfo = {
  label: "body",
  type: "json",
  mandatory: false,
  read_only: false,
  max_length: null,
  choices: null,
  reference: null,
  reference_display: null,
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
};

const message = (e: unknown) => (e instanceof ApiError ? e.message : String(e));

function pretty(body: string): string {
  try {
    return JSON.stringify(JSON.parse(body), null, 2);
  } catch {
    return body;
  }
}

/**
 * `/app/rest-explorer` — REST API Explorer (P-10 §4.3·§4.5). 요청은 서버 실행기가 서버 자신에게 보내므로 ACL·rate limit·호출
 * 로그가 실제와 같다. 쓰기 메서드는 항상 확인을 받는다.
 */
export function RestExplorerPage() {
  usePage(t("admin.restExplorer.title"));
  const me = useCurrentUser();
  const allowed =
    !!me.data &&
    (me.data.roles.includes("admin") ||
      me.data.roles.includes("rest_api_explorer"));

  const [mode, setMode] = useState<"table" | "scripted">("table");
  const [table, setTable] = useState("");
  const [sysId, setSysId] = useState("");
  const [encodedQuery, setEncodedQuery] = useState("");
  const [fields, setFields] = useState("");
  const [limit, setLimit] = useState("10");
  const [apiKey, setApiKey] = useState("");
  const [method, setMethod] = useState<HttpMethod>("GET");
  const [scriptedPath, setScriptedPath] = useState("");
  const [queryRows, setQueryRows] = useState<Row[]>([]);
  const [headerRows, setHeaderRows] = useState<Row[]>([]);
  const [body, setBody] = useState("");
  const [runAs, setRunAs] = useState("");
  const [lang, setLang] = useState<SnippetLanguage>("curl");
  const [collection, setCollection] = useState("");
  const [testName, setTestName] = useState("");

  const tables = useQuery({
    queryKey: ["rest-explorer", "tables"],
    queryFn: () =>
      queryValues("sys_db_object", {
        fields: ["name"],
        query: "ORDERBYname",
        limit: 1000,
      }),
    enabled: allowed,
  });
  const apis = useQuery({
    queryKey: ["rest-explorer", "apis"],
    queryFn: () =>
      queryValues("sys_ws_definition", {
        fields: ["name", "api_id", "sys_scope.scope"],
        query: "active=true^ORDERBYname",
        limit: 500,
      }),
    enabled: allowed && mode === "scripted",
  });
  const clients = useQuery({
    queryKey: ["rest-explorer", "clients"],
    queryFn: () =>
      queryValues("sys_oauth_client", {
        fields: ["name"],
        query: "active=true^ORDERBYname",
        limit: 200,
      }),
    enabled: allowed && !!me.data?.roles.includes("admin"),
    retry: false,
  });
  const collections = useQuery({
    queryKey: ["rest-explorer", "collections"],
    queryFn: () =>
      queryValues("sys_rest_test_collection", {
        fields: ["name"],
        query: "active=true^ORDERBYname",
        limit: 500,
      }),
    enabled: allowed,
  });
  const [scope, apiId] = apiKey.split("/");
  const operations = useQuery({
    queryKey: ["rest-explorer", "scripted", apiKey],
    queryFn: async () =>
      operationsOf(await fetchScriptedOpenApi(scope ?? "", apiId ?? "")),
    enabled: allowed && mode === "scripted" && !!scope && !!apiId,
  });

  const path =
    mode === "table"
      ? table
        ? `/api/v1/table/${table}${sysId.trim() ? `/${sysId.trim()}` : ""}`
        : ""
      : scriptedPath;
  const query = useMemo(() => {
    const q: Record<string, string> = {};
    if (mode === "table" && method === "GET") {
      if (encodedQuery.trim() && !sysId.trim()) q.query = encodedQuery.trim();
      if (fields.trim()) q.fields = fields.trim();
      if (limit.trim() && !sysId.trim()) q.limit = limit.trim();
    }
    return { ...q, ...toRecord(queryRows) };
  }, [mode, method, encodedQuery, fields, limit, sysId, queryRows]);
  const hasBody = method !== "GET" && method !== "DELETE" && body.trim() !== "";
  const bodyInvalid = hasBody && !isJson(body);

  const send = useMutation({
    mutationFn: () =>
      executeExplorer({
        method,
        path,
        query,
        headers: toRecord(headerRows),
        body: hasBody ? body : null,
        runAs,
      }),
  });
  const openApi = useMutation({
    mutationFn: async () => {
      const text =
        mode === "table"
          ? await fetchTableOpenApi(table)
          : await fetchScriptedOpenApi(scope ?? "", apiId ?? "");
      downloadText(
        `${safeFileName(mode === "table" ? table : apiKey)}.openapi.json`,
        text,
      );
    },
  });
  const saveTest = useMutation({
    mutationFn: () =>
      createRecord("sys_rest_test", {
        collection,
        name: testName.trim(),
        http_method: method,
        path,
        query: Object.keys(query).length > 0 ? JSON.stringify(query) : null,
        headers: headerRows.some((r) => r.key.trim())
          ? JSON.stringify(toRecord(headerRows))
          : null,
        body: hasBody ? body : null,
        expected_status: send.data?.status ?? null,
      }),
  });

  if (me.data && !allowed) {
    return (
      <section className={styles.page}>
        <h1>{t("admin.restExplorer.title")}</h1>
        <p role="alert">{t("admin.restExplorer.forbidden")}</p>
      </section>
    );
  }

  function submit() {
    if (
      method !== "GET" &&
      !window.confirm(t("admin.restExplorer.confirmWrite", { method }))
    )
      return;
    send.mutate();
  }

  const result = send.data;
  const error = send.error ?? openApi.error ?? saveTest.error;
  return (
    <section className={styles.page}>
      <h1>{t("admin.restExplorer.title")}</h1>

      <fieldset>
        <legend>{t("admin.restExplorer.apiType")}</legend>
        <label>
          <input
            type="radio"
            name="api-type"
            checked={mode === "table"}
            onChange={() => setMode("table")}
          />
          {t("admin.restExplorer.tableApi")}
        </label>
        <label>
          <input
            type="radio"
            name="api-type"
            checked={mode === "scripted"}
            onChange={() => setMode("scripted")}
          />
          {t("admin.restExplorer.scriptedApi")}
        </label>
      </fieldset>

      {mode === "table" ? (
        <div className={styles.toolbar}>
          <label>
            {t("admin.restExplorer.table")}
            <input
              list="rest-explorer-tables"
              value={table}
              onChange={(e) => setTable(e.target.value.trim())}
            />
          </label>
          <datalist id="rest-explorer-tables">
            {tables.data?.rows.map((r) => (
              <option key={String(r.name)} value={String(r.name)} />
            ))}
          </datalist>
          <label>
            {t("admin.restExplorer.sysId")}
            <input value={sysId} onChange={(e) => setSysId(e.target.value)} />
          </label>
          <label>
            {t("admin.restExplorer.encodedQuery")}
            <input
              value={encodedQuery}
              onChange={(e) => setEncodedQuery(e.target.value)}
            />
          </label>
          <label>
            {t("admin.restExplorer.fields")}
            <input value={fields} onChange={(e) => setFields(e.target.value)} />
          </label>
          <label>
            {t("admin.restExplorer.limit")}
            <input
              type="number"
              min={1}
              max={1000}
              value={limit}
              onChange={(e) => setLimit(e.target.value)}
            />
          </label>
        </div>
      ) : (
        <div className={styles.toolbar}>
          <label>
            {t("admin.restExplorer.api")}
            <select value={apiKey} onChange={(e) => setApiKey(e.target.value)}>
              <option value="">{t("admin.restExplorer.choose")}</option>
              {apis.data?.rows.map((r) => {
                const key = `${String(r["sys_scope.scope"])}/${String(r.api_id)}`;
                return (
                  <option key={key} value={key}>
                    {`${String(r.name)} (${key})`}
                  </option>
                );
              })}
            </select>
          </label>
          <label>
            {t("admin.restExplorer.operation")}
            <select
              value=""
              onChange={(e) => {
                const op = operations.data?.[Number(e.target.value)];
                if (op) {
                  setMethod(op.method);
                  setScriptedPath(op.path);
                }
              }}
            >
              <option value="">{t("admin.restExplorer.choose")}</option>
              {operations.data?.map((op, i) => (
                <option key={`${op.method} ${op.path}`} value={i}>
                  {`${op.method} ${op.path} — ${op.summary}`}
                </option>
              ))}
            </select>
          </label>
        </div>
      )}

      <div className={styles.toolbar}>
        <label>
          {t("admin.restExplorer.method")}
          <select
            value={method}
            onChange={(e) => setMethod(e.target.value as HttpMethod)}
          >
            {HTTP_METHODS.map((m) => (
              <option key={m}>{m}</option>
            ))}
          </select>
        </label>
        <label>
          {t("admin.restExplorer.path")}
          <input
            value={path}
            readOnly={mode === "table"}
            size={60}
            onChange={(e) => setScriptedPath(e.target.value)}
          />
        </label>
      </div>
      {path.includes("{") && (
        <p className={styles.muted}>{t("admin.restExplorer.pathHint")}</p>
      )}

      <KeyValueEditor
        label={t("admin.restExplorer.query")}
        rows={queryRows}
        onChange={setQueryRows}
      />
      <KeyValueEditor
        label={t("admin.restExplorer.headers")}
        rows={headerRows}
        onChange={setHeaderRows}
      />

      {method !== "GET" && method !== "DELETE" && (
        <>
          <label htmlFor="rest-explorer-body">
            {t("admin.restExplorer.body")}
          </label>
          <div className={styles.editor}>
            <CodeEditorField
              id="rest-explorer-body"
              name="body"
              info={BODY_FIELD}
              value={body}
              display=""
              readOnly={send.isPending}
              mandatory={false}
              invalid={bodyInvalid}
              values={{}}
              dates={DEFAULT_DATE_SETTINGS}
              onChange={(v) => setBody(typeof v === "string" ? v : "")}
            />
          </div>
          {bodyInvalid && (
            <p className={styles.error}>
              {t("admin.restExplorer.invalidJson")}
            </p>
          )}
        </>
      )}

      <div className={styles.toolbar}>
        <label>
          {t("admin.restExplorer.runAs")}
          <select value={runAs} onChange={(e) => setRunAs(e.target.value)}>
            <option value="">{t("admin.restExplorer.currentUser")}</option>
            {clients.data?.rows.map((r) => (
              <option
                key={String(r.sys_id)}
                value={`oauth_client:${String(r.sys_id)}`}
              >
                {String(r.name)}
              </option>
            ))}
          </select>
        </label>
        <button
          type="button"
          disabled={!path || bodyInvalid || send.isPending}
          onClick={submit}
        >
          {send.isPending
            ? t("admin.restExplorer.sending")
            : t("admin.restExplorer.send")}
        </button>
        <button
          type="button"
          disabled={openApi.isPending || (mode === "table" ? !table : !apiKey)}
          onClick={() => openApi.mutate()}
        >
          {t("admin.restExplorer.openApi")}
        </button>
      </div>
      {runAs && (
        <p className={styles.muted}>{t("admin.restExplorer.runAsHint")}</p>
      )}

      {error && (
        <p role="alert" className={styles.error}>
          {message(error)}
        </p>
      )}

      {result && (
        <div aria-live="polite">
          <h2>{t("admin.restExplorer.response")}</h2>
          <p role="status">
            {t("admin.restExplorer.status", {
              status: result.status,
              ms: result.durationMs,
              runAs: result.runAs,
            })}
          </p>
          {result.truncated && (
            <p className={styles.muted}>{t("admin.restExplorer.truncated")}</p>
          )}
          <pre className={styles.output} data-testid="explorer-body">
            {pretty(result.body)}
          </pre>
          <details>
            <summary>{t("admin.restExplorer.responseHeaders")}</summary>
            <pre className={styles.output}>
              {Object.entries(result.headers)
                .map(([k, v]) => `${k}: ${v}`)
                .join("\n")}
            </pre>
          </details>
        </div>
      )}

      {path && (
        <div>
          <h2>{t("admin.restExplorer.snippets")}</h2>
          <div className={styles.toolbar} role="tablist">
            {SNIPPET_LANGUAGES.map((l) => (
              <button
                key={l}
                type="button"
                role="tab"
                aria-selected={lang === l}
                onClick={() => setLang(l)}
              >
                {l}
              </button>
            ))}
          </div>
          <pre className={styles.output} data-testid="explorer-snippet">
            {snippet(lang, {
              origin: window.location.origin,
              method,
              path,
              query,
              headers: toRecord(headerRows),
              body: hasBody ? body : null,
            })}
          </pre>
        </div>
      )}

      {path && (
        <fieldset>
          <legend>{t("admin.restExplorer.saveTest")}</legend>
          <div className={styles.toolbar}>
            <label>
              {t("admin.restExplorer.collection")}
              <select
                value={collection}
                onChange={(e) => setCollection(e.target.value)}
              >
                <option value="">{t("admin.restExplorer.choose")}</option>
                {collections.data?.rows.map((r) => (
                  <option key={String(r.sys_id)} value={String(r.sys_id)}>
                    {String(r.name)}
                  </option>
                ))}
              </select>
            </label>
            <label>
              {t("admin.restExplorer.testName")}
              <input
                value={testName}
                onChange={(e) => setTestName(e.target.value)}
              />
            </label>
            <button
              type="button"
              disabled={
                !collection ||
                !testName.trim() ||
                bodyInvalid ||
                saveTest.isPending
              }
              onClick={() => saveTest.mutate()}
            >
              {t("admin.restExplorer.save")}
            </button>
          </div>
          {saveTest.isSuccess && (
            <p role="status">{t("admin.restExplorer.saved")}</p>
          )}
        </fieldset>
      )}
    </section>
  );
}

function isJson(text: string): boolean {
  try {
    JSON.parse(text);
    return true;
  } catch {
    return false;
  }
}
