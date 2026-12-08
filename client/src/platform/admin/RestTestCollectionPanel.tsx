import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { ApiError } from "../../api/http";
import { runTestCollection, type TestRunResult } from "../../api/restExplorer";
import { queryValues } from "../../api/table";
import { useCurrentUser, useDateSettings } from "../../app/shell/queries";
import { DEFAULT_DATE_SETTINGS, formatDateTime } from "../../shared/format/datetime";
import { t } from "../../shared/i18n";
import styles from "./admin.module.css";
import type { FormExtensionProps } from "./formExtensions";

const message = (e: unknown) => (e instanceof ApiError ? e.message : String(e));

/**
 * REST 테스트 컬렉션 실행 (P-10 §4.4·§4.5): 실행 주체를 골라 컬렉션을 실행하고 결과·최근 이력을 보여 준다. 결과는 서버가
 * {@code sys_rest_test_result}에 저장한다 (응답 본문 없음).
 */
export function RestTestCollectionPanel({ sysId }: FormExtensionProps) {
  const me = useCurrentUser();
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const queryClient = useQueryClient();
  const [runAs, setRunAs] = useState("");
  const historyKey = ["rest-test", sysId, "history"];

  const clients = useQuery({
    queryKey: ["rest-explorer", "clients"],
    queryFn: () =>
      queryValues("sys_oauth_client", {
        fields: ["name"],
        query: "active=true^ORDERBYname",
        limit: 200,
      }),
    enabled: !!me.data?.roles.includes("admin"),
    retry: false,
  });
  const history = useQuery({
    queryKey: historyKey,
    queryFn: () =>
      queryValues("sys_rest_test_result", {
        fields: [
          "run_id",
          "passed",
          "sys_created_on",
          "sys_created_by",
          "run_as",
        ],
        query: `collection=${sysId}^ORDERBYDESCsys_created_on`,
        limit: 200,
      }),
  });
  const run = useMutation({
    mutationFn: () => runTestCollection(sysId, runAs),
    onSettled: () => queryClient.invalidateQueries({ queryKey: historyKey }),
  });

  const runs = summarize(history.data?.rows ?? []);
  return (
    <section className={styles.panel} aria-labelledby="rest-test-panel">
      <h2 id="rest-test-panel">{t("admin.restTest.title")}</h2>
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
          disabled={run.isPending}
          onClick={() => run.mutate()}
        >
          {run.isPending
            ? t("admin.restTest.running")
            : t("admin.restTest.run")}
        </button>
      </div>
      {run.error && (
        <p role="alert" className={styles.error}>
          {message(run.error)}
        </p>
      )}
      {run.data && (
        <>
          <p role="status">
            {t("admin.restTest.summary", {
              passed: run.data.passed,
              failed: run.data.failed,
            })}
          </p>
          <ResultTable results={run.data.results} />
        </>
      )}
      {runs.length > 0 && (
        <>
          <h3>{t("admin.restTest.history")}</h3>
          <table className={styles.table}>
            <tbody>
              {runs.map((r) => (
                <tr key={r.runId}>
                  <td>{formatDateTime(r.when, dates)}</td>
                  <td>{r.by}</td>
                  <td>
                    {t("admin.restTest.summary", {
                      passed: r.passed,
                      failed: r.failed,
                    })}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </section>
  );
}

function ResultTable({ results }: { results: TestRunResult[] }) {
  return (
    <table className={styles.table}>
      <thead>
        <tr>
          <th>{t("admin.restTest.name")}</th>
          <th>{t("admin.restTest.status")}</th>
          <th>{t("admin.restTest.result")}</th>
          <th>{t("admin.restTest.duration")}</th>
          <th>{t("admin.restTest.message")}</th>
        </tr>
      </thead>
      <tbody>
        {results.map((r) => (
          <tr key={r.test}>
            <td>{r.name}</td>
            <td>{r.status || ""}</td>
            <td className={r.passed ? undefined : styles.error}>
              {r.passed
                ? t("admin.restTest.passed")
                : t("admin.restTest.failed")}
            </td>
            <td>{r.durationMs}</td>
            <td>{r.message ?? ""}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

interface RunSummary {
  runId: string;
  when: string;
  by: string;
  passed: number;
  failed: number;
}

/** 결과 행을 run_id별로 묶는다 (최신순 유지) */
function summarize(rows: Record<string, unknown>[]): RunSummary[] {
  const byRun = new Map<string, RunSummary>();
  for (const r of rows) {
    const id = String(r.run_id);
    const s = byRun.get(id) ?? {
      runId: id,
      when: String(r.sys_created_on ?? ""),
      by: String(r.run_as ?? r.sys_created_by ?? ""),
      passed: 0,
      failed: 0,
    };
    if (r.passed === true || r.passed === "true") s.passed++;
    else s.failed++;
    byRun.set(id, s);
  }
  return [...byRun.values()].slice(0, 10);
}
