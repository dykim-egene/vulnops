import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate } from 'react-router';
import { approvalKeys, fetchRecordApprovals } from '../../api/approval';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { stateLabel } from './labels';
import { RequestDialog } from './RequestDialog';
import styles from './approval.module.css';

/** 업무 폼의 결재 탭 (P-23 §7): 이 레코드의 결재 문서 중 내가 볼 수 있는 것 + 결재 요청 */
export function ApprovalTab({ table, sysId }: { table: string; sysId: string }) {
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const data = useQuery({ queryKey: approvalKeys.record(table, sysId), queryFn: () => fetchRecordApprovals(table, sysId) });
  if (data.isPending) return <p className={styles.muted}>{t('page.loading')}</p>;
  if (data.isError) return <p role="alert">{t('admin.loadFailed')}</p>;
  const { documents } = data.data;
  return (
    <div>
      {documents.length === 0 ? (
        <p className={styles.muted}>{t('approval.noDocuments')}</p>
      ) : (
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
            {documents.map((d) => (
              <tr key={d.request}>
                <td>
                  <Link to={`/app/approvals/${d.request}`}>{d.number}</Link>
                </td>
                <td>
                  {d.subject}
                  {d.overdue && <span className={styles.overdue}>{t('approval.overdue')}</span>}
                </td>
                <td>{d.requestedBy}</td>
                <td>{formatDateTime(d.requestedOn, dates)}</td>
                <td>{stateLabel(d.state)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}

/**
 * 결재 요청 버튼 (워크플로우 없이 쓰는 양식이 있을 때). 진행 중인 결재가 있으면 버튼 대신 "결재 중"을 보인다. 폼 머리와 결재 탭이 함께 쓴다.
 */
export function RequestButton({ table, sysId }: { table: string; sysId: string }) {
  const client = useQueryClient();
  const navigate = useNavigate();
  const [open, setOpen] = useState(false);
  const data = useQuery({ queryKey: approvalKeys.record(table, sysId), queryFn: () => fetchRecordApprovals(table, sysId) });
  if (!data.data) return null;
  const pending = data.data.documents.find((d) => d.state === 'pending');
  if (pending) {
    return (
      <Link to={`/app/approvals/${pending.request}`} className={styles.badge}>
        {t('approval.inProgress')}
      </Link>
    );
  }
  if (data.data.templates.length === 0) return null;
  return (
    <>
      <button type="button" onClick={() => setOpen(true)}>
        {t('approval.request')}
      </button>
      {open && (
        <RequestDialog
          table={table}
          sysId={sysId}
          templates={data.data.templates}
          onClose={() => setOpen(false)}
          onRequested={(doc) => {
            setOpen(false);
            void client.invalidateQueries({ queryKey: approvalKeys.all });
            void navigate(`/app/approvals/${doc.sysId}`);
          }}
        />
      )}
    </>
  );
}
