import { t, type MessageKey } from '../../shared/i18n';
import styles from './admin.module.css';
import { diffJson, type DiffKind } from './jsonDiff';

const KIND: Record<DiffKind, MessageKey> = { added: 'admin.diff.added', removed: 'admin.diff.removed', changed: 'admin.diff.changed' };

/** 두 JSON 객체의 최상위 키 차이 표. 값은 텍스트로만 렌더링한다. */
export function JsonDiff({ before, after }: { before: Record<string, unknown> | null; after: Record<string, unknown> | null }) {
  const rows = diffJson(before, after);
  if (rows.length === 0) return <p className={styles.muted}>{t('admin.diff.none')}</p>;
  return (
    <table className={styles.diff}>
      <thead>
        <tr>
          <th scope="col">{t('admin.diff.field')}</th>
          <th scope="col">{t('admin.diff.before')}</th>
          <th scope="col">{t('admin.diff.after')}</th>
        </tr>
      </thead>
      <tbody>
        {rows.map((r) => (
          <tr key={r.key} className={styles[r.kind]}>
            <th scope="row">
              {r.key} <span className={styles.muted}>({t(KIND[r.kind])})</span>
            </th>
            <td>
              <pre>{r.before ?? '∅'}</pre>
            </td>
            <td>
              <pre>{r.after ?? '∅'}</pre>
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}
