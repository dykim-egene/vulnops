import { useQuery } from '@tanstack/react-query';
import { useEffect } from 'react';
import { fetchRecordSla, slaKeys, type SlaMeasurement } from '../../api/sla';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { isLate, isOpen, slaLabel, slaTime } from './labels';
import styles from './sla.module.css';

const REFRESH_MS = 60_000;

/** 저장한 내용은 작업 큐가 반영한다. 저장 뒤 폼이 다시 열리면 잠시 후 두 번 더 읽는다 */
const AFTER_SAVE_MS = [3_000, 10_000];

/** 업무 폼 위의 SLA 영역 (P-16 §9): 열린 측정의 남은 시간·기한·진행 막대, 끝난 측정은 접어 둔다. 측정이 없으면 보이지 않는다 */
export function SlaBar({ table, sysId }: { table: string; sysId: string }) {
  const { data, isError, refetch } = useQuery({
    queryKey: slaKeys.record(table, sysId),
    queryFn: () => fetchRecordSla(table, sysId),
    refetchInterval: REFRESH_MS,
  });
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;

  useEffect(() => {
    const timers = AFTER_SAVE_MS.map((ms) => window.setTimeout(() => void refetch(), ms));
    return () => timers.forEach((id) => window.clearTimeout(id));
  }, [refetch]);

  if (isError && !data) {
    return (
      <p role="alert" className={styles.error}>
        {t('sla.loadFailed')}
      </p>
    );
  }
  if (!data || data.length === 0) return null;
  const open = data.filter(isOpen).sort((a, b) => a.remaining_seconds - b.remaining_seconds);
  const ended = data.filter((m) => !isOpen(m));

  return (
    <section className={styles.bar} aria-label={t('sla.title')}>
      {open.length > 0 && (
        <ul className={styles.list}>
          {open.map((m) => (
            <li key={m.id} className={styles.item}>
              <span className={styles.name}>{m.name}</span>
              <progress
                className={isLate(m) ? styles.progressLate : styles.progress}
                max={100}
                value={Math.min(100, m.percent)}
                aria-label={t('sla.progress', { name: m.name })}
              />
              <SlaText m={m} />
              {m.target_at && <span className={styles.muted}>{t('sla.due', { time: formatDateTime(m.target_at, dates) })}</span>}
            </li>
          ))}
        </ul>
      )}
      {ended.length > 0 && (
        <details>
          <summary>{t('sla.ended', { n: ended.length })}</summary>
          <ul className={styles.list}>
            {ended.map((m) => (
              <li key={m.id} className={styles.item}>
                <span className={styles.name}>{m.name}</span>
                <SlaText m={m} />
                <span className={styles.muted}>{t('sla.took', { time: slaTime(m.elapsed_seconds) })}</span>
                <span className={styles.muted}>{formatDateTime(m.ended_at, dates)}</span>
              </li>
            ))}
          </ul>
        </details>
      )}
    </section>
  );
}

/** 남은 시간·초과·결과. 목록의 SLA 컬럼도 같은 표시를 쓴다 */
export function SlaText({ m, titled = false }: { m: SlaMeasurement; titled?: boolean }) {
  const style = isLate(m) ? styles.late : m.state === 'running' ? styles.normal : styles.paused;
  return (
    <span className={style} title={titled ? m.name : undefined}>
      {slaLabel(m)}
    </span>
  );
}
