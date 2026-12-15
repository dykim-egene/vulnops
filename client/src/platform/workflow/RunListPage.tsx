import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import { displayText, queryRecords, rawValue } from '../../api/table';
import { fetchWorkflows, runKeys, workflowKeys } from '../../api/workflow';
import { useDateSettings } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { DEFAULT_DATE_SETTINGS, formatDateTime, parseDate, parseDateTime, type DateSettings } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { runStateLabel } from './labels';
import styles from './workflow.module.css';

const PAGE = 50;
const STATES = ['running', 'waiting', 'completed', 'cancelled', 'error', 'needs_check'];
const FIELDS = ['workflow', 'status', 'stage', 'table_name', 'document', 'trigger_type', 'started_on', 'ended_on', 'error', 'parent_run', 'live_test_by'];

/** 하루의 처음·끝 (사용자 시간대) → UTC. 날짜 형식이 틀리면 null */
function dayBoundary(text: string, end: boolean, dates: DateSettings): string | null {
  const day = parseDate(text, dates);
  return day && parseDateTime(`${day} ${end ? '23:59:59' : '00:00:00'}`, dates);
}

/** 검색 조건 → Encoded Query. 날짜가 틀리면 null */
export function runQuery(p: URLSearchParams, dates: DateSettings): string | null {
  const parts: string[] = [];
  const workflow = p.get('workflow');
  if (workflow) parts.push(`workflow=${workflow}`);
  const status = p.get('status');
  if (status) parts.push(status.includes(',') ? `statusIN${status}` : `status=${status}`);
  const stage = p.get('stage');
  if (stage) parts.push(`stage=${stage}`);
  const document = p.get('document');
  if (document) parts.push(`document=${document}`);
  const from = p.get('from');
  if (from) {
    const v = dayBoundary(from, false, dates);
    if (!v) return null;
    parts.push(`started_on>=${v}`);
  }
  const to = p.get('to');
  if (to) {
    const v = dayBoundary(to, true, dates);
    if (!v) return null;
    parts.push(`started_on<=${v}`);
  }
  if (p.get('children') !== '1') parts.push('parent_runISEMPTY');
  parts.push('ORDERBYDESCstarted_on');
  return parts.map((x) => x.replace(/\^/g, '^^')).join('^');
}

