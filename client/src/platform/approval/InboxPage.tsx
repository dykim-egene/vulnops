import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';
import {
  APPROVAL_BOXES,
  BULK_APPROVE_MAX,
  approvalKeys,
  bulkApprove,
  fetchInbox,
  fetchTodoCount,
  type ApprovalBox,
  type ApprovalItem,
  type BulkApprovalResult,
} from '../../api/approval';
import { useDateSettings } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t, type MessageKey } from '../../shared/i18n';
import { stateLabel } from './labels';
import styles from './approval.module.css';

const BOX_LABELS: Record<ApprovalBox, MessageKey> = {
  todo: 'approval.box.todo',
  requested: 'approval.box.requested',
  done: 'approval.box.done',
  cc: 'approval.box.cc',
};

const isBox = (v: string | null): v is ApprovalBox => APPROVAL_BOXES.includes(v as ApprovalBox);

/**
 * `/app/approvals` — 결재함 (P-23 §7). 결재할 문서 / 내가 요청한 문서 / 처리한 문서 / 참조 문서. 본인이 관계된 문서만 서버가 준다.
 * 결재할 문서는 여러 건을 골라 한꺼번에 승인한다 (§14). 반려는 의견이 필수라 결재 문서에서 한 건씩 한다.
 */
export function InboxPage() {
  const title = usePage(t('approval.inbox'));
  const [params, setParams] = useSearchParams();
  const box: ApprovalBox = isBox(params.get('box')) ? (params.get('box') as ApprovalBox) : 'todo';
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const count = useQuery({ queryKey: approvalKeys.count, queryFn: fetchTodoCount });
  const list = useQuery({ queryKey: approvalKeys.inbox(box), queryFn: () => fetchInbox(box) });
  const queryClient = useQueryClient();
  const [selected, setSelected] = useState<string[]>([]);
  const [results, setResults] = useState<BulkApprovalResult[] | null>(null);
  const selectable = box === 'todo' ? (list.data ?? []).filter((i): i is ApprovalItem & { approval: string } => !!i.approval) : [];
  const chosen = selected.filter((id) => selectable.some((i) => i.approval === id));
  const bulk = useMutation({
    mutationFn: () => bulkApprove(chosen),
    onSuccess: (r) => {
      setResults(r);
      setSelected([]);
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: approvalKeys.all }),
  });
  const toggle = (id: string) => setSelected((cur) => (cur.includes(id) ? cur.filter((x) => x !== id) : [...cur, id]));
  const allChosen = selectable.length > 0 && chosen.length === selectable.length;
  const numberOf = (approval: string) => list.data?.find((i) => i.approval === approval)?.number ?? approval;
  const failed = results?.filter((r) => !r.ok) ?? [];

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <div role="tablist" className={styles.boxes} aria-label={t('approval.inbox')}>
        {APPROVAL_BOXES.map((b) => (
          <button
            key={b}
            type="button"
            role="tab"
            aria-selected={b === box}
            className={b === box ? styles.boxActive : styles.box}
            onClick={() => {
              setSelected([]);
              setResults(null);
              setParams(b === 'todo' ? {} : { box: b });
            }}
          >
            {t(BOX_LABELS[b])}
            {b === 'todo' && (count.data ?? 0) > 0 && (
              <span className={styles.badge} aria-label={t('approval.waiting', { n: count.data ?? 0 })}>
                {count.data}
              </span>
            )}
          </button>
        ))}
      </div>
      <div role="tabpanel">
        {box === 'todo' && selectable.length > 0 && (
          <div className={styles.bulkBar}>
            <button
              type="button"
              disabled={chosen.length === 0 || chosen.length > BULK_APPROVE_MAX || bulk.isPending}
              onClick={() => {
                setResults(null);
                bulk.mutate();
              }}
            >
              {t('approval.bulkApprove', { n: chosen.length })}
            </button>
            {chosen.length > BULK_APPROVE_MAX && (
              <span className={styles.muted}>{t('approval.bulkMax', { n: BULK_APPROVE_MAX })}</span>
            )}
          </div>
        )}
        {bulk.isError && <p role="alert">{t('approval.bulkFailed')}</p>}
        {results && (
          <div role="status" className={styles.bulkResult}>
            <p>{t('approval.bulkDone', { ok: results.length - failed.length, failed: failed.length })}</p>
            {failed.length > 0 && (
              <ul>
                {failed.map((r) => (
                  <li key={r.approval}>
                    {numberOf(r.approval)}: {r.message ?? r.code}
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}
        {list.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
        {list.isError && <p role="alert">{t('admin.loadFailed')}</p>}
        {list.data && list.data.length === 0 && <p className={styles.muted}>{t('approval.empty')}</p>}
        {list.data && list.data.length > 0 && (
          <table className={styles.table}>
            <thead>
              <tr>
                {box === 'todo' && (
                  <th>
                    <input
                      type="checkbox"
                      aria-label={t('approval.selectAll')}
                      checked={allChosen}
                      onChange={() => setSelected(allChosen ? [] : selectable.map((i) => i.approval))}
                    />
                  </th>
                )}
                <th>{t('approval.number')}</th>
                <th>{t('approval.subject')}</th>
                <th>{t('approval.requestedBy')}</th>
                <th>{t('approval.requestedOn')}</th>
                <th>{t('approval.state')}</th>
              </tr>
            </thead>
            <tbody>
              {list.data.map((item) => (
                <tr key={item.approval ?? item.request}>
                  {box === 'todo' && (
                    <td>
                      {item.approval && (
                        <input
                          type="checkbox"
                          aria-label={t('approval.select', { number: item.number })}
                          checked={chosen.includes(item.approval)}
                          onChange={() => toggle(item.approval as string)}
                        />
                      )}
                    </td>
                  )}
                  <td>
                    <Link to={`/app/approvals/${item.request}`}>{item.number}</Link>
                  </td>
                  <td>
                    {item.subject}
                    {item.overdue && <span className={styles.overdue}>{t('approval.overdue')}</span>}
                    {item.onBehalfOf && (
                      <span className={styles.onBehalf}>{t('approval.onBehalfOf', { name: item.onBehalfOf })}</span>
                    )}
                  </td>
                  <td>{item.requestedBy}</td>
                  <td>{formatDateTime(item.requestedOn, dates)}</td>
                  <td>{stateLabel(box === 'requested' ? item.state : (item.approvalState ?? item.state))}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </section>
  );
}
