import type { ImportSet } from '../../api/importSet';
import { t, type MessageKey } from '../../shared/i18n';
import { canCancel, progress, stateLabel } from './importText';
import styles from './importset.module.css';

/** 상태·진행률·건수 (P-14 §10). 생성·갱신·변경 없음은 레코드 수, 건너뜀·오류는 행 수 */
export function ResultSummary({ set }: { set: ImportSet }) {
  const running = canCancel(set.state);
  const percent = progress(set);
  const counts: [MessageKey, number][] = [
    ['import.count.rows', set.total_rows],
    ['import.count.inserted', set.inserted],
    ['import.count.updated', set.updated],
    ['import.count.unchanged', set.unchanged],
    ['import.count.skipped', set.skipped],
    ['import.count.errors', set.errors],
  ];
  return (
    <div className={styles.steps}>
      <p>
        <strong>{set.number}</strong> {set.source?.name} {set.file_name && <span className={styles.muted}>{set.file_name}</span>} —{' '}
        <span role="status">{stateLabel(set.state)}</span>
      </p>
      {running && (
        <label>
          {t('import.progress', { n: percent })}
          <progress className={styles.progress} max={100} value={percent} aria-label={t('import.progressLabel')} />
        </label>
      )}
      <dl className={styles.counts}>
        {counts.map(([key, n]) => (
          <div key={key}>
            <dt>{t(key)}</dt>
            <dd className={key === 'import.count.errors' && n > 0 ? styles.bad : undefined}>{n}</dd>
          </div>
        ))}
      </dl>
      {set.error && (
        <p role="alert" className={styles.bad}>
          {set.error}
        </p>
      )}
    </div>
  );
}
