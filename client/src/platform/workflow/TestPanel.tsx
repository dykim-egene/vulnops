import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { ApiError } from '../../api/http';
import { deleteRecord, queryValues, updateRecord, type RecordValues } from '../../api/table';
import { runTests, testKeys, type SavedTest, type SavedTestExpected, type TestResult, type WorkflowDefinition } from '../../api/workflow';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import styles from './workflow.module.css';

const errorText = (e: unknown): string => (e instanceof ApiError ? e.message : String(e));
const show = (v: unknown): string => (v === undefined || v === null ? '—' : typeof v === 'string' ? v : JSON.stringify(v));

/** Table API 값 → 시험 (json 필드는 문자열이나 객체로 온다) */
function toTest(r: RecordValues): SavedTest {
  const json = <T,>(v: unknown): T | null => {
    if (v === null || v === undefined || v === '') return null;
    if (typeof v === 'string') {
      try {
        return JSON.parse(v) as T;
      } catch {
        return null;
      }
    }
    return v as T;
  };
  return {
    sys_id: String(r.sys_id),
    name: String(r.name ?? ''),
    active: r.active === true || r.active === 'true',
    request: json(r.request),
    expected: json(r.expected),
    last_result: r.last_result === 'passed' || r.last_result === 'failed' ? r.last_result : null,
    last_message: typeof r.last_message === 'string' ? r.last_message : null,
    last_run_on: typeof r.last_run_on === 'string' ? r.last_run_on : null,
  };
}

/**
 * 저장한 시험 (P-13 §10, M8.4e-2a): 목록·마지막 결과, 지금 편집 중인 정의로 모두 실행, 사용 여부·기대 결과 편집·삭제. 게시할 때도 사용 중인 시험을 모두
 * 실행하고 하나라도 실패하면 게시를 거부한다. 시험은 모의 실행 결과에서 저장한다.
 */
