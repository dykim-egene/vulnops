import type { Preview } from '../../api/importSet';
import { t } from '../../shared/i18n';
import { MapResults } from './RowsView';
import { rowStateLabel } from './importText';
import styles from './importset.module.css';

/** 미리 실행 결과: 행마다 맵별로 할 일과 바뀔 필드 (P-14 §5.4). 아무것도 저장되지 않았다 */
export function PreviewView({ preview }: { preview: Preview }) {
  return (
    <section className={styles.panel} aria-labelledby="import-preview">
      <h2 id="import-preview">{t('import.preview.title')}</h2>
      <p className={styles.muted}>{t('import.preview.note')}</p>
      {preview.timed_out && <p role="status">{t('import.preview.timedOut', { n: preview.rows.length })}</p>}
      {preview.effects.length > 0 && <p className={styles.muted}>{t('import.preview.effects', { n: preview.effects.length })}</p>}
      <div className={styles.scroll}>
        <table className={styles.table}>
          <thead>
            <tr>
              <th scope="col">{t('import.rows.row')}</th>
              <th scope="col">{t('import.rows.state')}</th>
              <th scope="col">{t('import.rows.result')}</th>
            </tr>
          </thead>
          <tbody>
            {preview.rows.map((r) => (
              <tr key={r.sequence}>
                <td>{r.row_number}</td>
                <td className={r.state === 'error' ? styles.bad : undefined}>{rowStateLabel(r.state)}</td>
                <td>
                  {r.error && <p className={styles.bad}>{r.error}</p>}
                  <MapResults maps={r.maps} links={false} />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
