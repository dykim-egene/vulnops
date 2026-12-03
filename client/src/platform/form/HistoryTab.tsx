import { useInfiniteQuery, useQuery } from '@tanstack/react-query';
import { fetchTimeZone } from '../../api/navigation';
import { fetchAudit, type AuditEntry } from '../../api/ui';
import { formatDateTime } from '../../shared/datetime';
import { t, type MessageKey } from '../../shared/i18n';
import styles from './form.module.css';

const PAGE = 20;

const OPERATION: Record<string, MessageKey> = {
  create: 'audit.created',
  insert: 'audit.created',
  write: 'audit.updated',
  update: 'audit.updated',
  delete: 'audit.deleted',
};

/** 감사 히스토리: 저장 단위 최신순 타임라인, 20개씩 더 보기 (P-08 §6.4, P-11 §A.4) */
export function HistoryTab({ table, sysId }: { table: string; sysId: string }) {
  const timeZone = useQuery({ queryKey: ['ui', 'timeZone'], queryFn: fetchTimeZone, staleTime: Infinity }).data ?? 'UTC';
  const history = useInfiniteQuery({
    queryKey: ['audit', table, sysId],
    queryFn: ({ pageParam }) => fetchAudit(table, sysId, PAGE, pageParam),
    initialPageParam: 0,
    getNextPageParam: (last: AuditEntry[], pages) => (last.length < PAGE ? undefined : pages.length * PAGE),
  });

  if (history.isError) return <p role="alert">{t('audit.loadFailed')}</p>;
  if (!history.data) return <p className={styles.muted}>{t('page.loading')}</p>;
  const entries = history.data.pages.flat();
  if (entries.length === 0) return <p className={styles.muted}>{t('audit.empty')}</p>;

  return (
    <>
      <ol className={styles.timeline}>
        {entries.map((e) => {
          const op = OPERATION[e.operation.toLowerCase()];
          return (
            <li key={`${e.checkpoint}-${e.sys_created_on}`}>
              <div className={styles.timelineHead}>
                <strong>{e.user}</strong>
                <span>{formatDateTime(e.sys_created_on, timeZone)}</span>
                <span className={styles.muted}>{op ? t(op) : e.operation}</span>
              </div>
              <ul>
                {e.changes.map((c) => (
                  <li key={c.field}>
                    {t('audit.change', {
                      field: c.label || c.field,
                      old: c.old_display ?? c.old ?? '∅',
                      new: c.new_display ?? c.new ?? '∅',
                    })}
                  </li>
                ))}
              </ul>
            </li>
          );
        })}
      </ol>
      {history.hasNextPage && (
        <button type="button" disabled={history.isFetchingNextPage} onClick={() => void history.fetchNextPage()}>
          {t('audit.more')}
        </button>
      )}
    </>
  );
}
