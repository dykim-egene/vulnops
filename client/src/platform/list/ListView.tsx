import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { ApiError } from '../../api/http';
import { deleteRecord, displayText, type DisplayRecord } from '../../api/table';
import type { ListBundle, ListColumn } from '../../api/ui';
import { fetchListSla, slaKeys } from '../../api/sla';
import { fetchStageLabels, taskKeys } from '../../api/workflow';
import { useCurrentUser, useDateSettings } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { DEFAULT_DATE_SETTINGS, type DateSettings } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { appPaths, isSysId } from '../../shared/url';
import { FilterBuilder } from '../query/FilterBuilder';
import {
  completeConditions,
  conditionsOf,
  serializeQuery,
  truncateConditions,
  tryParseQuery,
  withOrder,
  type ParsedQuery,
} from '../query/encodedQuery';
import { ColumnSettings } from './ColumnSettings';
import { cellText, conditionLabel, effectiveOrder, PAGE_SIZES, withFixed } from './listModel';
import { resetPersonal, savePersonal, saveViewDefault } from './listSettings';
import { SlaText } from '../sla/SlaBar';
import styles from './list.module.css';
import { useListBundle, useTableRows } from './queries';

/** 목록의 현재 단계 컬럼 (서버 `ListBundleService.WORKFLOW_STAGE`) */
const WORKFLOW_STAGE = '$workflow_stage';

/** 목록의 SLA 컬럼 (서버 `ListBundleService.SLA`) */
const SLA = '$sla';

interface ListViewProps {
  table: string;
  view: string;
  /** URL `query` (독립 리스트) */
  query: string;
  /** 관련 목록 임베드 (P-08 §6.4): 고정 조건, 필터 빌더 숨김, 상태는 URL 대신 로컬 */
  embedded?: { fixedQuery: string; newQuery: string };
}

/** 범용 리스트 (P-09 §7.4). 컬럼·권한은 번들 API, 데이터는 Table API */
export function ListView(props: ListViewProps) {
  const bundle = useListBundle(props.table, props.view);
  if (bundle.error) return <ListError error={bundle.error} embedded={!!props.embedded} />;
  if (!bundle.data) return <p className={styles.muted}>{t('page.loading')}</p>;
  return <ListBody {...props} bundle={bundle.data} />;
}

function ListError({ error, embedded }: { error: Error; embedded: boolean }) {
  const status = error instanceof ApiError ? error.status : 0;
  const message = status === 403 ? t('list.forbidden') : status === 404 ? t('page.notFound') : t('list.loadFailed');
  return embedded ? <p role="alert">{message}</p> : <ListErrorPage message={message} />;
}

function ListErrorPage({ message }: { message: string }) {
  usePage(message, { record: false });
  return (
    <section className={styles.list}>
      <h1>{message}</h1>
    </section>
  );
}

function PageTitle({ label }: { label: string }) {
  const title = usePage(t('page.list', { table: label }));
  return <h1 className={styles.title}>{title}</h1>;
}

