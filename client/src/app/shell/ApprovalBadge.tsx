import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { approvalKeys, fetchTodoCount } from '../../api/approval';
import { t } from '../../shared/i18n';
import styles from './TopBar.module.css';

/** 상단바의 결재함 링크와 결재할 문서 수 (P-23 §7). 1분마다 다시 센다 */
export function ApprovalBadge() {
  const count = useQuery({ queryKey: approvalKeys.count, queryFn: fetchTodoCount, refetchInterval: 60_000 });
  const n = count.data ?? 0;
  return (
    <Link
      to="/app/approvals"
      className={styles.approvalLink}
      aria-label={n > 0 ? t('approval.waiting', { n }) : t('approval.inbox')}
    >
      {t('approval.inbox')}
      {n > 0 && <span className={styles.approvalCount}>{n}</span>}
    </Link>
  );
}