export function TestPanel({ workflowId, definition, onClose }: { workflowId: string; definition: WorkflowDefinition; onClose: () => void }) {
  const titleId = useId();
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const queryClient = useQueryClient();
  const list = useQuery({
    queryKey: testKeys.list(workflowId),
    queryFn: () => queryValues('sys_workflow_test', { query: `workflow=${workflowId}^ORDERBYname` }).then((p) => p.rows.map(toTest)),
  });
  const refresh = () => queryClient.invalidateQueries({ queryKey: testKeys.list(workflowId) });
  const [results, setResults] = useState<Record<string, TestResult>>({});
  const [editing, setEditing] = useState<string | null>(null);
  const run = useMutation({
    mutationFn: () => runTests(workflowId, definition),
    onSuccess: (rs) => {
      setResults(Object.fromEntries(rs.map((r) => [r.sys_id, r])));
      void refresh();
    },
  });
  const change = useMutation({
    mutationFn: ({ id, values }: { id: string; values: RecordValues }) => updateRecord('sys_workflow_test', id, values),
    onSuccess: () => {
      setEditing(null);
      void refresh();
    },
  });
  const remove = useMutation({
    mutationFn: (id: string) => deleteRecord('sys_workflow_test', id),
    onSettled: refresh,
  });
  const tests = list.data ?? [];
  const failed = Object.values(results).filter((r) => !r.passed).length;

  return (
    <div className={styles.backdrop}>
      <div role="dialog" aria-modal="true" aria-labelledby={titleId} className={styles.dialog}>
        <h2 id={titleId}>{t('workflow.tests.title')}</h2>
        <p className={styles.muted}>{t('workflow.tests.hint')}</p>
        {list.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
        {list.isError && <p role="alert">{t('admin.loadFailed')}</p>}
        {list.data?.length === 0 && <p className={styles.muted}>{t('workflow.tests.empty')}</p>}
        {Object.keys(results).length > 0 && (
          <p role="status">
            {failed === 0 ? t('workflow.tests.allPassed', { n: Object.keys(results).length }) : t('workflow.tests.someFailed', { n: failed })}
          </p>
        )}
        {run.isError && <p role="alert">{errorText(run.error)}</p>}
        {(change.isError || remove.isError) && <p role="alert">{errorText(change.error ?? remove.error)}</p>}
        {tests.length > 0 && (
          <table className={styles.table}>
            <thead>
              <tr>
                <th>{t('workflow.tests.name')}</th>
                <th>{t('workflow.tests.active')}</th>
                <th>{t('workflow.tests.result')}</th>
                <th />
              </tr>
            </thead>
            <tbody>
              {tests.map((test) => {
                const r = results[test.sys_id];
                return (
                  <tr key={test.sys_id}>
                    <td>
                      {test.name}
                      {editing === test.sys_id && (
                        <ExpectedEditor
                          value={test.expected}
                          pending={change.isPending}
                          onSave={(expected) => change.mutate({ id: test.sys_id, values: { expected: { ...expected } } })}
                          onCancel={() => setEditing(null)}
                        />
                      )}
                    </td>
                    <td>
                      <input
                        type="checkbox"
                        aria-label={t('workflow.tests.activeOf', { name: test.name })}
                        checked={test.active}
                        onChange={(e) => change.mutate({ id: test.sys_id, values: { active: e.target.checked } })}
                      />
                    </td>
                    <td>
                      <Outcome test={test} result={r} />
                      {!r && test.last_run_on && <div className={styles.muted}>{formatDateTime(test.last_run_on, dates)}</div>}
                    </td>
                    <td>
                      <div className={styles.row}>
                        <button type="button" onClick={() => setEditing(editing === test.sys_id ? null : test.sys_id)}>
                          {t('workflow.tests.editExpected')}
                        </button>
                        <button
                          type="button"
                          disabled={remove.isPending}
                          onClick={() => {
                            if (window.confirm(t('workflow.tests.deleteConfirm', { name: test.name }))) remove.mutate(test.sys_id);
                          }}
                        >
                          {t('workflow.tests.delete')}
                        </button>
                      </div>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
        <div className={styles.buttons}>
          <button type="button" className={styles.primary} disabled={run.isPending || tests.length === 0} onClick={() => run.mutate()}>
            {t('workflow.tests.runAll')}
          </button>
          <button type="button" onClick={onClose}>
            {t('common.close')}
          </button>
        </div>
      </div>
    </div>
  );
}

/** 이번 실행 결과(있으면) 또는 마지막 결과 */
function Outcome({ test, result }: { test: SavedTest; result: TestResult | undefined }) {
  if (result) {
    if (result.passed) return <span>{t('workflow.tests.passed')}</span>;
    return (
      <div className={styles.error}>
        {t('workflow.tests.failed')}
        {result.error && <div>{result.error}</div>}
        <ul aria-label={t('workflow.tests.mismatches', { name: test.name })}>
          {result.mismatches.map((m) => (
            <li key={m.path}>
              <code>{m.path}</code> {t('workflow.tests.mismatch', { expected: show(m.expected), actual: show(m.actual) })}
            </li>
          ))}
        </ul>
      </div>
    );
  }
  if (test.last_result === 'passed') return <span>{t('workflow.tests.passed')}</span>;
  if (test.last_result === 'failed') {
    return (
      <div className={styles.error}>
        {t('workflow.tests.failed')}
        {test.last_message && <div className={styles.muted}>{test.last_message}</div>}
      </div>
    );
  }
  return <span className={styles.muted}>{t('workflow.tests.notRun')}</span>;
}

/** 기대 결과를 JSON으로 고친다 (적은 항목만 비교) */
function ExpectedEditor({
  value,
  pending,
  onSave,
  onCancel,
}: {
  value: SavedTestExpected | null;
  pending: boolean;
  onSave: (v: SavedTestExpected) => void;
  onCancel: () => void;
}) {
  const [text, setText] = useState(() => JSON.stringify(value ?? {}, null, 2));
  let parsed: SavedTestExpected | null = null;
  try {
    const v: unknown = JSON.parse(text);
    parsed = v && typeof v === 'object' && !Array.isArray(v) ? (v as SavedTestExpected) : null;
  } catch {
    parsed = null;
  }
  return (
    <div>
      <label>
        {t('workflow.tests.expected')}
        <textarea rows={8} value={text} onChange={(e) => setText(e.target.value)} />
      </label>
      <span className={styles.muted}>{t('workflow.tests.expectedHint')}</span>
      {parsed === null && <p role="alert">{t('workflow.tests.badJson')}</p>}
      <div className={styles.row}>
        <button type="button" disabled={parsed === null || pending} onClick={() => parsed && onSave(parsed)}>
          {t('form.save')}
        </button>
        <button type="button" onClick={onCancel}>
          {t('common.cancel')}
        </button>
      </div>
    </div>
  );
}