/** `/app/workflow-runs` — 실행 목록 (P-13 §11): 워크플로우·상태·단계·레코드·기간으로 검색, 상세로 이동 */
export function RunListPage() {
  const title = usePage(t('workflow.runs.title'));
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const [params, setParams] = useSearchParams();
  const [offset, setOffset] = useState(0);
  const workflows = useQuery({ queryKey: workflowKeys.list, queryFn: fetchWorkflows, staleTime: 60_000 });
  const query = runQuery(params, dates);
  const runs = useQuery({
    queryKey: [...runKeys.all, 'list', query, offset],
    queryFn: () => queryRecords('sys_workflow_run', { query: query ?? '', fields: FIELDS, limit: PAGE, offset }),
    enabled: query !== null,
  });
  const set = (key: string, value: string) => {
    const next = new URLSearchParams(params);
    if (value) next.set(key, value);
    else next.delete(key);
    setParams(next, { replace: true });
    setOffset(0);
  };
  const total = runs.data?.total ?? 0;

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <form className={styles.inlineForm} role="search" aria-label={t('workflow.runs.search')} onSubmit={(e) => e.preventDefault()}>
        <label>
          {t('workflow.runs.workflow')}
          <select value={params.get('workflow') ?? ''} onChange={(e) => set('workflow', e.target.value)}>
            <option value="">{t('workflow.runs.all')}</option>
            {(workflows.data ?? []).map((w) => (
              <option key={w.sys_id} value={w.sys_id}>
                {w.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          {t('workflow.field.status')}
          <select value={params.get('status') ?? ''} onChange={(e) => set('status', e.target.value)}>
            <option value="">{t('workflow.runs.all')}</option>
            <option value="running,waiting">{t('workflow.runs.active')}</option>
            {STATES.map((s) => (
              <option key={s} value={s}>
                {runStateLabel(s)}
              </option>
            ))}
          </select>
        </label>
        <CommitInput label={t('workflow.runs.stage')} value={params.get('stage') ?? ''} onCommit={(v) => set('stage', v)} />
        <CommitInput label={t('workflow.runs.record')} value={params.get('document') ?? ''} onCommit={(v) => set('document', v)} />
        <CommitInput
          label={t('workflow.runs.from')}
          placeholder={dates.dateFormat}
          value={params.get('from') ?? ''}
          onCommit={(v) => set('from', v)}
        />
        <CommitInput label={t('workflow.runs.to')} placeholder={dates.dateFormat} value={params.get('to') ?? ''} onCommit={(v) => set('to', v)} />
        <label>
          <input type="checkbox" checked={params.get('children') === '1'} onChange={(e) => set('children', e.target.checked ? '1' : '')} />
          {t('workflow.runs.children')}
        </label>
      </form>
      {query === null && <p role="alert">{t('workflow.runs.badDate', { format: dates.dateFormat })}</p>}
      {runs.isPending && query !== null && <p className={styles.muted}>{t('page.loading')}</p>}
      {runs.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {runs.data?.rows.length === 0 && <p className={styles.muted}>{t('workflow.runs.empty')}</p>}
      {runs.data && runs.data.rows.length > 0 && (
        <>
          <table className={styles.table}>
            <thead>
              <tr>
                <th>{t('workflow.runs.started')}</th>
                <th>{t('workflow.runs.workflow')}</th>
                <th>{t('workflow.field.status')}</th>
                <th>{t('workflow.runs.stage')}</th>
                <th>{t('workflow.runs.record')}</th>
                <th>{t('workflow.runs.ended')}</th>
              </tr>
            </thead>
            <tbody>
              {runs.data.rows.map((r) => {
                const id = String(rawValue(r.sys_id));
                const status = String(rawValue(r.status) ?? '');
                const table = rawValue(r.table_name);
                const document = rawValue(r.document);
                return (
                  <tr key={id}>
                    <td>
                      <Link to={`/app/workflow-run/${id}`}>{formatDateTime(String(rawValue(r.started_on) ?? ''), dates)}</Link>
                    </td>
                    <td>
                      {displayText(r.workflow)}
                      {rawValue(r.live_test_by) ? <div className={styles.muted}>{t('workflow.liveTest.badge')}</div> : null}
                    </td>
                    <td className={status === 'error' || status === 'needs_check' ? styles.error : undefined}>
                      {runStateLabel(status)}
                      {rawValue(r.error) ? <div className={styles.muted}>{displayText(r.error)}</div> : null}
                    </td>
                    <td>{displayText(r.stage)}</td>
                    <td>{table && document ? <Link to={`/app/${String(table)}/${String(document)}`}>{String(table)}</Link> : ''}</td>
                    <td>{formatDateTime(rawValue(r.ended_on) ? String(rawValue(r.ended_on)) : null, dates)}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
          <div className={styles.toolbar}>
            <span className={styles.muted}>{t('workflow.runs.range', { from: offset + 1, to: offset + runs.data.rows.length, total })}</span>
            <button type="button" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))}>
              {t('workflow.runs.previous')}
            </button>
            <button type="button" disabled={offset + PAGE >= total} onClick={() => setOffset(offset + PAGE)}>
              {t('workflow.runs.next')}
            </button>
          </div>
        </>
      )}
    </section>
  );
}

/** 입력이 끝났을 때(포커스를 잃거나 Enter) 검색 조건에 넣는다 */
function CommitInput({ label, value, placeholder, onCommit }: { label: string; value: string; placeholder?: string; onCommit: (v: string) => void }) {
  const [text, setText] = useState(value);
  const commit = () => {
    if (text.trim() !== value) onCommit(text.trim());
  };
  return (
    <label>
      {label}
      <input
        value={text}
        placeholder={placeholder}
        onChange={(e) => setText(e.target.value)}
        onBlur={commit}
        onKeyDown={(e) => {
          if (e.key === 'Enter') commit();
        }}
      />
    </label>
  );
}
