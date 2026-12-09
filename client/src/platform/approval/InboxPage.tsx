import { useQuery } from '@tanstack/react-query';
import { Link, useSearchParams } from 'react-router';
import { APPROVAL_BOXES, approvalKeys, fetchInbox, fetchTodoCount, type ApprovalBox } from '../../api/approval';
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

/** `/app/approvals` — 결재함 (P-23 §7). 결재할 문서 / 내가 요청한 문서 / 처리한 문서 / 참조 문서. 본인이 관계된 문서만 서버가 준다 */
export function InboxPage() {
  const title = usePage(t('approval.inbox'));
  const [params, setParams] = useSearchParams();
  const box: ApprovalBox = isBox(params.get('box')) ? (params.get('box') as ApprovalBox) : 'todo';
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const count = useQuery({ queryKey: approvalKeys.count, queryFn: fetchTodoCount });
  const list = useQuery({ queryKey: approvalKeys.inbox(box), queryFn: () => fetchInbox(box) });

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
            onClick={() => setParams(b === 'todo' ? {} : { box: b })}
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
        {list.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
        {list.isError && <p role="alert">{t('admin.loadFailed')}</p>}
        {list.data && list.data.length === 0 && <p className={styles.muted}>{t('approval.empty')}</p>}
        {list.data && list.data.length > 0 && (
          <table className={styles.table}>
            <thead>
              <tr>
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
                  <td>
                    <Link to={`/app/approvals/${item.request}`}>{item.number}</Link>
                  </td>
                  <td>
                    {item.subject}
                    {item.overdue && <span className={styles.overdue}>{t('approval.overdue')}</span>}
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