function ListBody({ table, view, query, embedded, bundle }: ListViewProps & { bundle: ListBundle }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const me = useCurrentUser().data;
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const [localQuery, setLocalQuery] = useState('');
  const currentQuery = embedded ? localQuery : query;
  const parsed = useMemo(() => tryParseQuery(currentQuery), [currentQuery]);
  const userQuery: ParsedQuery = parsed ?? { groups: [], orderBy: [] };
  const fixed = useMemo(() => (embedded ? tryParseQuery(embedded.fixedQuery) : null), [embedded]);
  const order = effectiveOrder(userQuery, bundle.default_order);
  // 뷰 기본 정렬은 여러 키를 모두 보낸다 (머리글 클릭만 단일 정렬로 바꾼다)
  const apiQuery = serializeQuery({ ...withFixed(userQuery, fixed), orderBy: order });

  const [pageSize, setPageSize] = useState(bundle.page_size);
  const [offsetFor, setOffsetFor] = useState({ key: apiQuery, offset: 0 });
  const offset = offsetFor.key === apiQuery ? offsetFor.offset : 0;
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState<ParsedQuery>(userQuery);
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [failures, setFailures] = useState<{ label: string; message: string }[]>([]);
  const [settingsOpen, setSettingsOpen] = useState(false);

  const fields = useMemo(() => {
    const set = new Set(bundle.columns.map((c) => c.field).filter((f) => f !== WORKFLOW_STAGE && f !== SLA));
    set.add('sys_id');
    if (bundle.display_field) set.add(bundle.display_field);
    return [...set];
  }, [bundle]);
  const rows = useTableRows(table, apiQuery, fields, pageSize, offset, parsed !== null);
  const data = rows.data?.rows ?? [];
  const total = rows.data?.total ?? 0;
  // 현재 단계 컬럼(P-13 §5)은 딕셔너리 필드가 아니라 워크플로우 API로 따로 묻는다
  const hasStage = bundle.columns.some((c) => c.field === WORKFLOW_STAGE);
  const rowIds = data.map((row) => String(row.sys_id?.value ?? '')).filter(Boolean);
  const stages = useQuery({
    queryKey: taskKeys.stages(table, rowIds),
    queryFn: () => fetchStageLabels(table, rowIds),
    enabled: hasStage && rowIds.length > 0,
  });
  // SLA 컬럼(P-16 §9)도 계산한 값이라 따로 묻는다
  const sla = useQuery({
    queryKey: slaKeys.list(table, rowIds),
    queryFn: () => fetchListSla(table, rowIds),
    enabled: bundle.columns.some((c) => c.field === SLA) && rowIds.length > 0,
    refetchInterval: 60_000,
  });

  const applyQuery = (next: ParsedQuery) => {
    const q = serializeQuery(next);
    setSelected(new Set());
    if (embedded) setLocalQuery(q);
    else navigate(appPaths.list(table, q, view));
  };

  const sortBy = (column: ListColumn) => {
    const current = order[0];
    const desc = current?.field === column.field ? !current.desc : false;
    applyQuery(withOrder(userQuery, { field: column.field, desc }));
  };

  /** 개인·뷰 설정 저장 대상. 없으면 조용히 끝내지 않고 오류로 알린다 (대화상자가 저장된 것처럼 닫히지 않게) */
  const saveTarget = (): [string, string] => {
    if (!me || !bundle.view_sys_id) throw new Error(t('columns.noView'));
    return [me.sys_id, bundle.view_sys_id];
  };

  const invalidateBundle = () => queryClient.invalidateQueries({ queryKey: ['ui', 'list', table] });

  const changePageSize = (size: number) => {
    setSelected(new Set());
    setOffsetFor({ key: apiQuery, offset: 0 });
    setPageSize(size);
    if (me && bundle.view_sys_id) {
      // 번들 캐시(60초)도 갱신해야 곧바로 다시 들어왔을 때 저장한 크기로 열린다
      savePersonal(me.sys_id, table, bundle.view_sys_id, { page_size: size })
        .then(() => invalidateBundle())
        .catch((e: unknown) => console.warn(e));
    }
  };

  const rowLabel = (row: DisplayRecord) =>
    displayText(row[bundle.display_field ?? bundle.columns[0]?.field ?? 'sys_id']) || String(row.sys_id?.value ?? '');

  async function deleteSelected() {
    if (!window.confirm(t('list.deleteConfirm', { count: selected.size }))) return;
    const failed: { label: string; message: string }[] = [];
    let deleted = 0;
    // 건별 순차 DELETE (배치 API는 M7)
    for (const row of data) {
      const id = String(row.sys_id?.value ?? '');
      if (!selected.has(id)) continue;
      try {
        await deleteRecord(table, id);
        deleted += 1;
      } catch (e) {
        failed.push({ label: rowLabel(row), message: e instanceof Error ? e.message : String(e) });
      }
    }
    setFailures(failed);
    setSelected(new Set());
    // 마지막 페이지를 다 지웠으면 남은 마지막 페이지로 (빈 페이지에 머물지 않게)
    const remaining = total - deleted;
    if (offset > 0 && offset >= remaining) {
      setOffsetFor({ key: apiQuery, offset: Math.max(0, Math.floor((remaining - 1) / pageSize) * pageSize) });
    }
    void queryClient.invalidateQueries({ queryKey: ['table', table] });
  }

  const conditions = conditionsOf(userQuery);
  const allIds = data.map((r) => String(r.sys_id?.value ?? ''));
  const allSelected = allIds.length > 0 && allIds.every((id) => selected.has(id));
  const newPath = appPaths.newRecord(table, embedded ? '' : view) + (embedded ? `?query=${encodeURIComponent(embedded.newQuery)}` : '');

  return (
    <section className={styles.list} aria-label={embedded ? bundle.label : undefined}>
      <header className={styles.header}>
        {embedded ? <h2 className={styles.title}>{bundle.label}</h2> : <PageTitle label={bundle.label} />}
        {bundle.permissions.create && (
          <Link to={newPath} className={styles.button}>
            {t('list.new')}
          </Link>
        )}
        <button type="button" onClick={() => setSettingsOpen(true)}>
          ⚙ {t('list.columns')}
        </button>
        <Pager
          total={total}
          offset={offset}
          pageSize={pageSize}
          onOffset={(o) => {
            setSelected(new Set());
            setOffsetFor({ key: apiQuery, offset: o });
          }}
          onPageSize={changePageSize}
        />
      </header>

      <nav className={styles.breadcrumb} aria-label={t('list.breadcrumb')}>
        <span className={styles.muted}>{t('list.breadcrumb')}:</span>
        <button type="button" className={styles.crumb} onClick={() => applyQuery(truncateConditions(userQuery, 0))}>
          {t('list.breadcrumbAll')}
        </button>
        {conditions.map((c, i) => (
          <span key={i}>
            {' > '}
            <button type="button" className={styles.crumb} onClick={() => applyQuery(truncateConditions(userQuery, i + 1))}>
              {conditionLabel(c, bundle.filter_fields, dates)}
            </button>
          </span>
        ))}
        {!embedded && (
          <button
            type="button"
            className={styles.editFilter}
            aria-expanded={editing}
            onClick={() => {
              setDraft(userQuery);
              setEditing(!editing);
            }}
          >
            ▼ {t('list.editFilter')}
          </button>
        )}
      </nav>
      {parsed === null && <p role="alert">{t('list.invalidQuery', { query: currentQuery })}</p>}
      {editing && !embedded && (
        <FilterBuilder
          table={table}
          value={draft}
          onChange={setDraft}
          onRun={() => {
            setEditing(false);
            applyQuery({ groups: completeConditions(draft).groups, orderBy: userQuery.orderBy });
          }}
        />
      )}

      {rows.error ? (
        <p role="alert">{rows.error instanceof ApiError && rows.error.status === 403 ? t('list.forbidden') : rows.error.message}</p>
      ) : (
        <table className={styles.table}>
          <thead>
            <tr>
              {bundle.permissions.delete && (
                <th className={styles.check}>
                  <input
                    type="checkbox"
                    aria-label={t('list.selectAll')}
                    checked={allSelected}
                    onChange={() => setSelected(allSelected ? new Set() : new Set(allIds))}
                  />
                </th>
              )}
              {bundle.columns.map((c) => {
                const sorted = order[0]?.field === c.field ? order[0] : null;
                return (
                  <th key={c.field} scope="col" aria-sort={sorted ? (sorted.desc ? 'descending' : 'ascending') : undefined}>
                    {c.sortable ? (
                      <button
                        type="button"
                        className={styles.sort}
                        aria-label={t(sorted && !sorted.desc ? 'list.sortDesc' : 'list.sortAsc', { label: c.label })}
                        onClick={() => sortBy(c)}
                      >
                        {c.label} {sorted ? (sorted.desc ? '▼' : '▲') : ''}
                      </button>
                    ) : (
                      c.label
                    )}
                  </th>
                );
              })}
            </tr>
          </thead>
          <tbody>
            {data.map((row) => {
              const id = String(row.sys_id?.value ?? '');
              return (
                <tr key={id}>
                  {bundle.permissions.delete && (
                    <td className={styles.check}>
                      <input
                        type="checkbox"
                        aria-label={t('list.selectRow', { label: rowLabel(row) })}
                        checked={selected.has(id)}
                        onChange={() => {
                          const next = new Set(selected);
                          if (next.has(id)) next.delete(id);
                          else next.add(id);
                          setSelected(next);
                        }}
                      />
                    </td>
                  )}
                  {bundle.columns.map((c, ci) => (
                    <td key={c.field}>
                      {c.field === WORKFLOW_STAGE ? (
                        (stages.data?.[id] ?? '')
                      ) : c.field === SLA ? (
                        sla.data?.[id] && <SlaText m={sla.data[id]} titled />
                      ) : (
                        <Cell column={c} row={row} first={ci === 0} table={table} sysId={id} view={view} dates={dates} />
                      )}
                    </td>
                  ))}
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
      {rows.data && data.length === 0 && <p className={styles.muted}>{t('list.empty')}</p>}

      {selected.size > 0 && (
        <div className={styles.bulk}>
          <span>{t('list.selected', { count: selected.size })}</span>
          <button type="button" className={styles.danger} onClick={() => void deleteSelected()}>
            {t('list.deleteSelected')}
          </button>
        </div>
      )}
      {failures.length > 0 && (
        <div role="alert" className={styles.failures}>
          <strong>{t('list.deleteFailed')}</strong>
          <ul>
            {failures.map((f, i) => (
              <li key={i}>
                {f.label}: {f.message}
              </li>
            ))}
          </ul>
        </div>
      )}

      {settingsOpen && (
        <ColumnSettings
          bundle={bundle}
          isAdmin={me?.roles.includes('admin') ?? false}
          onClose={() => setSettingsOpen(false)}
          onSave={async (columns) => {
            const [user, viewId] = saveTarget();
            await savePersonal(user, table, viewId, { columns: columns.map((field) => ({ field })) });
            await invalidateBundle();
          }}
          onReset={async () => {
            const [user, viewId] = saveTarget();
            await resetPersonal(user, table, viewId);
            await invalidateBundle();
          }}
          onSaveDefault={async (columns) => {
            const [, viewId] = saveTarget();
            await saveViewDefault(table, viewId, columns.map((field) => ({ field })));
            await invalidateBundle();
          }}
        />
      )}
    </section>
  );
}

function Cell({
  column,
  row,
  first,
  table,
  sysId,
  view,
  dates,
}: {
  column: ListColumn;
  row: DisplayRecord;
  first: boolean;
  table: string;
  sysId: string;
  view: string;
  dates: DateSettings;
}) {
  const pair = row[column.field];
  const text = cellText(column, pair, dates);
  if (first && isSysId(sysId)) {
    return <Link to={appPaths.record(table, sysId, view)}>{text || sysId}</Link>;
  }
  const ref = typeof pair?.value === 'string' ? pair.value : '';
  if (column.reference && isSysId(ref)) {
    return <Link to={appPaths.record(column.reference, ref)}>{text}</Link>;
  }
  return <>{text}</>;
}

function Pager({
  total,
  offset,
  pageSize,
  onOffset,
  onPageSize,
}: {
  total: number;
  offset: number;
  pageSize: number;
  onOffset: (offset: number) => void;
  onPageSize: (size: number) => void;
}) {
  const from = total === 0 ? 0 : offset + 1;
  const to = Math.min(total, offset + pageSize);
  return (
    <div className={styles.pager}>
      <span>{t('list.range', { from, to, total })}</span>
      <button type="button" aria-label={t('list.prev')} disabled={offset === 0} onClick={() => onOffset(Math.max(0, offset - pageSize))}>
        ◀
      </button>
      <button type="button" aria-label={t('list.next')} disabled={offset + pageSize >= total} onClick={() => onOffset(offset + pageSize)}>
        ▶
      </button>
      <select aria-label={t('list.pageSize')} value={pageSize} onChange={(e) => onPageSize(Number(e.target.value))}>
        {[...new Set([...PAGE_SIZES, pageSize])].sort((a, b) => a - b).map((s) => (
          <option key={s} value={s}>
            {s}
          </option>
        ))}
      </select>
    </div>
  );
}
